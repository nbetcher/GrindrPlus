package com.grindrplus.core.http

import com.grindrplus.core.Logger
import com.grindrplus.core.LogSource
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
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
            // search for a one line method that returns a StateFlow<String> in userSession
            val authTokenFlow = invokeMethodSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW))
            val authToken = if (authTokenFlow != null) {
                invokeMethodSafe(authTokenFlow, "getValue") as? String ?: ""
            } else {
                ""
            }

            // search for path_segment_encode_set_uri in userSession
            val roles = invokeMethodSafe(userSession, GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_STRING)) as? String ?: ""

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