package com.grindrplus.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteCallbackList
import android.os.RemoteException
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.grindrplus.core.Config
import com.grindrplus.core.ConfigPatch
import com.grindrplus.core.LogLevel
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.SettingsBackend
import com.grindrplus.core.SettingsSource
import com.grindrplus.core.connections.writeFileAtomically
import com.grindrplus.manager.fetchNotifs
import com.grindrplus.manager.fetchRemoteSpoof
import com.grindrplus.manager.utils.AppIconManager
import com.grindrplus.manager.utils.StatusBarIcon
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@SuppressLint("MissingPermission")
class BridgeService : Service() {
    private val settingsStore get() = stores(this).settings
    private val logFile get() = logFileOf(this)
    private val blockEvents get() = stores(this).blockEvents
    private val taskRuns get() = stores(this).taskRuns
    private val periodicTasksScheduled = AtomicBoolean(false)
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val periodicTasksExecutor = Executors.newSingleThreadScheduledExecutor()
    private val moduleCallbacks = RemoteCallbackList<IModuleCallback>()

    override fun onCreate() {
        super.onCreate()
        Logger.i("BridgeService created", LogSource.BRIDGE)

        Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
        initializeFiles()
        ioExecutor.execute { ServiceKeeper.logExits(applicationContext) }
    }

    override fun onBind(intent: Intent?): IBinder {
        Logger.i("BridgeService bound", LogSource.BRIDGE)
        if (!isInForeground && ServiceKeeper.foregroundOnBind(this)) {
            startForegroundSafely()
            schedulePeriodicTasks()
        }
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Logger.i("BridgeService started", LogSource.BRIDGE)

        // First, and every time: Android ends an app that takes too long to do this after a start,
        // and a changed disguise has to show.
        startForegroundSafely()

        // Any app can send a start, also one with extras that can't be read.
        val opened = runCatching { intent?.getBooleanExtra(EXTRA_OPENED, false) }.getOrNull() == true
        ServiceKeeper.startCommandReceived(applicationContext, opened, ioExecutor)

        // Grindr also sends a start when it reconnects in the background: a "Stop" outlasts that.
        // Grindr's binding still keeps the service alive.
        if (!opened && !ServiceKeeper.foregroundOnBind(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isInForeground = false
            ioExecutor.execute {
                writeToLog(applicationContext, LogLevel.INFO, "Left the foreground: stopped until an app is opened")
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        schedulePeriodicTasks()
        return START_STICKY
    }

    /** Enters the foreground, or posts the notification again when already there. */
    private fun startForegroundSafely() {
        try {
            createNotificationChannel(FOREGROUND_CHANNEL, "GrindrPlus Background Service", "Keeps GrindrPlus running in background")

            val notification = foregroundNotification(this)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    FOREGROUND_ID,
                    notification,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    } else {
                        0
                    }
                )
            } else {
                startForeground(FOREGROUND_ID, notification)
            }

            if (!isInForeground) {
                isInForeground = true
                ioExecutor.execute {
                    writeToLog(applicationContext, LogLevel.INFO, "Foreground service started successfully")
                }
            }

        } catch (e: Exception) {
            // If we can't start as foreground, continue as normal service
            // The service will still work, just won't be protected from being killed
            // isInForeground stays as it was: a failed repeat doesn't end the foreground.
            val problem = "Failed to start foreground service: ${e.message}\n${e.stackTraceToString()}"
            ioExecutor.execute { writeToLog(applicationContext, LogLevel.WARNING, problem) }
        }
    }

