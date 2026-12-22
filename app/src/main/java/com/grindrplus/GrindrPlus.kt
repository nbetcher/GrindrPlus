package com.grindrplus

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Application.ActivityLifecycleCallbacks
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.grindrplus.bridge.BridgeClient
import com.grindrplus.commands.LeftoverResets
import com.grindrplus.core.Config
import com.grindrplus.core.EventManager
import com.grindrplus.core.GrindrSession
import com.grindrplus.core.InstanceManager
import com.grindrplus.core.ListImport
import com.grindrplus.core.Logger
import com.grindrplus.core.LogSource
import com.grindrplus.core.ManagerSettingsBackend
import com.grindrplus.core.ResetStep
import com.grindrplus.core.SettingsSource
import com.grindrplus.core.TaskScheduler
import com.grindrplus.core.connections.DailyFile
import com.grindrplus.core.connections.DelaySeed
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.connections.ManagerLink
import com.grindrplus.core.connections.ManagerOutbox
import com.grindrplus.core.connections.ServerCallLine
import com.grindrplus.core.connections.SettingsCache
import com.grindrplus.core.connections.writeFileAtomically
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.HookGate
import com.grindrplus.core.grindr.K
import com.grindrplus.core.grindr.NameTableLoader
import com.grindrplus.utils.GrindrValues
import com.grindrplus.utils.Guard
import com.grindrplus.utils.TaskManager
import com.grindrplus.core.http.Client
import com.grindrplus.core.http.Interceptor
import com.grindrplus.core.resetStep
import com.grindrplus.hooks.ForcedLocation
import com.grindrplus.hooks.Place
import com.grindrplus.hooks.SpoofedCoordinates
import com.grindrplus.hooks.antiblock.BlockAlerts
import com.grindrplus.hooks.chat.SendErrors
import com.grindrplus.hooks.profile.SlowPages
import com.grindrplus.persistence.GPDatabase
import com.grindrplus.utils.HookManager
import com.grindrplus.utils.PCHIP
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.callMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.measureTimeMillis
import androidx.core.net.toUri
import timber.log.Timber

@SuppressLint("StaticFieldLeak")
object GrindrPlus {
    lateinit var context: Context
        private set
    lateinit var classLoader: ClassLoader
        private set
    lateinit var database: GPDatabase
        private set
    /** Manager process only. Grindr talks to the manager through [managerLink]. */
    lateinit var bridgeClient: BridgeClient
        internal set
    /** Grindr process only. */
    lateinit var managerLink: ManagerLink
        private set
    lateinit var instanceManager: InstanceManager
        private set
    lateinit var httpClient: Client
        private set
    /** All of the mod's own calls to Grindr's servers go through this line. */
    lateinit var serverLine: ServerCallLine
        private set
    lateinit var packageName: String
        private set

    lateinit var hookManager: HookManager

    val isServerLineReady: Boolean
        get() = ::serverLine.isInitialized


    /**
     * The profile id logged in right now: empty when logged out, the new one straight after a login
     * or an account switch. Only where the name table has no way to ask Grindr is it the id fetched
     * from the server at start.
     */
    val myProfileId: String
        get() = if (GrindrNames.has(K.USERSESSION_USER_SESSION_OWN_PROFILE_ID)) {
            GrindrSession.ownProfileId().orEmpty()
        } else {
            fetchedProfileId
        }
    @Volatile private var fetchedProfileId: String = ""

    var hasCheckedVersions = false
    var shouldShowVersionMismatchDialog = false
    /** "NAME, CODE" of the running Grindr, for the not-supported dialog. */
    private var runningGrindrVersion = ""
    var shouldShowBridgeConnectionError = false

    private var isInitialized = false
    private var isMainInitialized = false
    private var isInstanceManagerInitialized = false

    var spline = PCHIP(
        listOf(
            1238563200L to 0,          // 2009-04-01
            1285027200L to 1000000,    // 2010-09-21
            1462924800L to 35512000,   // 2016-05-11
            1501804800L to 132076000,  // 2017-08-04
            1546547829L to 201948000,  // 2019-01-03
            1618531200L to 351220000,  // 2021-04-16
            1636150385L to 390338000,  // 2021-11-05
            1637963460L to 394800000,  // 2021-11-26
            1680393600L to 505225000,  // 2023-04-02
            1717200000L to 630495000,  // 2024-06-01
            1717372800L to 634942000,  // 2024-06-03
            1729950240L to 699724000,  // 2024-10-26
            1732986600L to 710609000,  // 2024-11-30
            1733349060L to 711676000,  // 2024-12-04
            1735229820L to 718934000,  // 2024-12-26
            1738065780L to 730248000,  // 2025-01-29
            1739059200L to 733779000,  // 2025-02-09
            1741564800L to 744008000   // 2025-03-10
        )
    )

    val currentActivity: Activity?
        get() = currentActivityRef?.get()

