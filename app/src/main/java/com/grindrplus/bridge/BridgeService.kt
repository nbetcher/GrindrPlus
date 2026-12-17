package com.grindrplus.bridge

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteCallbackList
import android.os.RemoteException
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.grindrplus.core.Config
import com.grindrplus.core.ConfigPatch
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.SettingsBackend
import com.grindrplus.core.SettingsSource
import com.grindrplus.core.connections.writeFileAtomically
import com.grindrplus.manager.fetchNotifs
import com.grindrplus.manager.fetchRemoteSpoof
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@SuppressLint("MissingPermission")
class BridgeService : Service() {
    private val settingsStore by lazy { SettingsFileStore(File(getExternalFilesDir(null), "grindrplus.json")) }
    private val logFile by lazy { File(getExternalFilesDir(null), "grindrplus.log") }
    private val blockEvents by lazy { JsonRecordFile(File(getExternalFilesDir(null), "block_events.json")) }
    private val taskRuns by lazy { JsonRecordFile(File(getExternalFilesDir(null), "task_runs.json")) }
    private val periodicTasksScheduled = AtomicBoolean(false)
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val logLock = ReentrantLock()
    private val MAX_LOG_SIZE = 5 * 1024 * 1024
    private val periodicTasksExecutor = Executors.newSingleThreadScheduledExecutor()
    private val moduleCallbacks = RemoteCallbackList<IModuleCallback>()

    private var isForegroundStarted = false

    override fun onCreate() {
        super.onCreate()
        Logger.i("BridgeService created", LogSource.BRIDGE)

        Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
        initializeFiles()
    }

    override fun onBind(intent: Intent?): IBinder {
        Logger.i("BridgeService bound", LogSource.BRIDGE)
        startForegroundSafely()
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Logger.i("BridgeService started", LogSource.BRIDGE)

        startForegroundSafely()

        return START_STICKY
    }