    /** The regular news and version checks; set up once. */
    private fun schedulePeriodicTasks() {
        try {
            if (periodicTasksScheduled.compareAndSet(false, true)) periodicTasksExecutor.scheduleWithFixedDelay(
                {
                    try {
                        // Storage not ready: the stand-in settings would be taken for the real ones.
                        if (getExternalFilesDir(null) == null) return@scheduleWithFixedDelay

                        // Runs without the manager's screens having loaded the settings:
                        // load them here straight from the file this service owns.
                        if (!Config.isConfigLoaded) {
                            Config.initialize(null, ServiceSettingsBackend(settingsStore))
                            if (!Config.isConfigLoaded) return@scheduleWithFixedDelay
                        }

                        val now = System.currentTimeMillis()
                        val intervalHours = (Config.get("news_fetch_interval_hours", 6) as Number).toLong()

                        if (intervalHours > 0) {
                            val lastFetchMs = (Config.get("last_news_fetch_ms", 0L) as Number).toLong()
                            val intervalMs = intervalHours * 60L * 60L * 1000L
                            if (isDue(now, lastFetchMs, intervalMs)) {
                                runBlocking { fetchNotifs(this@BridgeService) }
                            }
                        }

                        if (Config.get("auto_update_spoof", true) as Boolean) {
                            val spoofIntervalHours = if (intervalHours > 0) intervalHours else 6L
                            val lastSpoofMs = (Config.get("last_spoof_fetch_ms", 0L) as Number).toLong()
                            if (isDue(now, lastSpoofMs, spoofIntervalHours * 60L * 60L * 1000L)) {
                                runBlocking { fetchRemoteSpoof(this@BridgeService) }
                            }
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in periodic news fetch check")
                    }
                },
                0,
                15,
                java.util.concurrent.TimeUnit.MINUTES
            )
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to schedule periodic tasks")
        }
    }

    private fun initializeFiles() {
        ioExecutor.execute {
            try {
                settingsStore.ensureExists()

                if (!logFile.exists()) {
                    logFile.createNewFile()
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to initialize files")
            }
        }
    }

    /**
     * Stored before this returns: the module deletes its copy as soon as the call does. Throws
     * [IllegalStateException] (which reaches the module) when it couldn't be saved.
     */
    private fun storeBlockEvent(
        profileId: String,
        displayName: String,
        isBlock: Boolean,
        packageName: String,
        occurredAt: Long
    ) {
        val eventType = if (isBlock) "block" else "unblock"
        try {
            blockEvents.append(JSONObject().apply {
                put("profileId", profileId)
                put("displayName", displayName)
                put("eventType", eventType)
                put("timestamp", occurredAt)
                put("packageName", packageName)
            }) { known ->
                // Sent again: Grindr was closed before it could note that the first time worked.
                known.optLong("timestamp") == occurredAt &&
                        known.optString("profileId") == profileId &&
                        known.optString("eventType") == eventType &&
                        known.optString("packageName") == packageName
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error logging block event")
            throw IllegalStateException("Block event not saved")
        }
        Logger.d(
            "Logged ${if (isBlock) "block" else "unblock"} event " +
                    "for profile ${profileId.dropLast(4) + "****"}",
            LogSource.BRIDGE
        )
    }

    /** Throws [IllegalStateException] when it couldn't be saved, like [storeBlockEvent]. */
    private fun storeTaskRun(
        taskId: String,
        success: Boolean,
        error: String?,
        durationMs: Long,
        occurredAt: Long
    ) {
        // Which Grindr (or clone) it ran in. Read here, on the thread of the call.
        val packageName = CallerGate.callerPackages(this).firstOrNull()
        try {
            taskRuns.append(JSONObject().apply {
                put("taskId", taskId)
                put("success", success)
                put("error", error ?: JSONObject.NULL)
                put("timestamp", occurredAt)
                put("durationMs", durationMs)
                packageName?.let { put("packageName", it) }
            }) { known ->
                known.optLong("timestamp") == occurredAt && known.optString("taskId") == taskId &&
                        known.optString("packageName") == packageName.orEmpty()
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error logging task run")
            throw IllegalStateException("Task run not saved")
        }
        Logger.d(
            "Logged task run for $taskId: ${if (success) "success" else "failure"}",
            LogSource.BRIDGE
        )
    }

    private val binder = object : IBridgeService.Stub() {
        /**
         * The settings file. Throws [IllegalStateException] (which reaches the caller) when the
         * file is blank or damaged: callers treat that as "not loaded", never as empty settings.
         */
        override fun getConfig(): String {
            CallerGate.enforce(this@BridgeService)
            Logger.d("getConfig() called")
            return try {
                settingsStore.read()
            } catch (e: IllegalStateException) {
                Timber.tag(TAG).e("Settings file can't be used: ${e.message}")
                throw e
            }
        }

        /**
         * Explicit full replacement (Reset / Import) by the manager itself; ordinary changes use
         * [applyConfigPatch]. From Grindr it can only be an older module saving its own copy of
         * everything after one change: that must not undo what was changed here since.
         */
        override fun setConfig(config: String?) {
            CallerGate.enforce(this@BridgeService)
            Logger.d("setConfig() called")
            val text = config ?: throw IllegalArgumentException("No settings given")
            if (Binder.getCallingUid() == Process.myUid()) {
                settingsStore.replace(text)
            } else {
                settingsStore.mergeFromOlderModule(text, CallerGate.callerPackages(this@BridgeService))
            }
        }

        override fun applyConfigPatch(patchJson: String?) {
            CallerGate.enforce(this@BridgeService)
            Logger.d("applyConfigPatch() called")
            settingsStore.applyPatch(patchJson ?: throw IllegalArgumentException("No patch given"))
        }

        override fun log(level: String, source: String, message: String, hookName: String?) {
            CallerGate.enforce(this@BridgeService)
            ioExecutor.execute {
                try {
                    checkAndManageLogSize(logFile)
                    val formattedLog = formatLogEntry(level, source, message, hookName)
                    appendToLog(logFile, formattedLog)
                } catch (e: Exception) {
                    // Never back through Logger: that is this same path, and would fail again.
                    Timber.tag(TAG).e(e, "Error writing log entry")
                }
            }
        }

        override fun writeRawLog(content: String) {
            CallerGate.enforce(this@BridgeService)
            ioExecutor.execute {
                try {
                    checkAndManageLogSize(logFile)
                    appendToLog(logFile, content + (if (!content.endsWith("\n")) "\n" else ""))
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error writing raw log entry")
                }
            }
        }

        override fun clearLogs() {
            CallerGate.enforce(this@BridgeService)
            Logger.d("clearLogs() called")
            try {
                logLock.withLock {
                    if (logFile.exists()) {
                        logFile.delete()
                        logFile.createNewFile()
                    }
                    // The rotated copy too: "Clear Logs" must not leave older lines behind.
                    File("${logFile.absolutePath}.bak").takeIf { it.exists() }?.delete()
                }
                // Error reports, and what a log export that wasn't finished left behind.
                File(getExternalFilesDir(null), "logs").deleteRecursively()
                cacheDir.listFiles()
                    ?.filter { it.name.startsWith("log_export") || it.name == "grindrplus_logs.zip" }
                    ?.forEach { it.deleteRecursively() }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error clearing log file")
            }
        }

        override fun sendNotification(
            title: String,
            message: String,
            notificationId: Int,
            channelId: String,
            channelName: String,
            channelDescription: String
        ) {
            CallerGate.enforce(this@BridgeService)
            Logger.d("sendNotification() called")
            try {
                createNotificationChannel(channelId, channelName, channelDescription)

                val notificationBuilder = NotificationCompat.Builder(applicationContext, channelId)
                    .setSmallIcon(StatusBarIcon.of(applicationContext))
                    .setContentTitle(title)
                    .setContentText(message)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)

                with(NotificationManagerCompat.from(applicationContext)) {
                    notify(notificationId, notificationBuilder.build())
                }
            } catch (e: Exception) {
                Logger.e("Error sending notification", LogSource.BRIDGE)
                Logger.writeRaw(e.stackTraceToString())
            }
        }

        override fun sendNotificationWithActions(
            title: String,
            message: String,
            notificationId: Int,
            channelId: String,
            channelName: String,
            channelDescription: String,
            actionLabels: Array<String>,
            actionIntents: Array<String>,
            actionData: Array<String>
        ) {
            CallerGate.enforce(this@BridgeService)
            Logger.d("sendNotificationWithActions() called")
            try {
                createNotificationChannel(channelId, channelName, channelDescription)

                val notificationBuilder = NotificationCompat.Builder(applicationContext, channelId)
                    .setSmallIcon(StatusBarIcon.of(applicationContext))
                    .setContentTitle(title)
                    .setContentText(message)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)

                for (i in actionLabels.indices) {
                    if (i >= actionIntents.size || i >= actionData.size) break

                    val intent = createActionIntent(actionIntents[i], actionData[i])
                    val pendingIntent = PendingIntent.getBroadcast(
                        applicationContext,
                        notificationId + i,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                    notificationBuilder.addAction(
                        android.R.drawable.ic_menu_send,
                        actionLabels[i],
                        pendingIntent
                    )
                }

                with(NotificationManagerCompat.from(applicationContext)) {
                    notify(notificationId, notificationBuilder.build())
                }
            } catch (e: Exception) {
                Logger.e("Error sending notification with actions", LogSource.BRIDGE)
                Logger.writeRaw(e.stackTraceToString())
            }
        }

        override fun logBlockEvent(
            profileId: String,
            displayName: String,
            isBlock: Boolean,
            packageName: String
        ) {
            CallerGate.enforce(this@BridgeService)
            // Older modules send no time; the arrival time is the best there is.
            // They don't expect a failure here either.
            try {
                storeBlockEvent(profileId, displayName, isBlock, packageName, System.currentTimeMillis())
            } catch (_: IllegalStateException) {
                // Already logged.
            }
        }

        override fun logBlockEventAt(
            profileId: String,
            displayName: String,
            isBlock: Boolean,
            packageName: String,
            occurredAt: Long
        ) {
            CallerGate.enforce(this@BridgeService)
            storeBlockEvent(profileId, displayName, isBlock, packageName, occurredAt)
        }

        override fun getBlockEvents(): String {
            CallerGate.enforce(this@BridgeService)
            return try {
                this@BridgeService.blockEvents.read()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error reading block events file")
                throw IllegalStateException("Block events can't be read")
            }
        }

        override fun clearBlockEvents() {
            CallerGate.enforce(this@BridgeService)
            try {
                this@BridgeService.blockEvents.clear()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error clearing block events file")
            }
        }

        override fun shouldRegenAndroidId(packageName: String): Boolean {
            CallerGate.enforce(this@BridgeService)
            val regenFile = File(getExternalFilesDir(null), "$packageName.android_id_regen")
            return regenFile.exists().also { exists ->
                if (exists) {
                    regenFile.delete()
                }
            }
        }

        override fun getForcedLocation(packageName: String): String {
            CallerGate.enforce(this@BridgeService)
            val coordinatesFile = File(getExternalFilesDir(null), "$packageName.location")
            return if (coordinatesFile.exists()) {
                coordinatesFile.readText().trim().ifBlank { "" }
            } else {
                ""
            }
        }

        override fun deleteForcedLocation(packageName: String) {
            CallerGate.enforce(this@BridgeService)
            val coordinatesFile = File(getExternalFilesDir(null), "$packageName.location")
            if (coordinatesFile.exists()) {
                coordinatesFile.delete()
            }
        }

        override fun isLSPosed(): Boolean {
            CallerGate.enforce(this@BridgeService)
            return com.grindrplus.manager.utils.isLSPosed()
        }

        override fun logTaskRun(taskId: String, success: Boolean, error: String?, durationMs: Long) {
            CallerGate.enforce(this@BridgeService)
            try {
                storeTaskRun(taskId, success, error, durationMs, System.currentTimeMillis())
            } catch (_: IllegalStateException) {
                // Older modules don't expect a failure; already logged.
            }
        }

        override fun logTaskRunAt(
            taskId: String,
            success: Boolean,
            error: String?,
            durationMs: Long,
            occurredAt: Long
        ) {
            CallerGate.enforce(this@BridgeService)
            storeTaskRun(taskId, success, error, durationMs, occurredAt)
        }

        override fun getBridgeVersion(): Int {
            CallerGate.enforce(this@BridgeService)
            return BRIDGE_VERSION
        }

        override fun getTaskRuns(): String {
            CallerGate.enforce(this@BridgeService)
            return try {
                this@BridgeService.taskRuns.read()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error reading task runs file")
                throw IllegalStateException("Task runs can't be read")
            }
        }

        override fun clearTaskRuns() {
            CallerGate.enforce(this@BridgeService)
            try {
                this@BridgeService.taskRuns.clear()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error clearing task runs file")
            }
        }

        override fun registerModuleCallback(packageName: String?, callback: IModuleCallback?) {
            CallerGate.enforce(this@BridgeService)
            if (packageName.isNullOrEmpty() || callback == null) return

            val callerPackages = CallerGate.callerPackages(this@BridgeService)
            if (callerPackages.isNotEmpty() && packageName !in callerPackages) {
                throw SecurityException("Caller can't register a callback for $packageName")
            }

            synchronized(moduleCallbacks) {
                // One callback per package: drop any left over from an earlier connection.
                val stale = mutableListOf<IModuleCallback>()
                val count = moduleCallbacks.beginBroadcast()
                try {
                    for (i in 0 until count) {
                        if (moduleCallbacks.getBroadcastCookie(i) == packageName) {
                            stale += moduleCallbacks.getBroadcastItem(i)
                        }
                    }
                } finally {
                    moduleCallbacks.finishBroadcast()
                }
                stale.forEach { moduleCallbacks.unregister(it) }
                moduleCallbacks.register(callback, packageName)
            }
            Logger.d("Module callback registered for $packageName", LogSource.BRIDGE)
        }

        override fun requestTaskRun(packageName: String?, taskId: String?): Boolean {
            CallerGate.enforce(this@BridgeService, ownUidOnly = true)
            if (packageName.isNullOrEmpty() || taskId.isNullOrEmpty()) return false

            var delivered = false
            synchronized(moduleCallbacks) {
                val count = moduleCallbacks.beginBroadcast()
                try {
                    for (i in 0 until count) {
                        if (moduleCallbacks.getBroadcastCookie(i) != packageName) continue
                        try {
                            moduleCallbacks.getBroadcastItem(i).runTask(taskId)
                            delivered = true
                        } catch (e: RemoteException) {
                            Logger.w("Could not reach $packageName to run $taskId", LogSource.BRIDGE)
                        }
                    }
                } finally {
                    moduleCallbacks.finishBroadcast()
                }
            }

            if (!delivered) {
                Logger.w("$packageName isn't running, can't run $taskId now", LogSource.BRIDGE)
            }
            return delivered
        }
    }

    private fun createNotificationChannel(
        channelId: String,
        channelName: String,
        channelDescription: String
    ) {
        val notificationManager: NotificationManager =
            applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (notificationManager.getNotificationChannel(channelId) == null) {
            val importance = if (channelId == FOREGROUND_CHANNEL) {
                NotificationManager.IMPORTANCE_MIN
            } else {
                NotificationManager.IMPORTANCE_DEFAULT
            }

            val channel = NotificationChannel(channelId, channelName, importance).apply {
                description = channelDescription
                if (channelId == FOREGROUND_CHANNEL) {
                    setShowBadge(false)
                    setSound(null, null)
                    enableLights(false)
                    enableVibration(false)
                }
            }
            notificationManager.createNotificationChannel(channel)
            Logger.d("Notification channel created: $channelId", LogSource.BRIDGE)
        }
    }

    private fun createActionIntent(actionType: String, actionData: String): Intent {
        val intent = when (actionType) {
            "COPY" -> Intent("com.grindrplus.COPY_ACTION").apply {
                putExtra("data", actionData)
                setPackage(applicationContext.packageName)
                setClassName(
                    applicationContext.packageName,
                    "${applicationContext.packageName}.bridge.NotificationActionReceiver"
                )
            }

            "VIEW_PROFILE" -> Intent("com.grindrplus.VIEW_PROFILE_ACTION").apply {
                putExtra("profileId", actionData)
                setPackage(applicationContext.packageName)
                setClassName(
                    applicationContext.packageName,
                    "${applicationContext.packageName}.bridge.NotificationActionReceiver"
                )
            }

            "CUSTOM" -> Intent("com.grindrplus.CUSTOM_ACTION").apply {
                putExtra("data", actionData)
                setPackage(applicationContext.packageName)
                setClassName(
                    applicationContext.packageName,
                    "${applicationContext.packageName}.bridge.NotificationActionReceiver"
                )
            }

            else -> Intent("com.grindrplus.DEFAULT_ACTION").apply {
                putExtra("data", actionData)
                setPackage(applicationContext.packageName)
                setClassName(
                    applicationContext.packageName,
                    "${applicationContext.packageName}.bridge.NotificationActionReceiver"
                )
            }
        }

        Logger.d("Action intent created: $actionType", LogSource.BRIDGE)
        return intent
    }

    private fun formatLogEntry(
        level: String,
        source: String,
        message: String,
        hookName: String?
    ): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
            .format(Date())

        return if (hookName != null) {
            "[$timestamp][$source][$level][$hookName] $message\n"
        } else {
            "[$timestamp][$source][$level] $message\n"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isInForeground = false
        Logger.i("BridgeService destroyed", LogSource.BRIDGE)
        ioExecutor.shutdown()
        periodicTasksExecutor.shutdown()
        moduleCallbacks.kill()
    }

    companion object {
        private const val TAG = "BridgeService"
        const val CHANNEL_BLOCKS = "grindr_plus_blocks"
        const val CHANNEL_UNBLOCKS = "grindr_plus_unblocks"
        const val CHANNEL_GENERAL = "grindr_plus_general"

        private const val FOREGROUND_CHANNEL = "bridge_service_channel"
        private const val FOREGROUND_ID = 1001

        /**
         * Marks a start (as `true`) sent because the user opened an app: of all starts, only that
         * one ends a "Stop" or a Force Stop.
         */
        internal const val EXTRA_OPENED = "opened_by_user"

        /** See IBridgeService.getBridgeVersion: raise it with every call added there. */
        private const val BRIDGE_VERSION = 2

        /** Whether the service has its foreground status. A killed process forgets it, rightly so. */
        @Volatile
        internal var isInForeground = false
            private set

        // One of each per process, not per service object: Android can replace the service while the
        // process lives on, and two stores for one file would overwrite each other's changes.
        private val logLock = ReentrantLock()
        private const val MAX_LOG_SIZE = 5 * 1024 * 1024
        private val storesLock = Any()
        private var stores: Stores? = null

        private fun stores(context: Context): Stores = synchronized(storesLock) {
            stores ?: run {
                val folder = context.applicationContext.getExternalFilesDir(null)
                // No folder (storage not ready): don't hold on to a path that leads nowhere.
                Stores(folder).also { if (folder != null) stores = it }
            }
        }

        /** The permanent notification, with the name that fits the launcher icon. */
        private fun foregroundNotification(context: Context): Notification {
            val disguised = runCatching { AppIconManager(context).isDisguised() }.getOrDefault(false)
            val (title, text) = ServiceRules.notificationText(disguised)
            return NotificationCompat.Builder(context, FOREGROUND_CHANNEL)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(StatusBarIcon.of(context))
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setOngoing(true)
                .setShowWhen(false)
                .build()
        }

        /**
         * Shows a changed disguise in the permanent notification, if there is one. Call it on the
         * main thread, where the service also leaves the foreground. Never throws.
         */
        internal fun updateNotification(context: Context) {
            if (!isInForeground) return
            try {
                NotificationManagerCompat.from(context)
                    .notify(FOREGROUND_ID, foregroundNotification(context))
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to update the permanent notification")
            }
        }

        /** The settings file as it is now; null when it is missing or can't be read. */
        internal fun settingsText(context: Context): String? =
            runCatching { stores(context).settings.readIfPresent() }.getOrNull()

        private fun logFileOf(context: Context) = File(context.getExternalFilesDir(null), "grindrplus.log")

        /**
         * Writes to the log file without [Logger], which needs a connected [BridgeClient]: after a
         * boot or an alarm there is none. The line only reaches logcat too once a screen was opened,
         * because that sets Timber up. Never throws; `false` when the line isn't in the file, for
         * example because storage isn't ready.
         */
        internal fun writeToLog(context: Context, level: LogLevel, message: String): Boolean {
            return try {
                val text = Logger.hideJsonText(message)
                Timber.tag(TAG).log(if (level == LogLevel.INFO) Log.INFO else Log.WARN, text)
                if (context.getExternalFilesDir(null) == null) return false
                val file = logFileOf(context)
                checkAndManageLogSize(file)
                appendToLog(file, Logger.fileLine(text, level, LogSource.BRIDGE) + "\n")
                true
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error writing log entry")
                false
            }
        }

        private fun checkAndManageLogSize(logFile: File) {
            logLock.withLock {
                if (logFile.exists() && logFile.length() > MAX_LOG_SIZE) {
                    val backupFile = File("${logFile.absolutePath}.bak")
                    backupFile.takeIf { it.exists() }?.delete()

                    logFile.renameTo(backupFile)
                    logFile.createNewFile()

                    val rotationMessage = "I/${
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                            .format(Date())
                    }/system: Log file rotated due to size limit\n"
                    logFile.appendText(rotationMessage)
                }
            }
        }

        private fun appendToLog(logFile: File, content: String) {
            logLock.withLock {
                if (!logFile.exists()) {
                    logFile.createNewFile()
                }
                logFile.appendText(content)
            }
        }
    }

    private class Stores(folder: File?) {
        val settings = SettingsFileStore(File(folder, "grindrplus.json"))
        val blockEvents = JsonRecordFile(File(folder, "block_events.json"))
        val taskRuns = JsonRecordFile(File(folder, "task_runs.json"))
    }
}

/** The service's own way into the settings, for its periodic checks. */
private class ServiceSettingsBackend(private val store: SettingsFileStore) : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> = try {
        JSONObject(store.read()) to SettingsSource.LIVE
    } catch (e: Exception) {
        Timber.tag("BridgeService").w("Settings not available: ${e.message}")
        null to SettingsSource.DEFAULTS
    }

    override fun savePatch(patch: JSONArray) = store.applyPatch(patch.toString())

    override fun replaceAll(json: JSONObject) = store.replace(json.toString(4))
}

/** A [last] time in the future means the phone's date was wrong then, so it doesn't count. */
internal fun isDue(now: Long, last: Long, intervalMs: Long): Boolean =
    last > now || now - last >= intervalMs

/**
 * The manager's settings file. Every read and write holds one lock, and writes go through a
 * temp file + rename, so nobody ever sees half a file. A blank or damaged file is reported as
 * [IllegalStateException], never as empty settings; only [replace] (Reset / Import) overwrites it.
 */
internal class SettingsFileStore(private val file: File) {
    private val lock = Any()

