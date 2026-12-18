package com.grindrplus.hooks

import android.app.Activity
import android.os.Handler
import android.os.Looper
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
    "Prevents WebSocket disconnections when app goes to background. Causes battery drain, use with caution."
) {
    // Names are read when used: the name table may not be installed when the hook is created.
    private val safeDkLifecycleManager get() = GrindrNames.name(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER)
    private val webSocketClientImpl get() = GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL)
    private val webSocketFactory get() = GrindrNames.name(K.NETWORK_WEB_SOCKET_FACTORY)

    override fun init() {
        hookSafeDkBackgroundDetection()
        hookWebSocketLifecycle()
        hookWebSocketFactory()
    }

    private fun hookSafeDkBackgroundDetection() {
        if (!GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER)) {
            logi("Skipping SafeDK background spoofing: not in this Grindr version")
            return
        }
        try {
            findClass(safeDkLifecycleManager).hook("isInBackground", HookStage.BEFORE) { param ->
                logd("Spoofing SafeDK background detection")
                param.setResult(false)
            }

            if (GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND) &&
                GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND_IS_BACKGROUND)) {
                findClass(safeDkLifecycleManager).hook(GrindrNames.name(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_SET_BACKGROUND), HookStage.BEFORE) { param ->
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
                    logd("Preventing SafeDK background identification")
                    param.setResult(null)
                }
            } else {
                logi("Skipping SafeDK identifyBackground: not in this Grindr version")
            }

            if (!GrindrNames.has(K.THIRD_PARTY_SAFE_DK_LIFECYCLE_MANAGER_IS_BACKGROUND_FLAG)) {
                logi("SafeDK background flag not in this Grindr version: it will not be reset when an activity stops")
            }
            findClass(safeDkLifecycleManager).hook("onActivityStopped", HookStage.BEFORE) { param ->
                logd("Intercepting SafeDK onActivityStopped")
                if (param.args().isNotEmpty()) {
                    handleActivityStopped(param as HookAdapter<Any>)
                }
                param.setResult(null)
            }

            if (GrindrNames.has(K.THIRD_PARTY_SAFE_DK_BACKGROUND_LISTENER_ON_FOREGROUND)) {
                findClass(safeDkLifecycleManager).hook("registerBackgroundForegroundListener", HookStage.AFTER) { param ->
                    if (param.args().isNotEmpty()) {
                        val listener = param.arg<Any>(0)
                        try {
                            callMethod(listener, GrindrNames.name(K.THIRD_PARTY_SAFE_DK_BACKGROUND_LISTENER_ON_FOREGROUND))
                        } catch (e: Exception) {
                            // that's fine, we just want to ensure the listener is registered
                        }
                    }
                }
            } else {
                logi("Skipping SafeDK listener onForeground: not in this Grindr version")
            }
        } catch (e: Exception) {
            loge("Failed to hook SafeDK background detection: $e")
        }
    }

    private fun hookWebSocketLifecycle() {
        try {
            findClass(webSocketClientImpl).hook(GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_DISCONNECT), HookStage.BEFORE) { param ->
                if (isBackgroundTriggeredDisconnect()) {
                    logd("Preventing background-triggered WebSocket disconnect")
                    param.setResult(null)
                }
            }

            findClass(webSocketClientImpl).hook(GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CLOSE), HookStage.BEFORE) { param ->
                val code = param.arg<Int>(GrindrNames.arg(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CLOSE_CODE))
                val reason = param.arg<String>(GrindrNames.arg(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_CLOSE_REASON))

                if (isBackgroundRelatedDisconnect(code, reason)) {
                    logd("Blocking background-related WebSocket disconnect: $reason")
                    param.setResult(null)
                }
            }

            findClass(webSocketClientImpl).hook("onClosed", HookStage.AFTER) { param ->
                val code = param.arg<Int>(1)
                val reason = param.arg<String>(2)

                if (shouldAutoReconnect(code, reason)) {
                    logd("Scheduling WebSocket auto-reconnect")
                    scheduleReconnection(param.thisObject(), 2000)
                }
            }

            findClass(webSocketClientImpl).hook("onFailure", HookStage.AFTER) { param ->
                val throwable = param.arg<Throwable>(1)
                val message = throwable.message?.lowercase() ?: ""

                if (isNetworkRelatedFailure(message)) {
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
            val activity = param.arg<Activity>(0)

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
        Handler(Looper.getMainLooper()).postDelayed({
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