package com.grindrplus.core.http

import com.grindrplus.core.Logger
import com.grindrplus.core.LogSource
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.Config
import com.grindrplus.hooks.EnableUnlimited
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.TimeZone
import okhttp3.Request.Builder
import java.net.SocketTimeoutException

class Interceptor(
    private val userSession: Any,
    private val userAgent: Any,
    private val deviceInfo: Any
) : Interceptor {

    private fun modifyRequest(originalRequest: Request): Request {
        // search for 'getJwt().length() > 0 &&' in userSession
        val isLoggedIn = invokeMethodSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_IS_LOGGED_IN)) as? Boolean ?: false

        val builder: Builder = originalRequest.newBuilder()

        if (isLoggedIn) {
            val authTokenFlow = authTokenFlow()
            val authToken = if (authTokenFlow != null) {
                invokeMethodSafe(authTokenFlow, "getValue") as? String ?: ""
            } else {
                ""
            }

            val roles = rolesString()

            if (authToken.isNotEmpty()) {
                builder.header("Authorization", "Grindr3 $authToken")
                builder.header("L-Grindr-Roles", roles)
            } else {
                Logger.w("Auth token is empty, skipping auth headers", LogSource.HTTP)
            }

            builder.header("L-Time-Zone", TimeZone.getDefault().id)

            // search for 'public final kotlin.Lazy' in deviceInfo
            val deviceInfoLazy = getFieldSafe(deviceInfo, GrindrNames.name(K.DEVICE_DEVICE_INFO_DEVICE_INFO_LAZY)) as? Any
            val lDeviceInfo = if (deviceInfoLazy != null) {
                invokeMethodSafe(deviceInfoLazy, "getValue") as? String ?: ""
            } else {
                ""
            }

            if (lDeviceInfo.isNotEmpty()) {
                builder.header("L-Device-Info", lDeviceInfo)
            }
        } else {
            builder.header("L-Time-Zone", "Unknown")
        }

        // search for 'getValue().getNameTitleCase()' in userAgent
        val userAgentString = invokeMethodSafe(userAgent, GrindrNames.name(K.HTTP_USER_AGENT_USER_AGENT_STRING)) as? String ?: "Grindr"

        builder.header("Accept", "application/json; charset=UTF-8")
        builder.header("User-Agent", userAgentString)
        builder.header("L-Locale", "en_US")
        builder.header("Accept-language", "en-US")

        return builder.build()
    }

    /**
     * The login-token flow: through its getter on older Grindr, straight from the field where newer
     * Grindr removed the getter. On 26.0.1 the getter key is resolved, so this calls it exactly as before.
     */
    private fun authTokenFlow(): Any? = when {
        GrindrNames.has(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW) ->
            invokeMethodSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW))
        GrindrNames.has(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW_FIELD) ->
            getFieldSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW_FIELD))
        else -> null
    }

    /**
     * The roles text, the same way: getter first, then the field where the getter is gone. On 26.0.1 the
     * Enable-unlimited hook on the getter already makes this return the empty list, so 26.0.1 is unchanged.
     * Where the getter is gone (26.28.0) and Enable unlimited is on, the field holds the faked roles, so this
     * sends the empty list instead (the same thing the 26.0.1 getter hook gives). "On" is the feature's own
     * setting (Config.isHookEnabled, the same check HookManager uses), so turning it off takes effect here at once.
     */
    private fun rolesString(): String = when {
        GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_STRING) ->
            invokeMethodSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_STRING))
        Config.isHookEnabled(EnableUnlimited.NAME) -> "[]"
        GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_STRING_FIELD) ->
            getFieldSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_STRING_FIELD))
        else -> null
    } as? String ?: ""

    private fun invokeMethodSafe(obj: Any?, methodName: String): Any? {
        return try {
            if (obj == null) {
                Logger.w("Object is null when trying to invoke method: $methodName", LogSource.HTTP)
                return null
            }

            val method = obj::class.java.getMethod(methodName)
            val result = method.invoke(obj)
            result
        } catch (e: NoSuchMethodException) {
            Logger.e("Method not found: $methodName on ${obj?.javaClass?.simpleName}", LogSource.HTTP)
            null
        } catch (e: Exception) {
            Logger.e("Failed to invoke method $methodName: ${e.message}", LogSource.HTTP)
            Logger.writeRaw(e.stackTraceToString())
            null
        }
    }

    private fun getFieldSafe(obj: Any?, fieldName: String): Any? {
        return try {
            if (obj == null) {
                Logger.w("Object is null when trying to get field: $fieldName", LogSource.HTTP)
                return null
            }

            val field = obj::class.java.getDeclaredField(fieldName)
            field.isAccessible = true
            val value = field.get(obj)
            value
        } catch (e: NoSuchFieldException) {
            Logger.e("Field not found: $fieldName on ${obj?.javaClass?.simpleName}", LogSource.HTTP)
            null
        } catch (e: Exception) {
            Logger.e("Failed to get field $fieldName: ${e.message}", LogSource.HTTP)
            Logger.writeRaw(e.stackTraceToString())
            null
        }
    }

    /**
     * Adds Grindr's headers and sends the request. Network errors are NOT turned into made-up
     * HTTP answers: they leave as [IOException], so the caller (and the server line) sees a
     * failed call rather than a fake 503 that would trigger a back-off.
     */
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()

        val modifiedRequest = try {
            modifyRequest(request)
        } catch (t: Throwable) {
            Logger.e("Failed to prepare request: ${t.message}", LogSource.HTTP)
            throw IOException("Failed to prepare request to ${request.url.encodedPath}", t)
        }

        Logger.d("Intercepting request to: ${request.url}", LogSource.HTTP)
        return try {
            chain.proceed(modifiedRequest)
        } catch (e: IOException) {
            val kind = if (e is SocketTimeoutException) "Request timeout" else "Network error"
            Logger.w("$kind: ${e.message}", LogSource.HTTP)
            throw e
        }
    }
}