    fun ensureExists() = synchronized(lock) {
        if (!file.exists()) writeFileAtomically(file, "{}", sync = true)
    }

    /** The settings text; `{}` when there is no file yet (first run). */
    fun read(): String = synchronized(lock) {
        if (!file.exists()) {
            try {
                writeFileAtomically(file, "{}")
            } catch (_: Exception) {
                // Written by the next save.
            }
            return "{}"
        }
        val text = readValid()
        return text
    }

    /** Like [read], but only looks: null when there is no file, and none is created. */
    fun readIfPresent(): String? = synchronized(lock) {
        if (file.exists()) readValid() else null
    }

    /** Replaces the whole file with [text]. Throws [IllegalArgumentException] if it isn't a JSON object. */
    fun replace(text: String) {
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw IllegalArgumentException("Settings aren't valid JSON (${e.javaClass.simpleName})")
        }
        synchronized(lock) {
            write(json.toString(4))
        }
    }

    /** Applies a [ConfigPatch] to the CURRENT file. */
    fun applyPatch(patchJson: String) {
        val patch = try {
            JSONArray(patchJson)
        } catch (e: JSONException) {
            throw IllegalArgumentException("Settings patch isn't valid JSON (${e.javaClass.simpleName})")
        }
        synchronized(lock) {
            val current = readForChange()
            ConfigPatch.apply(current, patch)
            write(current.toString(4))
        }
    }

