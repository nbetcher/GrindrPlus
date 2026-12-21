package com.grindrplus.hooks

import android.app.Activity
import android.app.Application
import android.app.Application.ActivityLifecycleCallbacks
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookAdapter
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.callMethod

class WebSocketAlive : Hook(
    "Keep Alive WebSocket",
    "Keep the connection alive for a while after Grindr loses focus so messages still arrive. Uses more battery.",
    defaultOn = false,
) {
    companion object {
        const val KEEP_ALIVE_MINUTES_KEY = "websocket_keep_alive_minutes"
        const val DEFAULT_KEEP_ALIVE_MINUTES = 30
        const val MAX_KEEP_ALIVE_MINUTES = 1440 // 24h: keeps the hold battery-bounded
        const val KEEP_ALIVE_MAX_FRACTION = 0.10
        const val KEEP_ALIVE_PLACE = "webSocket.keepAlive"
    }

    // Names are read when used: the name table may not be installed when the hook is created.
    private val safeDkLifecycleManager get() = GrindrNames.name(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER)
    private val webSocketClientImpl get() = GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL)
    private val webSocketFactory get() = GrindrNames.name(K.NETWORK_WEB_SOCKET_FACTORY)

    private val window = KeepAliveWindow()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var client: Any? = null
    @Volatile
    private var expiryRunnable: Runnable? = null
    private var startedActivities = 0
    private var lifecycleCallbacks: ActivityLifecycleCallbacks? = null

    private fun now() = SystemClock.elapsedRealtime()

    /** Interventions run only while the keep-alive window is open (and the hook is on). */
    private fun active(): Boolean = isHookEnabled() && window.isOpen(now())

    override fun init() {
        registerForegroundTracking()
        hookSafeDkBackgroundDetection()
        hookWebSocketLifecycle()
        hookWebSocketFactory()
    }

    override fun cleanup() {
        cancelExpiry()
        window.close()
        val app = GrindrPlus.context.applicationContext as? Application
        lifecycleCallbacks?.let { app?.unregisterActivityLifecycleCallbacks(it) }
        lifecycleCallbacks = null
    }

    // --- Keep-alive window --------------------------------------------------

    /** Count started activities so we know when the app is genuinely backgrounded. */
    private fun registerForegroundTracking() {
        val app = GrindrPlus.context.applicationContext as? Application ?: run {
            loge("Keep alive: no Application context, cannot track foreground")
            return
        }
        val callbacks = object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (startedActivities == 0) onForeground()
                startedActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) onBackground()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        }
        lifecycleCallbacks = callbacks
        app.registerActivityLifecycleCallbacks(callbacks)
    }

    private fun onBackground() {
        if (!isHookEnabled()) return
        val minutes = (Config.get(KEEP_ALIVE_MINUTES_KEY, DEFAULT_KEEP_ALIVE_MINUTES) as Number)
            .toInt().coerceIn(1, MAX_KEEP_ALIVE_MINUTES)
        // Jittered within ±10% of the chosen minutes, off the hidden install seed, fresh each time.
        val durationMs = HumanDelay.jitterWithin(KEEP_ALIVE_PLACE, minutes * 60_000L, KEEP_ALIVE_MAX_FRACTION)
        window.openFor(now(), durationMs)
        scheduleExpiry(durationMs)
        logd("Keep alive: window opened (~$minutes min, jittered)")
    }

    private fun onForeground() {
        window.close()
        cancelExpiry()
    }

    private fun scheduleExpiry(durationMs: Long) {
        cancelExpiry()
        val r = Runnable { expire() }
        expiryRunnable = r
        mainHandler.postDelayed(r, durationMs)
    }

    private fun cancelExpiry() {
        expiryRunnable?.let { mainHandler.removeCallbacks(it) }
        expiryRunnable = null
    }

    /** Deadline reached while still backgrounded: release the window and let Grindr drop the socket. */
    private fun expire() {
        expiryRunnable = null
        // Defensive: only act while genuinely backgrounded (foreground return cancels this anyway).
        if (startedActivities > 0) return
        window.close()
        val c = client ?: return
        if (!GrindrNames.has(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_DISCONNECT)) return
        try {
            // The window is now closed, so our own disconnect block no longer swallows this. This is
            // Grindr's own disconnect path, not a forced socket kill.
            callMethod(c, GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_DISCONNECT))
            logd("Keep alive: window expired, asked Grindr to disconnect")
        } catch (t: Throwable) {
            loge("Keep alive: disconnect at expiry failed: ${t.message}")
        }
    }

    // --- SafeDK background spoofing (only while the window is open) ----------

    private fun hookSafeDkBackgroundDetection() {
        if (!GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER)) {
            logi("Skipping SafeDK background spoofing: not in this Grindr version")
            return
        }
        try {
            findClass(safeDkLifecycleManager).hook("isInBackground", HookStage.BEFORE) { param ->
                if (active()) {
                    logd("Spoofing SafeDK background detection")
                    param.setResult(false)
                }
            }

            if (GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND) &&
                GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND_IS_BACKGROUND)) {
                findClass(safeDkLifecycleManager).hook(GrindrNames.name(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND), HookStage.BEFORE) { param ->
                    if (!active()) return@hook
                    if (param.args().isNotEmpty()) {
                        val isBackground = param.arg<Boolean>(GrindrNames.arg(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND_IS_BACKGROUND))
                        if (isBackground) {
                            logd("Preventing SafeDK from setting background state")
                            param.setResult(null)
                        }
                    } else {
                        logd("SafeDK method 'a' called with no parameters")
                        param.setResult(null)
                    }
                }
            } else {
                logi("Skipping SafeDK setBackground: not in this Grindr version")
            }

            if (GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_IDENTIFY_BACKGROUND)) {
                findClass(safeDkLifecycleManager).hook(GrindrNames.name(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_IDENTIFY_BACKGROUND), HookStage.BEFORE) { param ->
                    if (active()) {
                        logd("Preventing SafeDK background identification")
                        param.setResult(null)
                    }
                }
            } else {
                logi("Skipping SafeDK identifyBackground: not in this Grindr version")
            }

            if (!GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_IS_BACKGROUND_FLAG)) {
                logi("SafeDK background flag not in this Grindr version: it will not be reset when an activity stops")
            }
            findClass(safeDkLifecycleManager).hook("onActivityStopped", HookStage.BEFORE) { param ->
                if (!active()) return@hook
                logd("Intercepting SafeDK onActivityStopped")
                if (param.args().isNotEmpty()) {
                    handleActivityStopped(param as HookAdapter<Any>)
                }
                param.setResult(null)
            }
        } catch (e: Exception) {
            loge("Failed to hook SafeDK background detection: $e")
        }
    }

    // --- WebSocket lifecycle (disconnect block + reconnect, window-gated) ---

    private fun hookWebSocketLifecycle() {
        try {
            findClass(webSocketClientImpl).hook(GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_DISCONNECT), HookStage.BEFORE) { param ->
                client = param.thisObject()
                if (active() && isBackgroundTriggeredDisconnect()) {
                    logd("Preventing background-triggered WebSocket disconnect")
                    param.setResult(null)
                }
            }

            findClass(webSocketClientImpl).hook(GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CLOSE), HookStage.BEFORE) { param ->
                client = param.thisObject()
                val code = param.arg<Int>(GrindrNames.arg(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CLOSE_CODE))
                val reason = param.arg<String>(GrindrNames.arg(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CLOSE_REASON))

                if (active() && isBackgroundRelatedDisconnect(code, reason)) {
                    logd("Blocking background-related WebSocket disconnect: $reason")
                    param.setResult(null)
                }
            }

            // Capture the live client as soon as a socket opens, so we can ask it to disconnect at expiry.
            findClass(webSocketClientImpl).hook("onOpen", HookStage.AFTER) { param ->
                client = param.thisObject()
            }

            findClass(webSocketClientImpl).hook("onClosed", HookStage.AFTER) { param ->
                client = param.thisObject()
                val code = param.arg<Int>(1)
                val reason = param.arg<String>(2)

                if (active() && shouldAutoReconnect(code, reason)) {
                    logd("Scheduling WebSocket auto-reconnect")
                    scheduleReconnection(param.thisObject(), 2000)
                }
            }

            findClass(webSocketClientImpl).hook("onFailure", HookStage.AFTER) { param ->
                client = param.thisObject()
                val throwable = param.arg<Throwable>(1)
                val message = throwable.message?.lowercase() ?: ""

                if (active() && isNetworkRelatedFailure(message)) {
                    logd("Scheduling WebSocket auto-reconnect after network failure")
                    scheduleReconnection(param.thisObject(), 5000)
                }
            }

            logi("Successfully hooked WebSocket lifecycle methods")

        } catch (e: Exception) {
            loge("Failed to hook WebSocket lifecycle: $e")
        }
    }

    private fun hookWebSocketFactory() {
        try {
            findClass(webSocketFactory).hook(GrindrNames.name(K.NETWORK_WEB_SOCKET_FACTORY_CREATE), HookStage.AFTER) { param ->
                val webSocketUrl = param.arg<String>(GrindrNames.arg(K.NETWORK_WEB_SOCKET_FACTORY_CREATE_URL))
                logd("WebSocket connection created to: $webSocketUrl")
            }
        } catch (e: Exception) {
            loge("Failed to hook WebSocket factory: $e")
        }
    }

    private fun handleActivityStopped(param: HookAdapter<Any>) {
        // Logged once at start-up when the flag name is missing.
        if (!GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_IS_BACKGROUND_FLAG)) return
        try {
            val thisObject = param.thisObject()

            val isBackgroundBefore = callMethod(thisObject, "isInBackground") as Boolean

            val backgroundField = thisObject.javaClass.getDeclaredField(GrindrNames.name(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_IS_BACKGROUND_FLAG))
            backgroundField.isAccessible = true
            val isBackgroundAfter = backgroundField.getBoolean(thisObject)

            if (!isBackgroundBefore && isBackgroundAfter) {
                logd("Reverting background state change from SafeDK")
                backgroundField.setBoolean(thisObject, false)
            }

        } catch (e: Exception) {
            loge("Error in SafeDK onActivityStopped hook: $e")
        }
    }

    private fun isBackgroundTriggeredDisconnect(): Boolean {
        val stackTrace = Thread.currentThread().stackTrace
        return stackTrace.any {
            it.methodName.contains("background", ignoreCase = true) ||
                    it.methodName.contains("pause", ignoreCase = true) ||
                    it.className.contains("lifecycle", ignoreCase = true) ||
                    it.className.contains("safedk", ignoreCase = true)
        }
    }

    private fun isBackgroundRelatedDisconnect(code: Int, reason: String): Boolean {
        return reason.contains("background", ignoreCase = true) ||
                reason.contains("inactive", ignoreCase = true) ||
                reason.contains("idle", ignoreCase = true) ||
                code == 1001
    }

    private fun shouldAutoReconnect(code: Int, reason: String): Boolean {
        return code == 1001 ||
                reason.contains("background", ignoreCase = true) ||
                reason.contains("inactive", ignoreCase = true)
    }

    private fun isNetworkRelatedFailure(message: String): Boolean {
        return message.contains("network") ||
                message.contains("timeout") ||
                message.contains("connection reset") ||
                message.contains("socket closed")
    }

    private fun scheduleReconnection(webSocketClient: Any, delayMs: Long) {
        if (!GrindrNames.has(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_AUTH_TOKEN)) {
            logd("Cannot reconnect WebSocket - socket address field not in this Grindr version")
            return
        }
        mainHandler.postDelayed({
            // Only reconnect if the keep-alive window is still open.
            if (!active()) return@postDelayed
            try {
                val urlField = webSocketClient.javaClass.getDeclaredField(GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_AUTH_TOKEN))
                urlField.isAccessible = true
                val authToken = urlField.get(webSocketClient) as? String

                if (authToken != null) {
                    callMethod(webSocketClient, GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CONNECT), authToken)
                    logi("WebSocket reconnection initiated")
                } else {
                    logd("Cannot reconnect WebSocket - no auth token found")
                }
            } catch (e: Exception) {
                loge("Failed to auto-reconnect WebSocket: $e")
            }
        }, delayMs)
    }
}