    // Looked up when used, never at object creation: the name table is installed after this object starts.
    internal val userAgent get() = GrindrNames.name(K.HTTP_USER_AGENT) // search for 'grindr3/'
    internal val userSession get() = GrindrNames.name(K.USERSESSION_USER_SESSION) // search for 'com.grindrapp.android.storage.UserSessionImpl$1'
    private val deviceInfo
        get() = GrindrNames.name(K.DEVICE_DEVICE_INFO) // search for 'AdvertisingIdClient.Info("00000000-0000-0000-0000-000000000000", true)'
    internal val grindrLocationProvider get() = GrindrNames.name(K.LOCATION_GRINDR_LOCATION_PROVIDER) // search for 'system settings insufficient for location request, attempting to resolve'

    private val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            try {
                Logger.e("Background work failed: ${t.javaClass.simpleName}: ${t.message}", LogSource.MODULE)
                Logger.writeRaw(t.stackTraceToString())
            } catch (_: Throwable) {
                Timber.tag("GrindrPlus").e(t, "Background work failed")
            }
        }
    )
    private val taskScheduer = TaskScheduler(ioScope)
    internal val taskManager = TaskManager(taskScheduer)
    private var currentActivityRef: WeakReference<Activity>? = null

    private val splineDataEndpoint =
        "${com.grindrplus.core.Constants.REPO_RAW}/spline.json"

    val serverNotifications = EventManager.serverNotifications

    /** Launch wait for the manager when a saved copy of the settings exists. */
    private const val MANAGER_LAUNCH_WAIT_MS = 1500L
    /** Launch wait when there is no saved copy (first launch, data cleared): defaults are the risk. */
    private const val MANAGER_FIRST_LAUNCH_WAIT_MS = 5000L
    /** Still not connected this long after launch: tell the user (once per launch). */
    private const val BRIDGE_CHECK_DELAY_MS = 8000L
    /** Live settings arriving this soon after launch still count as "this start" for a reset. */
    private const val RESET_WINDOW_MS = 30_000L
    /** How long a crash may wait for its last log lines to reach the manager. */
    private const val CRASH_FLUSH_MS = 1000L
    private const val OWN_ID_RETRY_START_MS = 15_000L
    private const val OWN_ID_RETRY_MAX_MS = 10 * 60_000L

    private val ownIdFetchRunning = AtomicBoolean(false)
    private val bridgeErrorShown = AtomicBoolean(false)
    private val restartHintShown = AtomicBoolean(false)
    @Volatile private var shouldShowRestartHint = false
    /** The forced location the user was already told can't be used. */
    @Volatile private var refusedLocation = ""
    private val resetLock = Any()
    @Volatile private var startedAt = 0L

    /**
     * [moduleApk] is the mod's own APK, used to find the built-in name tables when the class
     * loader doesn't serve them (LSPatch); null when unknown.
     */
    fun init(application: Application, moduleApk: File?) {

        if (isInitialized) {
            Logger.d("GrindrPlus already initialized, skipping", LogSource.MODULE)
            return
        }

        startedAt = SystemClock.elapsedRealtime()
        setupCrashLogging()

        this.context = application
        this.packageName = application.packageName

        val settingsCache = SettingsCache(File(context.filesDir, "grindrplus_settings.json"))
        val outbox = ManagerOutbox(File(context.filesDir, "grindrplus_outbox.jsonl"))
        this.managerLink = ManagerLink(context, ioScope, settingsCache, outbox)
        managerLink.onTaskRequested { taskId ->
            Logger.d("Manual trigger received for task: $taskId", LogSource.MODULE)
            taskManager.triggerTask(taskId)
        }
        managerLink.onRefused { reportBridgeProblem() }

        Logger.initialize(context, managerLink)
        Logger.i("Initializing GrindrPlus...", LogSource.MODULE)

        // Installs the name table before any hook registers; no usable table stops start-up below.
        loadNameTable(application, moduleApk)

        // The only wait on the main thread: a short window for the manager, then go on without it.
        // With no saved copy the fallback is plain defaults, so that one launch waits longer.
        val hasSavedCopy = settingsCache.hasCopy()
        val launchWaitMs = if (hasSavedCopy) MANAGER_LAUNCH_WAIT_MS else MANAGER_FIRST_LAUNCH_WAIT_MS
        managerLink.start()
        val connected = managerLink.awaitConnected(launchWaitMs)
        if (!connected) {
            Logger.w("Manager not connected after $launchWaitMs ms, starting without waiting for it", LogSource.MODULE)
        }

        Config.initialize(packageName, ManagerSettingsBackend(managerLink))

        // Per-install delay timing keys off a random seed Grindr never sees (an Android-ID-derived
        // one would be predictable to Grindr): the seed baked into the patched app, else a seed
        // file kept in Grindr's own data. Read lazily, never logged.
        HumanDelay.setSeedSource {
            DelaySeed.resolve(
                openAsset = { name ->
                    try {
                        application.assets.open(name)
                    } catch (_: FileNotFoundException) {
                        null
                    }
                },
                filesDir = context.filesDir,
                newRandomSeed = { SecureRandom().nextLong() },
            )
        }

        // Whatever the settings source: if the link is still down a few seconds in, say so once.
        Handler(Looper.getMainLooper()).postDelayed({
            if (!managerLink.isConnected) reportBridgeProblem()
        }, BRIDGE_CHECK_DELAY_MS)

        // Legacy cleanup: remove the grindrplus.dex file that was unnecessarily copied on every launch.
        // This line can be removed in a future version once all users have updated.
        context.filesDir.resolve("grindrplus.dex").delete()

        this.classLoader = context.classLoader
        this.database = GPDatabase.create(context)
        this.hookManager = HookManager()
        this.instanceManager = InstanceManager(classLoader)

        if (connected) {
            // Answered from what the link fetched on connect; no call to the manager here.
            applyOneTimeInstructions()
        }

        managerLink.onConnected {
            if (Config.reloadFromManager()) {
                onLiveSettingsLoaded()
            }
            applyOneTimeInstructions()
        }

        registerActivityLifecycleCallbacks(application)

        if (shouldShowVersionMismatchDialog) {
            Logger.i("This Grindr version isn't supported, stopping initialization", LogSource.MODULE)
            return
        }

        try {
            Logger.d("Setting Up Instance Manager", LogSource.MODULE)
            setupInstanceManager()
            Logger.d("Setting Up Notification Hook", LogSource.MODULE)
            setupServerNotificationHook()
        } catch (t: Throwable) {
            Logger.e("Failed to hook critical classes: ${t.message}", LogSource.MODULE)
            Logger.writeRaw(t.stackTraceToString())
            showToast(Toast.LENGTH_LONG, "Failed to hook critical classes: ${t.message}")
            return
        }

        loadSpline()

        try {
            val initTime = measureTimeMillis { initializeCore() }
            Logger.i("Initialization completed in $initTime ms", LogSource.MODULE)
            isInitialized = true
        } catch (t: Throwable) {
            Logger.e("Failed to initialize: ${t.message}", LogSource.MODULE)
            Logger.writeRaw(t.stackTraceToString())
            showToast(Toast.LENGTH_LONG, "Failed to initialize: ${t.message}")
            return
        }

        try {
            BlockAlerts.start()
        } catch (t: Throwable) {
            Logger.e("Failed to start block alerts: ${t.message}", LogSource.MODULE)
            Logger.writeRaw(t.stackTraceToString())
        }
        val logSkipped = { message: String -> Logger.w(message, LogSource.MODULE) }
        Guard.step("explaining refused messages", logSkipped) { SendErrors.start() }
        Guard.step("watching for black profile pages", logSkipped) { SlowPages.start() }
    }

    /**
     * The settings just switched to the manager's live copy, after start-up went on without it.
     * Values read at each use (location, toasts, prefix) follow by themselves and tasks are
     * reloaded. Hooks are not started or stopped in a running Grindr, most can't be: when a switch
     * turns out different, the user is asked to restart. Runs on the manager link's worker,
     * outside the settings lock.
     */
    private fun onLiveSettingsLoaded() {
        try {
            // The user asked for a reset at this start; much later it would take data saved since.
            if (SystemClock.elapsedRealtime() - startedAt < RESET_WINDOW_MS) resetIfRequested()

            if (::hookManager.isInitialized) {
                hookManager.registerHooks(init = false) // Only adds missing switches to the settings.
                val changed = hookManager.changedSinceStart()
                if (changed.isNotEmpty()) {
                    Logger.w("Settings arrived late, a restart is needed for: ${changed.joinToString()}", LogSource.MODULE)
                    reportLateSettings()
                }
            }
            // Tasks are registered once the HTTP client exists; before that there is nothing to reload.
            if (::httpClient.isInitialized) {
                taskManager.reloadTasks()
            }
        } catch (t: Throwable) {
            Logger.e("Failed to apply live settings: ${t.message}", LogSource.MODULE)
            Logger.writeRaw(t.stackTraceToString())
        }
    }

    /**
     * The manager is still unreachable, or refused this app: show the bridge-error dialog once
     * this launch (now if an activity is showing, else when the next one opens).
     */
    private fun reportBridgeProblem() {
        runOnMainThread {
            if (bridgeErrorShown.get()) return@runOnMainThread
            val activity = currentActivity
            if (activity != null && !activity.isFinishing) {
                if (bridgeErrorShown.compareAndSet(false, true)) {
                    showBridgeConnectionError(activity)
                }
            } else {
                shouldShowBridgeConnectionError = true
            }
        }
    }

    /** Says once per launch that a restart is needed; when no screen is open, at the next one. */
    private fun reportLateSettings() {
        runOnMainThread {
            if (restartHintShown.get()) return@runOnMainThread
            val activity = currentActivity
            if (activity != null && !activity.isFinishing) {
                if (restartHintShown.compareAndSet(false, true)) showRestartHint(activity)
            } else {
                shouldShowRestartHint = true
            }
        }
    }

    private fun showRestartHint(activity: Activity) {
        try {
            AlertDialog.Builder(activity)
                .setTitle("Restart needed")
                .setMessage("Your settings arrived late. Restart Grindr to use them.")
                .setPositiveButton("Restart") { _, _ -> restartGrindr() }
                .setNegativeButton("Later") { dialog, _ -> dialog.dismiss() }
                .show()
        } catch (e: Exception) {
            Logger.e("Failed to show restart dialog: ${e.message}", LogSource.MODULE)
            showToast(Toast.LENGTH_LONG, "Your settings arrived late. Restart Grindr to use them.")
        }
    }

    /**
     * Applies the manager's one-time instructions: a new device ID and the forced location.
     * Runs at launch (when connected) and again each time the manager link connects.
     */
    private fun applyOneTimeInstructions() {
        val instructions = managerLink.oneTimeInstructions(packageName) ?: return

        if (instructions.regenAndroidId && managerLink.takeRegenAndroidId()) {
            Logger.i("Generating new Android device ID", LogSource.MODULE)
            val androidId = java.util.UUID.randomUUID()
                .toString().replace("-", "").lowercase().take(16)
            Config.put("android_device_id", androidId)
        }

        val forcedCoordinates = instructions.forcedLocation
        val currentForced = Config.get("forced_coordinates", "") as String

        if (forcedCoordinates.isNotEmpty()) {
            val place = SpoofedCoordinates.parse(forcedCoordinates)
            if (place == null) {
                Logger.w("The forced location has a wrong format", LogSource.MODULE)
                // Said out loud: otherwise the real position could be in use without the user knowing.
                // Once: this runs twice at a start and again at every reconnect.
                if (forcedCoordinates != refusedLocation) {
                    refusedLocation = forcedCoordinates
                    showToast(
                        Toast.LENGTH_LONG,
                        if (SpoofedCoordinates.forced() != null) {
                            "The new forced location isn't valid. The old one stays on."
                        } else {
                            "The forced location isn't valid, so it isn't used."
                        }
                    )
                }
            } else if (place == Place(0.0, 0.0)) {
                Logger.w("Ignoring an empty forced location", LogSource.MODULE)
            } else if (currentForced != forcedCoordinates) {
                Logger.i("Using the forced location", LogSource.MODULE)
                Config.put("forced_coordinates", forcedCoordinates)
            }
        } else if (currentForced != "") {
            Logger.i("Clearing previously set forced coordinates", LogSource.MODULE)
            val wasOn = SpoofedCoordinates.forced() != null
            Config.put("forced_coordinates", "")
            if (wasOn) showToast(Toast.LENGTH_LONG, ForcedLocation.offMessage())
        }
    }

    private fun setupServerNotificationHook() {
        // Only block alerts read these events; without these names there is nothing to hook.
        val notificationKeys = listOf(
            K.NETWORK_SERVER_NOTIFICATION,
            K.NETWORK_SERVER_NOTIFICATION_GET_NOTIFICATION_ID,
            K.NETWORK_SERVER_NOTIFICATION_GET_PAYLOAD,
            K.NETWORK_SERVER_NOTIFICATION_GET_STATUS
        )
        // Newer Grindr keeps the type and ref values only in fields (no getter), so each comes
        // from its getter where there is one, else from its field.
        val getterOrField = listOf(
            K.NETWORK_SERVER_NOTIFICATION_GET_TYPE_VALUE to K.NETWORK_SERVER_NOTIFICATION_TYPE_VALUE,
            K.NETWORK_SERVER_NOTIFICATION_GET_REF_VALUE to K.NETWORK_SERVER_NOTIFICATION_REF_VALUE
        )
        if (!notificationKeys.all { GrindrNames.has(it) } ||
            getterOrField.any { (getter, field) -> GrindrNames.firstResolved(getter, field) == null }
        ) {
            Logger.w("Server notification names are not available on this Grindr version, skipping", LogSource.MODULE)
            return
        }
        try {
            // Kotlin's extra constructor for default values calls the normal one: hooking both would
            // report one notification twice.
            val constructors = classLoader.loadClass(GrindrNames.name(K.NETWORK_SERVER_NOTIFICATION))
                .declaredConstructors
                .filter { c -> c.parameterTypes.none { it.name == "kotlin.jvm.internal.DefaultConstructorMarker" } }
            for (constructor in constructors) constructor.hook(HookStage.AFTER) { param ->
                try {
                    val serverNotification = param.thisObject()
                    val typeValue = GrindrValues.read(
                        serverNotification,
                        K.NETWORK_SERVER_NOTIFICATION_GET_TYPE_VALUE,
                        K.NETWORK_SERVER_NOTIFICATION_TYPE_VALUE
                    ) as String
                    val notificationId = callMethod(serverNotification, GrindrNames.name(K.NETWORK_SERVER_NOTIFICATION_GET_NOTIFICATION_ID)) as String?
                    val payload = callMethod(serverNotification, GrindrNames.name(K.NETWORK_SERVER_NOTIFICATION_GET_PAYLOAD)) as JSONObject?
                    val status = callMethod(serverNotification, GrindrNames.name(K.NETWORK_SERVER_NOTIFICATION_GET_STATUS)) as Int?
                    val refValue = GrindrValues.read(
                        serverNotification,
                        K.NETWORK_SERVER_NOTIFICATION_GET_REF_VALUE,
                        K.NETWORK_SERVER_NOTIFICATION_REF_VALUE
                    ) as String?

                    EventManager.emitServerNotification(typeValue, notificationId, payload, status, refValue)
                    Logger.d("ServerNotification hooked and event emitted: $typeValue", LogSource.MODULE)
                } catch (e: Exception) {
                    Logger.e("Failed to emit server notification event: ${e.message}", LogSource.MODULE)
                }
            }
        } catch (e: Exception) {
            Logger.e("Failed to setup server notification hook: ${e.message}", LogSource.MODULE)
        }
    }

    private fun registerActivityLifecycleCallbacks(application: Application) {
        application.registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var startedActivities = 0
            private var restartingScreen = false

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                when {
                    isActivityNamed(activity, K.AGE_VERIFICATION_AGE_VERIFICATION_ACTIVITY) -> {
                        showAgeVerificationComplianceDialog(activity)
                    }
                    isActivityNamed(activity, K.BROWSE_BROWSE_EXPLORE_MAP_ACTIVITY) -> {
                        if ((Config.get("maps_api_key", "") as String).isEmpty()) {
                            // Only ask when the manager has said this isn't LSPosed.
                            if (managerLink.isConnected && !managerLink.isLSPosed()) {
                                showMapsApiKeyDialog(activity)
                            }
                        }
                    }
                    shouldShowBridgeConnectionError -> {
                        if (!managerLink.isConnected && bridgeErrorShown.compareAndSet(false, true)) {
                            showBridgeConnectionError(activity)
                        }
                        shouldShowBridgeConnectionError = false
                    }
                    shouldShowVersionMismatchDialog -> {
                        showVersionMismatchDialog(activity)
                        shouldShowVersionMismatchDialog = false
                    }
                    shouldShowRestartHint -> {
                        if (restartHintShown.compareAndSet(false, true)) showRestartHint(activity)
                        shouldShowRestartHint = false
                    }
                }

                ListImport.offerLeftover(activity)
            }

            override fun onActivityStarted(activity: Activity) {
                // Only from none to one: moving between Grindr's own screens isn't opening it.
                if (startedActivities++ == 0 && !restartingScreen) managerLink.grindrInFront()
                restartingScreen = false
            }

            override fun onActivityResumed(activity: Activity) {
                Logger.d("Resuming activity: ${activity.javaClass.name}", LogSource.MODULE)
                currentActivityRef = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                Logger.d("Pausing activity: ${activity.javaClass.name}", LogSource.MODULE)
                if (currentActivity == activity) {
                    currentActivityRef = null
                }
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                // Turning the phone stops the screen and starts it again: also not opening Grindr.
                restartingScreen = activity.isChangingConfigurations
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

            override fun onActivityDestroyed(activity: Activity) {
                // A restarted screen that closes itself at once is never started: don't wait for it.
                if (!activity.isChangingConfigurations) restartingScreen = false
            }
        })
    }

    /**
     * True when [activity] is the Grindr screen called [key]. This runs for every activity, also on
     * Grindr versions with no usable name table, so a missing name means "no" and never throws.
     */
    private fun isActivityNamed(activity: Activity, key: String): Boolean =
        GrindrNames.has(key) && activity.javaClass.name == GrindrNames.name(key)

    private fun setupInstanceManager() {
        if (isInstanceManagerInitialized) {
            Logger.d("InstanceManager already initialized, skipping", LogSource.MODULE)
            return
        }

        instanceManager.hookClassConstructors(
            userAgent,
            userSession,
            deviceInfo,
            grindrLocationProvider
        )

        instanceManager.setCallback(userSession) { uSession ->
            instanceManager.setCallback(userAgent) { uAgent ->
                instanceManager.setCallback(deviceInfo) { dInfo ->
                    if (!::serverLine.isInitialized) {
                        // Built once per process, so a new login doesn't come by here: the line
                        // looks at the login token itself to end a pause after a 401.
                        serverLine = ServerCallLine(ioScope, loginToken = { GrindrSession.loginToken() })
                    }
                    httpClient = Client(Interceptor(uSession, uAgent, dInfo), serverLine)
                    LeftoverResets.finish()
                    if (!GrindrNames.has(K.USERSESSION_USER_SESSION_OWN_PROFILE_ID)) fetchOwnUserId()
                    taskManager.registerTasks()
                }
            }
        }

        isInstanceManagerInitialized = true
    }

    private fun initializeCore() {
        if (isMainInitialized) {
            Logger.d("Core already initialized, skipping", LogSource.MODULE)
            return
        }

        Logger.i("Initializing GrindrPlus core...", LogSource.MODULE)

        resetIfRequested()

        hookManager.init()
        isMainInitialized = true
    }

    /**
     * Carries out "Reset local database on next start", once per wish. The wish is written down
     * before anything is deleted, so neither a crash halfway nor a switch-off that never reached
     * the manager can wipe data again at a later start.
     */
    private fun resetIfRequested() = synchronized(resetLock) {
        // First: once this says live, the switch and its number read below are live too.
        val source = Config.source
        val request = (Config.get("reset_database_request", 0L) as Number).toLong()
        val marker = File(context.filesDir, "grindrplus_reset_done")
        val step = try {
            resetStep(
                source,
                Config.get("reset_database", false) as Boolean,
                request,
                if (marker.exists()) marker.readText() else null
            )
        } catch (e: Exception) {
            Logger.e("Can't tell whether the reset was done before, not resetting: ${e.message}", LogSource.MODULE)
            ResetStep.NOTHING
        }

        when (step) {
            ResetStep.NOTHING -> {}
            ResetStep.ONLY_SWITCH_OFF -> Config.put("reset_database", false)
            ResetStep.RUN -> {
                val noted = try {
                    writeFileAtomically(marker, request.toString(), sync = true)
                    marker.readText() == request.toString()
                } catch (e: Exception) {
                    Logger.e("Can't write down the reset: ${e.message}", LogSource.MODULE)
                    false
                }
                if (noted) {
                    resetLocalData()
                } else {
                    Logger.w("Not resetting: it could happen again at every start", LogSource.MODULE)
                }
            }
        }
    }

    /**
     * "Reset database": clears the mod's database and the files kept beside it. Room refuses to
     * run on the main thread, so the work runs on the IO pool while start-up waits for it. The
     * switch is turned off even when the reset fails, so it can't fail the same way every launch.
     */
    private fun resetLocalData() {
        Logger.i("Resetting database...", LogSource.MODULE)
        try {
            runBlocking(Dispatchers.IO) {
                database.clearAllTables()
                listOf("album_backup", "saved_media").forEach { name ->
                    // The contents, not the folder: hooks already running create it only once.
                    File(context.filesDir, name).walkBottomUp().filter { it.isFile }.forEach { file ->
                        if (!file.delete()) Logger.w("Could not fully delete $name", LogSource.MODULE)
                    }
                }
                val chatPartners = File(context.filesDir, "grindrplus_chat_partners.json")
                if (chatPartners.exists() && !chatPartners.delete()) {
                    Logger.w("Could not delete the block-check list", LogSource.MODULE)
                }
            }
            Logger.i("Database reset done", LogSource.MODULE)
        } catch (t: Throwable) {
            Logger.e("Database reset failed: ${t.message}", LogSource.MODULE)
            Logger.writeRaw(t.stackTraceToString())
        } finally {
            Config.put("reset_database", false)
        }
    }

    fun runOnMainThread(appContext: Context? = null, block: (Context) -> Unit) {
        val useContext = appContext ?: context
        Handler(useContext.mainLooper).post {
            block(useContext)
        }
    }

    fun runOnMainThreadWithCurrentActivity(block: (Activity) -> Unit) {
        runOnMainThread {
            currentActivity?.let { activity ->
                block(activity)
            } ?: Logger.e("Cannot execute action - no active activity", LogSource.MODULE)
        }
    }

    fun executeAsync(block: suspend () -> Unit) {
        ioScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Throwable, not Exception: Xposed reflection failures are Errors.
                Logger.e("Async operation failed: ${t.message}", LogSource.MODULE)
                Logger.writeRaw(t.stackTraceToString())
            }
        }
    }

    fun showToast(duration: Int, message: String, appContext: Context? = null) {
        val useContext = appContext ?: context
        runOnMainThread(useContext) {
            Toast.makeText(useContext, message, duration).show()
        }
    }

    fun loadClass(name: String): Class<*> {
        return classLoader.loadClass(name)
    }

    fun restartGrindr(timeout: Long = 0, toast: String? = null) {
        toast?.let { showToast(Toast.LENGTH_LONG, it) }

        if (timeout > 0) {
            Handler(Looper.getMainLooper()).postDelayed({
                val intent = context.packageManager
                    .getLaunchIntentForPackage(context.packageName)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                context.startActivity(intent)
                android.os.Process.killProcess(android.os.Process.myPid())
            }, timeout)
        } else {
            val intent = context.packageManager
                .getLaunchIntentForPackage(context.packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            context.startActivity(intent)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    /**
     * Finds the name table for the running Grindr version and installs it. No table, or a table
     * missing a core name, marks this version as unsupported (the mod stays off).
     */
    private fun loadNameTable(application: Application, moduleApk: File?) {
        val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val versionCode: Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        runningGrindrVersion = "${pkgInfo.versionName}, $versionCode"

        val table = try {
            NameTableLoader.choose(
                NameTableLoader.baked(application.assets),
                NameTableLoader.builtIn(versionCode, GrindrPlus::class.java.classLoader!!, moduleApk),
                versionCode
            )
        } catch (t: Throwable) {
            Logger.e("Failed to load the name table: ${t.message}", LogSource.MODULE)
            Logger.writeRaw(t.stackTraceToString())
            null
        }

        when {
            table == null -> {
                shouldShowVersionMismatchDialog = true
                Logger.w("No name table for Grindr $runningGrindrVersion", LogSource.MODULE)
            }
            !HookGate.coreReady(table) -> {
                shouldShowVersionMismatchDialog = true
                Logger.w("Name table for Grindr $runningGrindrVersion is missing core names: " +
                        table.missingFor(HookGate.CORE).joinToString(), LogSource.MODULE)
            }
            else -> {
                GrindrNames.install(table)
                Logger.i("Using name table revision ${table.revision} for Grindr $runningGrindrVersion", LogSource.MODULE)
            }
        }

        hasCheckedVersions = true
    }

    private fun showVersionMismatchDialog(activity: Activity) {
        val message = "This Grindr version ($runningGrindrVersion) isn't supported yet, so GrindrPlus is off. " +
                "Install a supported version from the GrindrPlus app."
        try {
            val dialog = android.app.AlertDialog.Builder(activity)
                .setTitle("GrindrPlus is off")
                .setMessage(message)
                .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setCancelable(false)
                .create()
            dialog.show()
            Logger.i("Version not supported dialog shown", LogSource.MODULE)
        } catch (e: Exception) {
            Logger.e("Failed to show version not supported dialog: ${e.message}", LogSource.MODULE)
            showToast(Toast.LENGTH_LONG, message)
        }
    }

    private fun showBridgeConnectionError(activity: Activity? = null) {
        try {
            val targetActivity = activity ?: currentActivity

            val settingsInUse = when (Config.source) {
                SettingsSource.LIVE -> "your settings"
                SettingsSource.SAVED_COPY -> "the last saved copy of your settings"
                SettingsSource.DEFAULTS -> "default settings"
            }

            if (targetActivity != null) {
                val (title, message) = if (managerLink.isRefused) {
                    "GrindrPlus manager refused this app" to
                            ("The GrindrPlus manager doesn't recognise this Grindr, so settings changes, " +
                                    "block alerts and logs can't get through. GrindrPlus is using $settingsInUse for now.\n\n" +
                                    "To fix it, reinstall Grindr from the GrindrPlus manager.")
                } else {
                    "GrindrPlus manager not reachable" to
                            ("GrindrPlus can't reach its manager app yet, so it's using $settingsInUse for now. " +
                                    "It keeps trying in the background.\n\n" +
                                    "If this keeps happening:\n" +
                                    "• Open the GrindrPlus manager app once\n" +
                                    "• Turn off battery optimization for it\n" +
                                    "• Make sure it isn't force stopped")
                }
                val dialog = android.app.AlertDialog.Builder(targetActivity)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setCancelable(false)
                    .create()

                targetActivity.runOnUiThread {
                    dialog.show()
                }

                Logger.i("Bridge connection error dialog shown", LogSource.MODULE)
            } else {
                showToast(Toast.LENGTH_LONG, "GrindrPlus manager not reachable yet - using default settings")
            }
        } catch (e: Exception) {
            Logger.e("Failed to show bridge error dialog: ${e.message}", LogSource.MODULE)
            showToast(Toast.LENGTH_LONG, "GrindrPlus manager not reachable yet - using default settings")
        }
    }

    private fun showAgeVerificationComplianceDialog(activity: Activity) {
        try {
            val dialog = AlertDialog.Builder(activity)
                .setTitle("Age Verification Required")
                .setMessage("You are accessing Grindr from a country where age verification is legally mandated.\n\n" +
                        "LEGAL COMPLIANCE NOTICE:\n" +
                        "GrindrPlus does NOT bypass, disable, or interfere with age verification systems. Any attempt to circumvent age verification requirements may be illegal\n\n" +
                        "MANDATORY REQUIREMENTS:\n" +
                        "1. Complete age verification using the official Grindr application\n" +
                        "2. Comply with all legally required verification processes\n" +
                        "3. Install GrindrPlus only after successful verification through official channels\n\n" +
                        "WARNING:\n" +
                        "The developers of this module are not responsible for any legal consequences resulting from non-compliance with age verification requirements.")
                .setPositiveButton("I Understand") { dialog, _ ->
                    activity.finish()
                    dialog.dismiss()
                    showToast(Toast.LENGTH_LONG,
                        "Please complete age verification in the official Grindr app first, then reinstall GrindrPlus")
                }
                .setNegativeButton("Exit App") { dialog, _ ->
                    dialog.dismiss()
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setCancelable(false)
                .create()

            dialog.show()
            Logger.i("Age verification compliance dialog shown", LogSource.MODULE)

        } catch (e: Exception) {
            Logger.e("Failed to show age verification dialog: ${e.message}", LogSource.MODULE)
            showToast(Toast.LENGTH_LONG,
                "Age verification required. Please use official Grindr app to verify, then reinstall GrindrPlus.")
            activity.finish()
        }
    }

    private fun showMapsApiKeyDialog(context: Context) {
        try {
            AlertDialog.Builder(context)
                .setTitle("Maps API Key Required")
                .setMessage("Maps functionality requires a Google Maps API key for LSPatch users due to signature validation issues.\n\n" +
                        "Quick Setup:\n" +
                        "1. Create a Google Cloud project at console.cloud.google.com\n" +
                        "2. Enable: Maps SDK for Android, Geocoding API, Maps JavaScript API\n" +
                        "3. Create API key with NO restrictions\n" +
                        "4. Add key to GrindrPlus settings\n" +
                        "5. REINSTALL GrindrPlus (restart won't work)\n\n" +
                        "Note: Google may request credit card for free tier.")
                .setPositiveButton("Open Console") { dialog, _ ->
                    dialog.dismiss()
                    try {
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            data = "https://console.cloud.google.com/".toUri()
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }

                        val appContext = context.applicationContext
                        appContext.startActivity(intent)

                    } catch (e: Exception) {
                        showToast(Toast.LENGTH_LONG, "Unable to open browser. Please visit console.cloud.google.com manually")
                    }
                }
                .setNegativeButton("Dismiss") { dialog, _ -> dialog.dismiss() }
                .setIcon(android.R.drawable.ic_dialog_info)
                .setCancelable(true)
                .show()
        } catch (e: Exception) {
            Logger.e("Maps API key dialog error: ${e.message}")
        }
    }

    private fun loadSpline() {
        executeAsync {
            val text = DailyFile(splineDataEndpoint, File(context.filesDir, "spline.json")).get()
                ?: return@executeAsync

            try {
                val jsonArray = JSONArray(text)
                val parsedPoints = mutableListOf<Pair<Long, Int>>()

                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    val time = obj.getLong("time")
                    val id = obj.getInt("id")
                    parsedPoints.add(time to id)
                }

                if (parsedPoints.isNotEmpty()) {
                    spline = PCHIP(parsedPoints)
                    Logger.i("Updated spline with remote data", LogSource.MODULE)
                }
            } catch (e: Exception) {
                Logger.e("Failed to parse remote data: ${e.message}", LogSource.MODULE)
                Logger.writeRaw(e.stackTraceToString())
            }
        }
    }

    /**
     * Fetches the own profile ID, trying again with growing, human-like waits until it gets one.
     * Only one such loop runs; it always uses the newest HTTP client (a new session replaces it).
     */
    private fun fetchOwnUserId() {
        if (!ownIdFetchRunning.compareAndSet(false, true)) return
        executeAsync {
            try {
                var waitMs = OWN_ID_RETRY_START_MS
                while (true) {
                    Logger.d("Fetching own user ID...", LogSource.MODULE)
                    val profileId = try {
                        httpClient.getOwnProfileId()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w("Own user ID fetch failed: ${e.message}", LogSource.MODULE)
                        null
                    }
                    if (!profileId.isNullOrEmpty()) {
                        fetchedProfileId = profileId
                        return@executeAsync
                    }
                    Logger.w("Could not fetch own user ID, trying again in about ${waitMs / 1000} s", LogSource.MODULE)
                    HumanDelay.pause("ownId.retry", waitMs)
                    waitMs = (waitMs * 2).coerceAtMost(OWN_ID_RETRY_MAX_MS)
                }
            } finally {
                ownIdFetchRunning.set(false)
            }
        }
    }

    private fun setupCrashLogging() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                Logger.e("Uncaught exception in thread: ${thread.name}", LogSource.MODULE)
                Logger.e("Exception: ${throwable.javaClass.simpleName}: ${throwable.message}", LogSource.MODULE)
                Logger.writeRaw("Thread: ${thread.name} (id=${thread.id})")
                Logger.writeRaw("Exception: ${throwable.javaClass.name}")
                Logger.writeRaw("Message: ${throwable.message}")
                Logger.writeRaw("Stack trace:")
                Logger.writeRaw(throwable.stackTraceToString())

                throwable.cause?.let { cause ->
                    Logger.writeRaw("Caused by: ${cause.javaClass.name}: ${cause.message}")
                    Logger.writeRaw(cause.stackTraceToString())
                }

                // The process is about to die: push the queued lines out now. Aside and with a limit,
                // so a manager that hangs can't keep Grindr from closing.
                if (::managerLink.isInitialized) {
                    Thread({
                        try {
                            managerLink.flushNow()
                        } catch (_: Throwable) {
                            // Must not count as another crash.
                        }
                    }, "GrindrPlus-CrashFlush").apply {
                        isDaemon = true
                        start()
                        join(CRASH_FLUSH_MS)
                    }
                }
            } catch (e: Throwable) {
                Timber.tag("GrindrPlus").e("Failed to log crash: ${e.message}")
                Timber.tag("GrindrPlus").e("Original crash: ${throwable.message}")
            } finally {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }
}