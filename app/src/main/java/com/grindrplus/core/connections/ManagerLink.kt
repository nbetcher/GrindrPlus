package com.grindrplus.core.connections

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.os.TransactionTooLargeException
import com.grindrplus.BuildConfig
import com.grindrplus.bridge.BridgeService
import com.grindrplus.bridge.IBridgeService
import com.grindrplus.bridge.IModuleCallback
import com.grindrplus.bridge.bindServiceOffMainThread
import com.grindrplus.core.ConfigPatch
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.utils.Throttle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class OneTimeInstructions(val regenAndroidId: Boolean, val forcedLocation: String)

/**
 * The module's link to the manager app.
 *
 * One background worker owns the connection; nothing here waits on Grindr's main thread
 * except [awaitConnected], which the caller bounds. While the manager can't be reached,
 * questions are answered from the saved copy ([SettingsCache]) and messages wait in the
 * [ManagerOutbox].
 */
class ManagerLink(
    private val context: Context,
    private val scope: CoroutineScope,
    private val cache: SettingsCache,
    private val outbox: ManagerOutbox
) {
    private enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    private class Listener(val block: () -> Unit) {
        var ranForGeneration = 0L // worker thread only
    }

    private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GrindrPlus-ManagerLink").apply { isDaemon = true }
    }
    private val worker = workerExecutor.asCoroutineDispatcher()

    // Pre-Q only: bindService has no Executor overload, so callbacks get their own looper.
    private val callbackHandler: Handler? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            null
        } else {
            val thread = HandlerThread("GrindrPlus-ManagerLinkBinder").apply { start() }
            Handler(thread.looper)
        }
    }

    // Worker thread only.
    private var state = State.DISCONNECTED
    private var started = false
    private var connection: LinkConnection? = null
    private var bindTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var retryJob: Job? = null
    private var keptLogged = false
    private var backoffMs = RECONNECT_START_MS
    private var generation = 0L
    private var failedHead: OutboxMessage? = null
    private var failedHeadCount = 0

    private val frontStarts = Throttle(FRONT_START_EVERY_MS) { SystemClock.elapsedRealtime() }

    @Volatile private var service: IBridgeService? = null
    @Volatile private var connectedGeneration = 0L
    @Volatile private var lastLiveSettings: String? = null
    @Volatile private var lsposed = false
    @Volatile private var bridgeVersion = 0

    /** Down once the first attempt has connected, or failed in a way a quick retry can't change. */
    private val firstAnswer = CountDownLatch(1)

    /** Package name and its forced location, fetched when the link connected. */
    private val prefetchedLocation = AtomicReference<Pair<String, String>?>(null)

    /** The manager gives this order only once, so it is kept here until it is carried out. */
    private val regenAndroidIdPending = AtomicBoolean(false)
    private val drainRequested = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<Listener>()
    @Volatile private var taskRequestListener: ((String) -> Unit)? = null
    @Volatile private var refusedListener: (() -> Unit)? = null

    /** `true` once the manager has refused this app (its caller check failed); cleared on connect. */
    @Volatile var isRefused = false
        private set

    private val moduleCallback = object : IModuleCallback.Stub() {
        override fun runTask(taskId: String?) {
            if (taskId.isNullOrEmpty()) return
            try {
                taskRequestListener?.invoke(taskId)
            } catch (e: Exception) {
                Timber.tag(TAG).e("Task request failed: ${e.message}")
            }
        }
    }

    val isConnected: Boolean
        get() = service != null

    /** Starts connecting in the background. Returns immediately. */
    fun start() {
        onWorker {
            if (started) return@onWorker
            started = true
            // Read the saved outbox here, off Grindr's main thread, before anything is sent.
            outbox.load()
            connect()
        }
    }

    /**
     * Grindr came to the front: repeats the start of the manager's service, which Android may have
     * refused or undone while Grindr was in the background. Returns immediately. The connection
     * is left alone.
     */
    fun grindrInFront() {
        onWorker {
            // In this order: a call that comes before the link is started must not use up the minute.
            if (started && frontStarts.allow()) tryStartService(opened = true)
        }
    }

    /**
     * Waits up to [timeoutMs] for the link to be ready, less when the manager is missing or
     * refuses this app. Safe on the main thread: binder
     * callbacks never need the main looper (except the pre-Q fallback, see [bindServiceOffMainThread]).
     */
    fun awaitConnected(timeoutMs: Long): Boolean {
        if (isConnected) return true
        return try {
            firstAnswer.await(timeoutMs, TimeUnit.MILLISECONDS)
            isConnected
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            isConnected
        }
    }

    /**
     * Runs [listener] on the link's worker each time the link connects. If the link is
     * already connected, it also runs once for the current connection.
     */
    fun onConnected(listener: () -> Unit) {
        val entry = Listener(listener)
        listeners.add(entry)
        onWorker {
            if (state == State.CONNECTED && entry.ranForGeneration != generation) {
                runListener(entry)
            }
        }
    }

    /** Called (off the main thread) when the manager asks this app to run a task now. */
    fun onTaskRequested(listener: (String) -> Unit) {
        taskRequestListener = listener
    }

    /** Called (off the main thread) each time the manager refuses this app. */
    fun onRefused(listener: () -> Unit) {
        refusedListener = listener
    }

    /**
     * Live settings from the manager (also refreshing the saved copy), or the saved copy when
     * not connected. On the main thread this never makes a call: it answers with the settings
     * fetched when the link connected.
     */
    fun settings(): JSONObject? = liveSettings() ?: cache.read()

    /**
     * Settings changes made in Grindr that the manager doesn't have yet, also from earlier
     * sessions ([com.grindrplus.core.ConfigPatch] format). They belong on top of any settings read.
     */
    internal fun pendingSettings(): JSONArray = outbox.pendingSettings()

    /** Live settings only; `null` when not connected or the manager's answer was unusable. */
    internal fun liveSettings(): JSONObject? {
        val svc = service ?: return null
        val gen = connectedGeneration

        if (!isMainThread()) {
            try {
                val text = svc.config
                val json = JSONObject(text)
                lastLiveSettings = text
                saveCopy(json)
                return json
            } catch (e: RemoteException) {
                reportFailure(gen, "getConfig failed: ${e.message}")
            } catch (e: SecurityException) {
                markRefused()
                reportFailure(gen, "getConfig refused: ${e.message}")
            } catch (e: IllegalStateException) {
                // The manager can't read its own settings file: not loaded, not "empty".
                logSettingsNotAvailable(e)
                lastLiveSettings = null
                return null
            } catch (e: Exception) {
                Timber.tag(TAG).w("Manager settings unreadable: ${e.javaClass.simpleName}")
            }
        }

        return lastLiveSettings?.let {
            try {
                JSONObject(it)
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Queues settings changes for the manager ([com.grindrplus.core.ConfigPatch] format).
     * Pending changes are merged; the manager applies them to its current file.
     */
    fun sendSettingsPatch(patch: JSONArray) {
        if (patch.length() == 0) return
        send(OutboxMessage.SettingsPatch(patch.toString()))
    }

    /** Queues [message] for the manager and returns immediately. */
    fun send(message: OutboxMessage) {
        outbox.add(message)
        requestDrain()
    }

    /** Last answer the manager gave; `false` until it has answered once. */
    fun isLSPosed(): Boolean = lsposed

    /**
     * One-time instructions for [packageName] (new device ID, forced location), or `null` when
     * not connected. The instructions fetched when the link connected are handed out first, so
     * this can answer on the main thread; later calls ask the manager (off the main thread only).
     */
    fun oneTimeInstructions(packageName: String): OneTimeInstructions? {
        val svc = service ?: return null
        val gen = connectedGeneration

        val prefetched = prefetchedLocation.get()
        val forcedLocation = if (prefetched != null && prefetched.first == packageName &&
            prefetchedLocation.compareAndSet(prefetched, null)
        ) {
            prefetched.second
        } else {
            if (isMainThread()) return null
            try {
                // The device-ID order last: asking for it uses it up.
                val location = svc.getForcedLocation(packageName) ?: ""
                if (svc.shouldRegenAndroidId(packageName)) regenAndroidIdPending.set(true)
                location
            } catch (e: RemoteException) {
                reportFailure(gen, "one-time instructions failed: ${e.message}")
                return null
            } catch (e: SecurityException) {
                reportFailure(gen, "one-time instructions refused: ${e.message}")
                return null
            } catch (e: Exception) {
                Timber.tag(TAG).w("One-time instructions not available: ${e.message}")
                return null
            }
        }

        // A delete that hasn't reached the manager yet still wins over its stored location.
        val deletePending = outbox.hasPending {
            it is OutboxMessage.ForcedLocationDelete && it.packageName == packageName
        }
        return OneTimeInstructions(
            regenAndroidId = regenAndroidIdPending.get(),
            forcedLocation = if (deletePending) "" else forcedLocation
        )
    }

    /** Takes the "new device ID" order; `true` for one caller only, who then has to carry it out. */
    fun takeRegenAndroidId(): Boolean = regenAndroidIdPending.getAndSet(false)

    /**
     * Sends what's queued right now, on the calling thread. Only for when the process is about
     * to die (crash handler); everything else goes through the worker.
     */
    fun flushNow() {
        val svc = service ?: return
        outbox.drain { message ->
            try {
                deliver(svc, message)
                Delivery.DONE
            } catch (_: IllegalStateException) {
                Delivery.KEEP
            } catch (_: Exception) {
                Delivery.STOP
            }
        }
    }

    /** Queues removal of the manager's forced location for [packageName]. */
    fun deleteForcedLocation(packageName: String) {
        send(OutboxMessage.ForcedLocationDelete(packageName))
    }

    // ---- Worker ----

    private fun onWorker(block: () -> Unit) {
        scope.launch(worker) {
            try {
                block()
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Manager link worker error")
            }
        }
    }

    private fun connect() {
        if (state != State.DISCONNECTED) return
        reconnectJob = null
        state = State.CONNECTING

        tryStartService()

        val conn = LinkConnection()
        connection = conn

        val intent = Intent().apply {
            setClassName(BuildConfig.APPLICATION_ID, BridgeService::class.java.name)
        }

        val bound = try {
            bindServiceOffMainThread(context, intent, conn, workerExecutor, callbackHandler)
        } catch (e: Exception) {
            Timber.tag(TAG).w("Binding to manager failed: ${e.message}")
            false
        }

        if (!bound) {
            firstAnswer.countDown() // The manager isn't installed: waiting won't help.
            linkLost(conn, "bind refused")
            return
        }

        bindTimeoutJob = scope.launch(worker) {
            delay(BIND_TIMEOUT_MS)
            if (connection === conn && state == State.CONNECTING) {
                linkLost(conn, "bind timed out")
            }
        }
    }

    /**
     * [opened]: the user has Grindr in front of them, which ends a "Stop" in Android's list of
     * active apps and a Force Stop. Never for a reconnect, that also happens in the background.
     * An older manager ignores the mark.
     */
    private fun tryStartService(opened: Boolean = false) {
        try {
            val intent = Intent().apply {
                setClassName(BuildConfig.APPLICATION_ID, BridgeService::class.java.name)
                if (opened) putExtra(BridgeService.EXTRA_OPENED, true)
            }
            context.startForegroundService(intent)
        } catch (e: Exception) {
            // Background start limits; binding below still creates the service.
            Timber.tag(TAG).d("startForegroundService not allowed: ${e.message}")
        }
    }

    private fun onBound(conn: LinkConnection, binder: IBinder?) {
        if (connection !== conn || state != State.CONNECTING) return
        bindTimeoutJob?.cancel()
        bindTimeoutJob = null

        if (binder == null) {
            firstAnswer.countDown()
            linkLost(conn, "no binder")
            return
        }

        val svc = IBridgeService.Stub.asInterface(binder)
        val packageName = context.packageName

        try {
            // When the manager's settings file is damaged: stay connected, but not on live settings.
            fetchLiveSettings(svc)
            // 0 from a manager that is older than this call.
            bridgeVersion = svc.bridgeVersion
            lsposed = svc.isLSPosed()
            svc.registerModuleCallback(packageName, moduleCallback)
            prefetchedLocation.set(packageName to (svc.getForcedLocation(packageName) ?: ""))
            // Last: asking for it uses it up, and a call failing after it would lose the answer.
            if (svc.shouldRegenAndroidId(packageName)) regenAndroidIdPending.set(true)
        } catch (e: RemoteException) {
            linkLost(conn, "setup failed: ${e.message}")
            return
        } catch (e: SecurityException) {
            markRefused()
            firstAnswer.countDown()
            linkLost(conn, "manager refused this app: ${e.message}")
            return
        } catch (e: Exception) {
            linkLost(conn, "setup failed: ${e.message}")
            return
        }

        isRefused = false
        generation++
        connectedGeneration = generation
        backoffMs = RECONNECT_START_MS
        state = State.CONNECTED
        service = svc
        firstAnswer.countDown()
        Logger.i("Connected to manager", LogSource.BRIDGE)

        listeners.forEach { runListener(it) }
        drain()
    }

    /**
     * Reads the manager's settings and refreshes the saved copy. Returns `false` (no live
     * settings) when the manager can't use its own file; other failures are thrown.
     */
    private fun fetchLiveSettings(svc: IBridgeService): Boolean {
        try {
            val text = svc.config
            val json = JSONObject(text)
            lastLiveSettings = text
            saveCopy(json)
            return true
        } catch (e: IllegalStateException) {
            logSettingsNotAvailable(e)
        } catch (e: JSONException) {
            Timber.tag(TAG).w("Manager settings unreadable")
        }
        lastLiveSettings = null
        return false
    }

    /** Full storage must not cost the link: the live settings are in use either way. */
    private fun saveCopy(json: JSONObject) {
        try {
            cache.write(json)
        } catch (e: IOException) {
            Timber.tag(TAG).w("Saved copy of the settings not updated: ${e.message}")
        }
    }

    private fun logSettingsNotAvailable(e: IllegalStateException) {
        // An older manager puts the whole damaged file in the message.
        Timber.tag(TAG).w("Manager settings not available: ${Logger.hideJsonText(e.message.orEmpty())}")
    }

    private fun runListener(listener: Listener) {
        listener.ranForGeneration = generation
        try {
            listener.block()
        } catch (e: Exception) {
            Logger.e("Manager link listener failed: ${e.message}", LogSource.BRIDGE)
            Logger.writeRaw(e.stackTraceToString())
        }
    }

    private fun linkLost(conn: LinkConnection, reason: String) {
        if (connection !== conn) return
        val wasConnected = state == State.CONNECTED

        bindTimeoutJob?.cancel()
        bindTimeoutJob = null
        service = null
        connection = null
        state = State.DISCONNECTED
        prefetchedLocation.set(null)
        retryJob?.cancel()
        retryJob = null

        try {
            context.unbindService(conn)
        } catch (_: Exception) {
            // Not bound, or already gone.
        }

        if (wasConnected) {
            Logger.w("Lost connection to manager ($reason)", LogSource.BRIDGE)
        } else {
            Timber.tag(TAG).w("Manager connection attempt failed ($reason)")
        }
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        val wait = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
        reconnectJob = scope.launch(worker) {
            delay(wait)
            try {
                connect()
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Manager reconnect failed")
            }
        }
    }

    private fun markRefused() {
        isRefused = true
        try {
            refusedListener?.invoke()
        } catch (e: Exception) {
            Timber.tag(TAG).e("Refusal listener failed: ${e.message}")
        }
    }

    /** A call made outside the worker failed; drop the connection it was made on. */
    private fun reportFailure(gen: Long, reason: String) {
        onWorker {
            val conn = connection
            if (conn != null && state == State.CONNECTED && generation == gen) {
                linkLost(conn, reason)
            }
        }
    }

    private fun requestDrain() {
        if (!isConnected) return
        if (!drainRequested.compareAndSet(false, true)) return
        onWorker {
            drainRequested.set(false)
            drain()
        }
    }

    private fun drain() {
        if (state != State.CONNECTED) return
        val svc = service ?: return
        val conn = connection ?: return
        var failure: String? = null

        val kept = outbox.drain { message ->
            try {
                deliver(svc, message)
                if (failedHead === message) clearHeadFailures()
                Delivery.DONE
            } catch (e: TransactionTooLargeException) {
                // Can never fit in one call: drop it rather than dropping the link.
                Timber.tag(TAG).e("Dropping a ${message::class.java.simpleName} too large for the manager")
                clearHeadFailures()
                Delivery.DONE
            } catch (e: RemoteException) {
                if (failedHead === message) {
                    failedHeadCount++
                } else {
                    failedHead = message
                    failedHeadCount = 1
                }
                if (failedHeadCount >= MAX_HEAD_FAILURES) {
                    // The same message failed every time: don't let it block everything behind it.
                    Timber.tag(TAG).e("Dropping a ${message::class.java.simpleName} that failed $failedHeadCount times: ${e.message}")
                    clearHeadFailures()
                    Delivery.DONE
                } else {
                    failure = "send failed: ${e.message}"
                    Delivery.STOP
                }
            } catch (e: SecurityException) {
                markRefused()
                failure = "send refused: ${e.message}"
                Delivery.STOP
            } catch (e: IllegalStateException) {
                // "Not now" (storage full, settings file damaged), not "never": keep the message.
                if (!keptLogged) {
                    keptLogged = true
                    Timber.tag(TAG).w("The manager can't save right now, trying again later: ${Logger.hideJsonText(e.message.orEmpty())}")
                }
                Delivery.KEEP
            } catch (e: Exception) {
                // The manager rejected this one message; don't let it block the rest.
                Timber.tag(TAG).e("Dropping message the manager rejected: ${Logger.hideJsonText(e.message.orEmpty())}")
                Delivery.DONE
            }
        }

        failure?.let {
            linkLost(conn, it)
            return
        }
        if (!kept) keptLogged = false
        if (kept || lastLiveSettings == null) scheduleRetry()
    }

    /** While connected: tries again in a minute what the manager couldn't save or read before. */
    private fun scheduleRetry() {
        if (retryJob != null) return
        retryJob = scope.launch(worker) {
            delay(ManagerOutbox.KEEP_RETRY_MS)
            retryJob = null
            try {
                retryLiveSettings()
                drain()
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Retry with the manager failed")
            }
        }
    }

    /** The manager's settings file may have been repaired (import, reset) since the link connected. */
    private fun retryLiveSettings() {
        if (state != State.CONNECTED || lastLiveSettings != null) return
        val svc = service ?: return
        val conn = connection ?: return
        try {
            if (fetchLiveSettings(svc)) listeners.forEach { runListener(it) }
        } catch (e: RemoteException) {
            linkLost(conn, "getConfig failed: ${e.message}")
        } catch (e: SecurityException) {
            markRefused()
            linkLost(conn, "getConfig refused: ${e.message}")
        }
    }

    private fun clearHeadFailures() {
        failedHead = null
        failedHeadCount = 0
    }

    private fun deliver(svc: IBridgeService, message: OutboxMessage) {
        when (message) {
            // A manager without version numbers may not know the newer calls, and Android then
            // ignores them without an error: use the ones every manager has.
            is OutboxMessage.BlockEvent -> if (bridgeVersion > 0) {
                svc.logBlockEventAt(
                    message.profileId, message.displayName, message.isBlock, message.packageName,
                    message.occurredAt
                )
            } else {
                svc.logBlockEvent(
                    message.profileId, message.displayName, message.isBlock, message.packageName
                )
            }

            is OutboxMessage.TaskRun -> if (bridgeVersion > 0) {
                svc.logTaskRunAt(
                    message.taskId, message.success, message.error, message.durationMs,
                    message.occurredAt
                )
            } else {
                svc.logTaskRun(message.taskId, message.success, message.error, message.durationMs)
            }

            is OutboxMessage.Notification -> if (message.actionLabels.isEmpty()) {
                svc.sendNotification(
                    message.title, message.message, message.notificationId,
                    message.channelId, message.channelName, message.channelDescription
                )
            } else {
                svc.sendNotificationWithActions(
                    message.title, message.message, message.notificationId,
                    message.channelId, message.channelName, message.channelDescription,
                    message.actionLabels.toTypedArray(),
                    message.actionIntents.toTypedArray(),
                    message.actionData.toTypedArray()
                )
            }

            is OutboxMessage.ForcedLocationDelete -> svc.deleteForcedLocation(message.packageName)

            is OutboxMessage.SettingsPatch -> {
                if (bridgeVersion > 0) {
                    svc.applyConfigPatch(message.patch)
                } else {
                    val current = try {
                        JSONObject(svc.config)
                    } catch (_: JSONException) {
                        throw IllegalStateException("the manager's settings are unreadable")
                    }
                    ConfigPatch.apply(current, JSONArray(message.patch))
                    svc.config = current.toString(4)
                }
                // Keep the last live copy and the saved copy in step with what the manager now has.
                try {
                    val live = lastLiveSettings?.let { JSONObject(it) } ?: cache.read()
                    if (live != null) {
                        ConfigPatch.apply(live, JSONArray(message.patch))
                        val text = live.toString()
                        if (lastLiveSettings != null) lastLiveSettings = text
                        cache.write(live)
                    }
                } catch (_: Exception) {
                    // The manager has it; the saved copy catches up on the next connect.
                }
            }

            is OutboxMessage.LogLine -> svc.log(
                message.level, message.source, message.message, message.hookName
            )

            is OutboxMessage.RawLog -> svc.writeRawLog(message.content)
        }
    }

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private inner class LinkConnection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            onWorker { onBound(this@LinkConnection, binder) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            onWorker { linkLost(this@LinkConnection, "manager stopped") }
        }

        override fun onBindingDied(name: ComponentName?) {
            onWorker { linkLost(this@LinkConnection, "binding died") }
        }

        override fun onNullBinding(name: ComponentName?) {
            onWorker {
                firstAnswer.countDown()
                linkLost(this@LinkConnection, "manager returned no binder")
            }
        }
    }

    companion object {
        private const val TAG = "GrindrPlus"
        const val BIND_TIMEOUT_MS = 5000L
        const val RECONNECT_START_MS = 2000L
        const val RECONNECT_MAX_MS = 60000L
        private const val FRONT_START_EVERY_MS = 60_000L
        /** A message that fails this many times in a row is dropped instead of blocking the rest. */
        const val MAX_HEAD_FAILURES = 3
    }
}