    /**
     * Takes from an older module's full copy of the settings ([text]) only what such a module really
     * sets itself, for its own [packages], plus hooks and tasks this file doesn't have yet. Its copy
     * dates from its start, so everything else in it may be out of date.
     */
    fun mergeFromOlderModule(text: String, packages: List<String>) {
        val copy = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw IllegalArgumentException("Settings aren't valid JSON (${e.javaClass.simpleName})")
        }
        val copyClones = copy.optJSONObject("clones") ?: return // From before clone support.
        synchronized(lock) {
            val current = readForChange()
            val clones = current.objectAt("clones")
            for (packageName in packages) {
                val from = copyClones.optJSONObject(packageName) ?: continue
                val to = clones.objectAt(packageName)
                for (key in SET_BY_OLDER_MODULES) {
                    if (from.has(key)) to.put(key, from.get(key))
                }
                for (group in listOf("hooks", "tasks")) {
                    val fromGroup = from.optJSONObject(group) ?: continue
                    val toGroup = to.objectAt(group)
                    fromGroup.keys().forEach { name ->
                        if (!toGroup.has(name)) toGroup.put(name, fromGroup.get(name))
                    }
                }
            }
            write(current.toString(4))
        }
    }

    private fun JSONObject.objectAt(key: String): JSONObject =
        optJSONObject(key) ?: JSONObject().also { put(key, it) }

    /**
     * Lock held. The current settings, with those from before clone support moved to today's layout:
     * a change creates "clones", and they would never be moved after that.
     */
    private fun readForChange(): JSONObject {
        val current = if (file.exists()) JSONObject(readValid()) else JSONObject()
        if (current.has("hooks")) Config.moveToCloneFormat(current)
        return current
    }

    /** Lock held. */
    private fun readValid(): String {
        val text = try {
            file.readText()
        } catch (e: Exception) {
            throw IllegalStateException("Settings file can't be read: ${e.message}")
        }
        if (text.isBlank()) throw IllegalStateException("Settings file is empty")
        try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw IllegalStateException("Settings file is damaged (${e.javaClass.simpleName})")
        }
        return text
    }

    /** Lock held. */
    private fun write(text: String) {
        try {
            writeFileAtomically(file, text, sync = true)
        } catch (e: Exception) {
            throw IllegalStateException("Settings file can't be written: ${e.message}")
        }
    }

    private companion object {
        val SET_BY_OLDER_MODULES = listOf(
            "current_location", "current_location_name", "forced_coordinates",
            "android_device_id", "command_prefix", "reset_database"
        )
    }
}