    private fun startForegroundSafely() {
        if (isForegroundStarted) {
            return
        }

        try {
            val channelId = "bridge_service_channel"
            createNotificationChannel(channelId, "GrindrPlus Background Service", "Keeps GrindrPlus running in background")

            val notification = NotificationCompat.Builder(this, channelId)
                .setContentTitle("GrindrPlus")
                .setContentText("Background service active")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setOngoing(true)
                .setShowWhen(false)
                .build()

            try {
                if (periodicTasksScheduled.compareAndSet(false, true)) periodicTasksExecutor.scheduleWithFixedDelay(
                    {
                        try {
                            // Runs without the manager's screens having loaded the settings:
                            // load them here straight from the file this service owns.
                            if (!Config.isConfigLoaded) {
                                Config.initialize(null, ServiceSettingsBackend())
                                if (!Config.isConfigLoaded) return@scheduleWithFixedDelay
                            }

                            val now = System.currentTimeMillis()
                            val intervalHours = (Config.get("news_fetch_interval_hours", 6) as Number).toLong()

                            if (intervalHours > 0) {
                                val lastFetchMs = (Config.get("last_news_fetch_ms", 0L) as Number).toLong()
                                val intervalMs = intervalHours * 60L * 60L * 1000L
                                if (now - lastFetchMs >= intervalMs) {
                                    runBlocking { fetchNotifs(this@BridgeService) }
                                }
                            }

                            if (Config.get("auto_update_spoof", true) as Boolean) {
                                val spoofIntervalHours = if (intervalHours > 0) intervalHours else 6L
                                val lastSpoofMs = (Config.get("last_spoof_fetch_ms", 0L) as Number).toLong()
                                if (now - lastSpoofMs >= spoofIntervalHours * 60L * 60L * 1000L) {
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

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    1001,
                    notification,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    } else {
                        0
                    }
                )
            } else {
                startForeground(1001, notification)
            }

            isForegroundStarted = true
            Logger.i("Foreground service started successfully", LogSource.BRIDGE)

        } catch (e: Exception) {
            Logger.w("Failed to start foreground service: ${e.message}", LogSource.BRIDGE)
            Logger.writeRaw(e.stackTraceToString())

            // If we can't start as foreground, continue as normal service
            // The service will still work, just won't be protected from being killed
            isForegroundStarted = false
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

    /** The service's own way into the settings, for its periodic checks. */
    private inner class ServiceSettingsBackend : SettingsBackend {
        override fun load(): Pair<JSONObject?, SettingsSource> = try {
            JSONObject(settingsStore.read()) to SettingsSource.LIVE
        } catch (e: Exception) {
            Timber.tag(TAG).w("Settings not available: ${e.message}")
            null to SettingsSource.DEFAULTS
        }

        override fun savePatch(patch: JSONArray) = settingsStore.applyPatch(patch.toString())

        override fun replaceAll(json: JSONObject) = settingsStore.replace(json.toString(4))
    }

    private fun storeBlockEvent(
        profileId: String,
        displayName: String,
        isBlock: Boolean,
        packageName: String,
        occurredAt: Long
    ) {
        // Stored before the call returns: the module deletes its copy as soon as it does.
        try {
            blockEvents.append(JSONObject().apply {
                put("profileId", profileId)
                put("displayName", displayName)
                put("eventType", if (isBlock) "block" else "unblock")
                put("timestamp", occurredAt)
                put("packageName", packageName)
            })
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error logging block event")
            return
        }
        Logger.d(
            "Logged ${if (isBlock) "block" else "unblock"} event " +
                    "for profile ${profileId.take(profileId.length - 4) + "****"}",
            LogSource.BRIDGE
        )
    }

    private fun storeTaskRun(
        taskId: String,
        success: Boolean,
        error: String?,
        durationMs: Long,
        occurredAt: Long
    ) {
        try {
            taskRuns.append(JSONObject().apply {
                put("taskId", taskId)
                put("success", success)
                put("error", error ?: JSONObject.NULL)
                put("timestamp", occurredAt)
                put("durationMs", durationMs)
            })
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error logging task run")
            return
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

        /** Explicit full replacement (Reset / Import). Ordinary changes use [applyConfigPatch]. */
        override fun setConfig(config: String?) {
            CallerGate.enforce(this@BridgeService)
            Logger.d("setConfig() called")
            settingsStore.replace(config ?: throw IllegalArgumentException("No settings given"))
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
                    checkAndManageLogSize()
                    val formattedLog = formatLogEntry(level, source, message, hookName)
                    appendToLog(formattedLog)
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
                    checkAndManageLogSize()
                    appendToLog(content + (if (!content.endsWith("\n")) "\n" else ""))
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
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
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
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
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
            storeBlockEvent(profileId, displayName, isBlock, packageName, System.currentTimeMillis())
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
                "[]"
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
            storeTaskRun(taskId, success, error, durationMs, System.currentTimeMillis())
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

        override fun getTaskRuns(): String {
            CallerGate.enforce(this@BridgeService)
            return try {
                this@BridgeService.taskRuns.read()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error reading task runs file")
                "[]"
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

        override fun requestTaskRun(packageName: String?, taskId: String?) {
            CallerGate.enforce(this@BridgeService, ownUidOnly = true)
            if (packageName.isNullOrEmpty() || taskId.isNullOrEmpty()) return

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
            val importance = if (channelId == "bridge_service_channel") {
                NotificationManager.IMPORTANCE_MIN
            } else {
                NotificationManager.IMPORTANCE_DEFAULT
            }

            val channel = NotificationChannel(channelId, channelName, importance).apply {
                description = channelDescription
                if (channelId == "bridge_service_channel") {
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

        Logger.d("Action intent created: $actionType with data: $actionData", LogSource.BRIDGE)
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

    private fun checkAndManageLogSize() {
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

    private fun appendToLog(content: String) {
        logLock.withLock {
            if (!logFile.exists()) {
                logFile.createNewFile()
            }
            logFile.appendText(content)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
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
    }
}

/**
 * The manager's settings file. Every read and write holds one lock, and writes go through a
 * temp file + rename, so nobody ever sees half a file. A blank or damaged file is reported as
 * [IllegalStateException], never as empty settings; only [replace] (Reset / Import) overwrites it.
 */
internal class SettingsFileStore(private val file: File) {
    private val lock = Any()

    fun ensureExists() = synchronized(lock) {
        if (!file.exists()) writeFileAtomically(file, "{}")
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

    /** Replaces the whole file with [text]. Throws [IllegalArgumentException] if it isn't a JSON object. */
    fun replace(text: String) {
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw IllegalArgumentException("Settings aren't valid JSON: ${e.message}")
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
            throw IllegalArgumentException("Settings patch isn't valid JSON: ${e.message}")
        }
        synchronized(lock) {
            val current = if (file.exists()) JSONObject(readValid()) else JSONObject()
            ConfigPatch.apply(current, patch)
            write(current.toString(4))
        }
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
            throw IllegalStateException("Settings file is damaged: ${e.message}")
        }
        return text
    }

    /** Lock held. */
    private fun write(text: String) {
        try {
            writeFileAtomically(file, text)
        } catch (e: Exception) {
            throw IllegalStateException("Settings file can't be written: ${e.message}")
        }
    }
}

/**
 * A JSON array of records (block events, task runs) kept in one file: stored before returning,
 * written atomically, capped to the newest [maxEntries]. A damaged file is moved aside and a
 * fresh one started, so one bad write never blocks every later record.
 */
internal class JsonRecordFile(private val file: File, private val maxEntries: Int = MAX_RECORDS) {
    private val lock = Any()

    fun append(record: JSONObject) = synchronized(lock) {
        val records = readOrStartFresh()
        records.put(record)
        writeFileAtomically(file, newest(records, maxEntries).toString())
    }

    fun read(): String = synchronized(lock) {
        readOrStartFresh().toString()
    }

    fun clear() = synchronized(lock) {
        writeFileAtomically(file, "[]")
    }

    /** Lock held. */
    private fun readOrStartFresh(): JSONArray {
        if (!file.exists()) return JSONArray()
        val text = try {
            file.readText()
        } catch (_: Exception) {
            null
        }
        if (text != null && text.isBlank()) return JSONArray()
        if (text != null) {
            try {
                return JSONArray(text)
            } catch (_: JSONException) {
                // Damaged: fall through.
            }
        }
        moveAside()
        return JSONArray()
    }

    private fun moveAside() {
        val aside = File(file.parentFile, "${file.name}.bad-${System.currentTimeMillis()}")
        if (!file.renameTo(aside)) file.delete()
    }

    companion object {
        /** Keeps the list readable in one binder call. */
        const val MAX_RECORDS = 2000

        internal fun newest(records: JSONArray, max: Int): JSONArray {
            if (records.length() <= max) return records
            val trimmed = JSONArray()
            for (i in records.length() - max until records.length()) trimmed.put(records.get(i))
            return trimmed
        }
    }
}