/**
 * A JSON array of records (block events, task runs) kept in one file: stored before returning,
 * written atomically, capped to the newest [maxEntries]. A damaged file is moved aside and a
 * fresh one started, so one bad write never blocks every later record. A file that just can't be
 * read right now is left alone: that is an [IOException] for the caller.
 */
internal class JsonRecordFile(private val file: File, private val maxEntries: Int = MAX_RECORDS) {
    private val lock = Any()

    /** Adds [record], unless one of the newest [REPEAT_WINDOW] records is the [sameAs] one. */
    fun append(record: JSONObject, sameAs: ((JSONObject) -> Boolean)? = null): Unit = synchronized(lock) {
        val records = readOrStartFresh()
        if (sameAs != null) {
            val oldest = (records.length() - REPEAT_WINDOW).coerceAtLeast(0)
            for (i in oldest until records.length()) {
                if (records.optJSONObject(i)?.let(sameAs) == true) return
            }
        }
        records.put(record)
        writeFileAtomically(file, newest(records, maxEntries).toString())
    }

    fun read(): String = synchronized(lock) {
        readOrStartFresh().toString()
    }

    fun clear() = synchronized(lock) {
        deleteAside()
        writeFileAtomically(file, "[]")
    }

    /** Lock held. */
    private fun readOrStartFresh(): JSONArray {
        if (!file.exists()) return JSONArray()
        val text = file.readText()
        if (text.isBlank()) return JSONArray()
        try {
            return JSONArray(text)
        } catch (_: JSONException) {
            moveAside()
            return JSONArray()
        }
    }

    private fun moveAside() {
        deleteAside() // Only the newest damaged copy is worth keeping.
        val aside = File(file.parentFile, "${file.name}.bad-${System.currentTimeMillis()}")
        if (!file.renameTo(aside)) throw IOException("${file.name} is damaged and can't be moved aside")
    }

    /** Damaged copies hold the same names and ids as the list itself. */
    private fun deleteAside() {
        file.parentFile?.listFiles()
            ?.filter { it.name.startsWith("${file.name}.bad-") }
            ?.forEach { it.delete() }
    }

    companion object {
        /** Keeps the list readable in one binder call. */
        const val MAX_RECORDS = 2000
        private const val REPEAT_WINDOW = 200

        internal fun newest(records: JSONArray, max: Int): JSONArray {
            if (records.length() <= max) return records
            val trimmed = JSONArray()
            for (i in records.length() - max until records.length()) trimmed.put(records.get(i))
            return trimmed
        }
    }
}
