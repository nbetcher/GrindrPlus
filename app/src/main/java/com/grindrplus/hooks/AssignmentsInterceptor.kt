package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.FeatureDefinitions
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.manager.settings.FeatureState
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.hooks.grid.GridAddress
import com.grindrplus.hooks.okhttp.ChainHook
import com.grindrplus.hooks.okhttp.DumpText
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.callMethod
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

class AssignmentsInterceptor : Hook(
    "Assignments interceptor",
    "Spoof server feature flag assignments"
) {
    private val webSocketClientImpl get() = GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL)

    @Volatile
    private var appSettledMarked = false

    /**
     * Every Grindr okhttp name this interceptor drives by reflection. On 26.0.1 they all resolve to the
     * okhttp3 names, so the interceptor runs exactly as before. On a Grindr version where okhttp was rebuilt
     * and these are gone (26.28.0: the request/response accessor methods became fields and the builder lost
     * them), one or more stay unresolved, so the interceptor stays off — the safe outcome, not a failure.
     */
    private val requiredOkhttpKeys = listOf(
        K.LIB_OKHTTP_CLIENT_BUILDER,
        K.LIB_OKHTTP_INTERCEPTOR,
        K.LIB_OKHTTP_CLIENT_BUILDER_ADD_INTERCEPTOR,
        K.LIB_OKHTTP_CLIENT_BUILDER_INTERCEPTORS,
        K.LIB_OKHTTP_CHAIN_REQUEST,
        K.LIB_OKHTTP_CHAIN_PROCEED,
        K.LIB_OKHTTP_REQUEST_URL,
        K.LIB_OKHTTP_HTTP_URL_ENCODED_PATH,
        K.LIB_OKHTTP_HTTP_URL_HOST,
        K.LIB_OKHTTP_RESPONSE_CODE,
        K.LIB_OKHTTP_RESPONSE_BODY_METHOD,
        K.LIB_OKHTTP_RESPONSE_NEW_BUILDER,
        K.LIB_OKHTTP_MEDIA_TYPE,
        K.LIB_OKHTTP_MEDIA_TYPE_COMPANION,
        K.LIB_OKHTTP_MEDIA_TYPE_COMPANION_GET,
        K.LIB_OKHTTP_RESPONSE_BODY,
    )

    private fun okhttpReady(): Boolean = requiredOkhttpKeys.all { GrindrNames.has(it) }

    override fun init() {
        if (okhttpReady()) {
            injectHttpInterceptor()
        } else if (GrindrNames.has(K.LIB_OKHTTP_REAL_CALL) && GrindrNames.has(K.LIB_OKHTTP_REAL_CALL_RUN_CHAIN) &&
            GrindrNames.has(K.LIB_OKHTTP_RESPONSE) && GrindrNames.has(K.LIB_OKHTTP_RESPONSE_BODY)
        ) {
            // Newer Grindr (26.28.0): okhttp's interceptor names are gone, so hook its call step instead.
            ChainHook.install(
                GrindrPlus.classLoader,
                ChainHook.Tools(
                    noteGrindrAnswer = ::noteGrindrAnswer,
                    markAppSettledOnce = ::markAppSettledOnce,
                    rewriteCascade = ::rewriteCascade,
                    modifyAssignments = ::modifyAssignments,
                    isDumpMode = ::isDumpMode,
                    assignmentPaths = assignmentPaths,
                    dumpPaths = dumpPaths,
                    dumpKeywords = dumpKeywords,
                ),
            )
        } else {
            logi("Assignments interceptor is off: this Grindr version's network library names weren't found")
        }
        if (GrindrNames.has(K.NETWORK_WEB_SOCKET_CLIENT_IMPL)) {
            hookWebSocket403()
        }
    }

    /**
     * The handler behind our interceptor proxy. A named class so a Builder that already
     * carries our proxy (`client.newBuilder()` copies the interceptors) can be recognised.
     */
    private inner class ProxyHandler : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<out Any?>?): Any? =
            when (method.name) {
                "intercept" -> {
                    val chain = args?.singleOrNull()
                        ?: throw IOException("GrindrPlus interceptor called without a chain")
                    interceptResponse(chain)
                }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "GrindrPlusAssignmentsInterceptor"
                else -> null
            }
    }

    private fun isOurProxy(interceptor: Any?): Boolean =
        interceptor != null &&
            Proxy.isProxyClass(interceptor.javaClass) &&
            Proxy.getInvocationHandler(interceptor) is ProxyHandler

    private fun injectHttpInterceptor() {
        findClass(GrindrNames.name(K.LIB_OKHTTP_CLIENT_BUILDER))
            .hookConstructor(HookStage.AFTER) { param ->
                try {
                    val builder = param.thisObject()
                    @Suppress("UNCHECKED_CAST")
                    val existing = try {
                        callMethod(builder, GrindrNames.name(K.LIB_OKHTTP_CLIENT_BUILDER_INTERCEPTORS)) as? MutableList<Any?>
                    } catch (t: Throwable) {
                        null
                    }
                    val ours = existing?.filter { isOurProxy(it) }.orEmpty()
                    if (ours.isNotEmpty()) {
                        // `Builder(client)` first runs `Builder()` (which our hook already gave a
                        // proxy) and then copies the client's interceptors, ours included: keep one.
                        if (ours.size > 1) {
                            val keep = ours.first()
                            try {
                                existing?.removeAll { isOurProxy(it) && it !== keep }
                            } catch (t: Throwable) {
                                loge("Couldn't remove a duplicate interceptor: ${t.message}")
                            }
                        }
                        return@hookConstructor
                    }

                    val classLoader = builder.javaClass.classLoader!!
                    val interceptorClass = classLoader.loadClass(GrindrNames.name(K.LIB_OKHTTP_INTERCEPTOR))
                    val proxy = Proxy.newProxyInstance(
                        classLoader,
                        arrayOf(interceptorClass),
                        ProxyHandler()
                    )

                    callMethod(builder, GrindrNames.name(K.LIB_OKHTTP_CLIENT_BUILDER_ADD_INTERCEPTOR), proxy)
                    logd("Injected assignments response interceptor via Proxy")
                } catch (t: Throwable) {
                    loge("Failed to inject assignments interceptor: ${t.message}")
                    Logger.writeRaw(t.stackTraceToString())
                }
            }
    }


    private fun hookWebSocket403() {
        findClass(webSocketClientImpl)
            .hook("onFailure", HookStage.BEFORE) { param ->
                try {
                    val response = param.args().getOrNull(2) ?: return@hook
                    val code = callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_CODE)) as? Int ?: return@hook

                    if (code == 403) {
                        logd("WebSocket got 403, leaving reconnect timing to Grindr")
                    }
                } catch (e: Exception) {
                    loge("Error in WebSocket 403 handler: ${e.message}")
                }
            }
    }

    /**
     * Grindr's first grid load ends the server line's startup hold. The line may not exist yet
     * (it is created once the user session is up), so only count it once the line got the signal.
     */
    private fun markAppSettledOnce() {
        if (appSettledMarked) return
        if (!GrindrPlus.isServerLineReady) return
        appSettledMarked = true
        GrindrPlus.serverLine.markAppSettled()
        logd("First cascade response seen, server line released")
    }

    private val assignmentPaths = setOf("/v3/assignment", "/public/v1/public-features")

    private val dumpPaths = assignmentPaths + setOf(
        "/v3/me", "/v1/me", "/v4/me",
        "/v3/bootstrap",
    )

    private val dumpKeywords = listOf("feature", "subscription", "entitlement", "upsell")

    private val cascadeUpsellTypes = setOf(
        "xtra_mpu_v1", "unlimited_mpu_v1", "boost_upsell_v1",
        "favs_xtra_upsell_v1", "favs_unlimited_upsell_v1"
    )

    private fun isDumpMode(): Boolean =
        Config.get("dump_raw_assignments", false) as Boolean

    /** Strips the reflection wrappers (`callMethod` wraps the target's exception in an `Error`). */
    private fun unwrap(t: Throwable): Throwable {
        var current = t
        while (true) {
            val cause = when (current) {
                is XposedHelpers.InvocationTargetError -> current.cause
                is InvocationTargetException -> current.targetException
                else -> null
            } ?: return current
            if (cause === current) return current
            current = cause
        }
    }

    /**
     * Grindr's own call to its server was accepted, so its login is good again: end a 401
     * pause of the mod's server line early.
     */
    private fun noteGrindrAnswer(host: String?, code: Int) {
        if (code !in 200..299) return
        if (host == null || !(host == "grindr.mobi" || host.endsWith(".grindr.mobi"))) return
        if (!GrindrPlus.isServerLineReady) return
        val line = GrindrPlus.serverLine
        if (line.isPausedForAuth) {
            line.resume()
            logi("Grindr's own call succeeded: mod server calls resumed")
        }
    }

    /**
     * Runs inside Grindr's OkHttp chain. Nothing may escape from here except an [IOException]
     * (which OkHttp treats as a normal network failure): any other Throwable crashes Grindr's
     * network thread.
     */
    private fun interceptResponse(chainObj: Any): Any {
        val request: Any = try {
            callMethod(chainObj, GrindrNames.name(K.LIB_OKHTTP_CHAIN_REQUEST))
                ?: throw IOException("No request in chain")
        } catch (t: Throwable) {
            // Pass the real failure on, exactly as if we weren't in the chain.
            throw unwrap(t)
        }

        // "Sort grid by distance" (where Grindr's grid model drops the distance, 26.0.1) answers grid requests
        // here: it may read pages ahead down this chain, and answers a page read ahead without a request.
        gridAnswer(chainObj, request)?.let { return it }

        val response: Any = proceed(chainObj, request)
        return handleResponse(request, response)
    }

    /** Sends [request] on down the chain; failures are passed on exactly as if we weren't in the chain. */
    private fun proceed(chainObj: Any, request: Any): Any = try {
        callMethod(chainObj, GrindrNames.name(K.LIB_OKHTTP_CHAIN_PROCEED), request)
            ?: throw IOException("No response from chain")
    } catch (t: Throwable) {
        throw unwrap(t)
    }

    /**
     * The answer for a grid request when "Sort grid by distance" handles it, else null (then nothing was sent).
     * The mod's own background reads are left alone here (known by object identity): they go on as usual.
     */
    private fun gridAnswer(chainObj: Any, request: Any): Any? {
        if (DistanceSortedGrid.isReadAhead(request)) return null
        if (!DistanceSortedGrid.handlesTextGrid) return null
        val (path, address) = try {
            val url = callMethod(request, GrindrNames.name(K.LIB_OKHTTP_REQUEST_URL)) ?: return null
            val path = callMethod(url, GrindrNames.name(K.LIB_OKHTTP_HTTP_URL_ENCODED_PATH)) as? String ?: return null
            // Only grid requests go on (nothing else pays for the grid's extra reflection).
            if (!GridAddress.isGridPath(path)) return null
            path to url.toString()
        } catch (t: Throwable) {
            return null
        }
        return try {
            sendGrid(chainObj, request, path, address)
        } catch (t: Throwable) {
            // Only an IOException may leave Grindr's network chain (OkHttp treats it as a network failure).
            val cause = unwrap(t)
            throw cause as? IOException ?: IOException("GrindrPlus failed to answer the grid request for $path", cause)
        }
    }

    private fun sendGrid(chainObj: Any, request: Any, path: String, address: String): Any? {
        val grindrCall = gridCall(chainObj)
        return DistanceSortedGrid.interceptGridText(
            path,
            address,
            sendOwn = {
                val response = proceed(chainObj, request)
                val code = try {
                    callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_CODE)) as? Int
                } catch (t: Throwable) {
                    null
                }
                if (code != null) {
                    val host = try {
                        callMethod(callMethod(request, GrindrNames.name(K.LIB_OKHTTP_REQUEST_URL)), GrindrNames.name(K.LIB_OKHTTP_HTTP_URL_HOST)) as? String
                    } catch (t: Throwable) {
                        null
                    }
                    noteGrindrAnswer(host, code)
                }
                markAppSettledOnce()
                val answer = readGridAnswer(response, path)
                if (answer == null) {
                    DistanceSortedGrid.OwnText.Other(response)
                } else {
                    DistanceSortedGrid.OwnText.Page(answer)
                }
            },
            readPage = gridClient(grindrCall, request)?.let { client ->
                { pageAddress: String -> readAhead(client, request, pageAddress, path) }
            },
            grindrCancelled = { gridCallCancelled(grindrCall) },
        )
    }

    /** Grindr's call this grid request belongs to, or null when this version's names don't allow it. Never throws. */
    private fun gridCall(chainObj: Any): Any? = try {
        if (GrindrNames.has(K.LIB_OKHTTP_CHAIN_CALL)) callMethod(chainObj, GrindrNames.name(K.LIB_OKHTTP_CHAIN_CALL)) else null
    } catch (t: Throwable) {
        null
    }

    /** True once Grindr stopped [call] (false when that can't be told). Never throws. */
    private fun gridCallCancelled(call: Any?): Boolean = try {
        call != null && GrindrNames.has(K.LIB_OKHTTP_CALL_IS_CANCELED) &&
            callMethod(call, GrindrNames.name(K.LIB_OKHTTP_CALL_IS_CANCELED)) == true
    } catch (t: Throwable) {
        false
    }

    /**
     * The OkHttp client that sends Grindr's [call]: the call's one field of the client type (found by its type, not
     * its name). Null when it can't be found or this version's names don't allow background reads. Never throws.
     */
    private fun gridClient(call: Any?, request: Any): Any? {
        if (call == null || !DistanceSortedGrid.TEXT_READ_AHEAD_KEYS.all { GrindrNames.has(it) }) return null
        return try {
            val callClass = call.javaClass
            val cached = gridClientField
            val field = if (cached != null && cached.first == callClass) cached.second else run {
                val clientClass = request.javaClass.classLoader!!.loadClass(GrindrNames.name(K.LIB_OKHTTP_CLIENT))
                val fields = generateSequence<Class<*>>(callClass) { it.superclass }
                    .takeWhile { it != Any::class.java }
                    .flatMap { it.declaredFields.asSequence() }
                    .filter { it.type == clientClass && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                    .toList()
                val found = fields.singleOrNull()?.apply { isAccessible = true }
                gridClientField = callClass to found
                found
            }
            field?.get(call)
        } catch (t: Throwable) {
            null
        }
    }

    /** The call class last seen and its client field (null: none), so the fields are walked only once. */
    @Volatile
    private var gridClientField: Pair<Class<*>, java.lang.reflect.Field?>? = null

    /**
     * Sends Grindr's grid [request] again with [pageAddress] (the same request, only the page number changed)
     * as a new call of Grindr's own [client], so it goes through all of Grindr's interceptors (headers, login) and
     * this interceptor's usual changes. Runs on the mod's read-ahead thread, never on Grindr's. The new request is
     * known to this interceptor by object identity while it is on its way, so it is not sorted or read ahead again.
     * Null when it failed; never throws.
     */
    private fun readAhead(client: Any, request: Any, pageAddress: String, path: String): DistanceSortedGrid.TextAnswer? {
        var response: Any? = null
        return try {
            val builder = callMethod(request, GrindrNames.name(K.LIB_OKHTTP_REQUEST_NEW_BUILDER))
            callMethod(builder, GrindrNames.name(K.LIB_OKHTTP_REQUEST_BUILDER_URL), pageAddress)
            val pageRequest = callMethod(builder, GrindrNames.name(K.LIB_OKHTTP_REQUEST_BUILDER_BUILD))
            DistanceSortedGrid.markReadAhead(pageRequest)
            try {
                val call = callMethod(client, GrindrNames.name(K.LIB_OKHTTP_CLIENT_NEW_CALL), pageRequest)
                response = callMethod(call, GrindrNames.name(K.LIB_OKHTTP_CALL_EXECUTE))
            } finally {
                DistanceSortedGrid.unmarkReadAhead(pageRequest)
            }
            // The text already had this interceptor's grid changes; making them again changes nothing.
            val answer = response?.let { readGridAnswer(it, path) }
            if (answer == null) (response as? java.io.Closeable)?.close()
            answer
        } catch (t: Throwable) {
            logd("Grid read-ahead request failed (${unwrap(t).javaClass.simpleName})")
            try {
                (response as? java.io.Closeable)?.close()
            } catch (_: Throwable) {
            }
            null
        }
    }

    /**
     * The page text of a successful grid answer with a body, after this interceptor's own grid changes, or null
     * when it isn't one (then [response] is untouched). Once the body is being read, a failure is an IOException.
     */
    private fun readGridAnswer(response: Any, path: String): DistanceSortedGrid.TextAnswer? {
        val (body, contentType) = try {
            val code = callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_CODE)) as? Int ?: return null
            if (code !in 200..299) return null
            val body = callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_BODY_METHOD)) ?: return null
            val contentLength = callMethod(body, "contentLength") as? Long ?: -1L
            if (contentLength == 0L) return null
            body to callMethod(body, "contentType")
        } catch (t: Throwable) {
            loge("Error intercepting $path (${unwrap(t).javaClass.simpleName})")
            return null
        }
        val text = try {
            callMethod(body, "string") as? String ?: ""
        } catch (t: Throwable) {
            val cause = unwrap(t)
            throw cause as? IOException ?: IOException("GrindrPlus couldn't read the grid page for $path", cause)
        }
        val changed = try {
            if (text.isEmpty()) text else rewriteCascade(text, path)
        } catch (t: Throwable) {
            loge("Error rewriting $path: ${t.message}")
            text
        }
        return DistanceSortedGrid.TextAnswer(changed) { newText ->
            try {
                rebuildResponse(response, body, newText, contentType)
            } catch (t: Throwable) {
                val cause = unwrap(t)
                throw cause as? IOException ?: IOException("GrindrPlus failed to rebuild the response for $path", cause)
            }
        }
    }

    private fun handleResponse(request: Any, response: Any): Any {
        // Set once the body has been (or is being) read: from then on the original response
        // can't be returned, because its body is consumed.
        var bodyTouched = false
        var path = "?"
        try {
            val url = callMethod(request, GrindrNames.name(K.LIB_OKHTTP_REQUEST_URL))
            path = callMethod(url, GrindrNames.name(K.LIB_OKHTTP_HTTP_URL_ENCODED_PATH)) as? String ?: return response
            val host = callMethod(url, GrindrNames.name(K.LIB_OKHTTP_HTTP_URL_HOST)) as? String
            val code = callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_CODE)) as? Int ?: return response

            noteGrindrAnswer(host, code)

            val dumpMode = isDumpMode()
            val isCascadePath = path.contains("/cascade")
            if (isCascadePath) markAppSettledOnce()

            val isInterestingPath = when {
                isCascadePath -> true
                dumpMode -> path in dumpPaths || dumpKeywords.any { path.lowercase().contains(it) }
                else -> path in assignmentPaths
            }
            // Only successful answers with a body are rewritten.
            if (!isInterestingPath || code !in 200..299) return response

            val body = callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_BODY_METHOD)) ?: return response
            val contentLength = callMethod(body, "contentLength") as? Long ?: -1L
            if (contentLength == 0L) return response
            val contentType = callMethod(body, "contentType")

            bodyTouched = true
            val originalJson = callMethod(body, "string") as? String ?: ""

            val newJson = if (originalJson.isEmpty()) {
                originalJson
            } else {
                try {
                    when {
                        isCascadePath -> rewriteCascade(originalJson, path)
                        dumpMode -> {
                            logi("=== RAW DUMP: $path ===")
                            Logger.writeRaw("--- RAW_DUMP_START $path ---")
                            Logger.writeRaw(DumpText.withoutSecrets(originalJson))
                            Logger.writeRaw("--- RAW_DUMP_END $path ---")
                            // Dumping must not change which flags Grindr gets.
                            if (path in assignmentPaths) modifyAssignments(originalJson, path) else originalJson
                        }
                        else -> modifyAssignments(originalJson, path)
                    }
                } catch (t: Throwable) {
                    loge("Error rewriting $path: ${t.message}")
                    originalJson
                }
            }

            // Always rebuild from the text that was read, changed or not.
            return rebuildResponse(response, body, newJson, contentType)
        } catch (t: Throwable) {
            val cause = unwrap(t)
            if (!bodyTouched) {
                loge("Error intercepting $path: ${cause.message}")
                return response
            }
            // The body is (partly) consumed: fail the call the way OkHttp expects.
            if (cause is IOException) throw cause
            loge("Error intercepting $path after reading the body: ${cause.message}")
            Logger.writeRaw(cause.stackTraceToString())
            throw IOException("GrindrPlus failed to rebuild the response for $path", cause)
        }
    }

    /**
     * Rebuilds an OkHttp Response with a new string body, preserving content type.
     */
    private fun rebuildResponse(response: Any, body: Any, json: String, contentType: Any?): Any {
        val mediaType = contentType ?: run {
            val mediaTypeClass = body.javaClass.classLoader!!.loadClass(GrindrNames.name(K.LIB_OKHTTP_MEDIA_TYPE))
            // Kotlin companion holder; the field name "Companion" is a language convention, kept on 26.0.1
            // (this whole path runs only where the okhttp names resolved, i.e. 26.0.1).
            val companion = mediaTypeClass.getDeclaredField("Companion").get(null)
            callMethod(companion, GrindrNames.name(K.LIB_OKHTTP_MEDIA_TYPE_COMPANION_GET), "application/json; charset=utf-8")
        }

        val responseBodyClass = body.javaClass.classLoader!!.loadClass(GrindrNames.name(K.LIB_OKHTTP_RESPONSE_BODY))
        val companionField = responseBodyClass.getDeclaredField("Companion")
        val companion = companionField.get(null)

        val createMethod = companion.javaClass.methods.first { m ->
            m.name == "create" && m.parameterTypes.size == 2
                && m.parameterTypes[0] == String::class.java
        }
        val newBody = createMethod.invoke(companion, json, mediaType)

        val builder = callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_NEW_BUILDER))
        callMethod(builder, "body", newBody)
        return callMethod(builder, "build")
    }

    private fun modifyAssignments(originalJson: String, path: String): String {
        // The flags belong to "Feature granting": with that switch off Grindr gets the server's own.
        if (!Config.isHookEnabled(FeatureGranting.NAME)) return originalJson

        val root = JSONObject(originalJson)
        val assignments = root.optJSONArray("assignments") ?: JSONArray()

        val assignmentMap = mutableMapOf<String, JSONObject>()
        for (i in 0 until assignments.length()) {
            val assignment = assignments.getJSONObject(i)
            val key = assignment.optString("key", "")
            if (key.isNotEmpty()) {
                assignmentMap[key] = assignment
            }
        }

        var overrideCount = 0
        var injectCount = 0
        var passthroughCount = 0

        for (def in FeatureDefinitions.ALL) {
            val configKey = FeatureDefinitions.configKey(def.name)
            val rawValue = Config.get(configKey, def.defaultState.configValue)
            val state = when (rawValue) {
                is Boolean -> FeatureState.fromLegacyBoolean(rawValue)
                is String -> FeatureState.fromConfig(rawValue)
                else -> def.defaultState
            }

            if (state == FeatureState.DEFAULT) {
                passthroughCount++
                continue
            }

            val desiredValue = if (state == FeatureState.ON) "on" else "off"
            val existing = assignmentMap[def.assignmentKey]

            if (existing != null) {
                val currentValue = existing.optString("value", "")
                if (currentValue != desiredValue) {
                    existing.put("value", desiredValue)
                    overrideCount++
                }
            } else {

                val newAssignment = JSONObject().apply {
                    put("key", def.assignmentKey)
                    put("value", desiredValue)
                    put("type", "FEATURE_FLAG")
                    put("source", "assignments")
                }
                assignments.put(newAssignment)
                injectCount++
            }
        }

        root.put("assignments", assignments)

        logd("Assignments interceptor ($path): " +
            "${assignmentMap.size} server flags, " +
            "$overrideCount overridden, " +
            "$injectCount injected, " +
            "$passthroughCount passthrough"
        )

        return root.toString()
    }

    private fun rewriteCascade(originalJson: String, path: String): String {
        var json = originalJson
        var promotedCount = 0

        if (json.contains("partial_profile_v1")) {
            val before = json
            json = json.replace("\"type\":\"partial_profile_v1\"", "\"type\":\"full_profile_v1\"")
            json = json.replace("\"type\": \"partial_profile_v1\"", "\"type\": \"full_profile_v1\"")
            if (json != before) {
                promotedCount = Regex("partial_profile_v1").findAll(before).count() -
                    Regex("partial_profile_v1").findAll(json).count()
            }
        }

        var removedUpsells = 0
        try {
            val root = JSONObject(json)
            if (root.has("items")) {
                val items = root.getJSONArray("items")
                val newItems = JSONArray()
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    val type = item.optString("type", "")
                    if (type !in cascadeUpsellTypes) {
                        newItems.put(item)
                    } else {
                        removedUpsells++
                    }
                }
                if (removedUpsells > 0) {
                    root.put("items", newItems)
                    json = root.toString()
                }
            }
        } catch (e: Exception) {
            loge("Error parsing cascade JSON to remove upsells: ${e.message}")
        }

        if (promotedCount > 0 || removedUpsells > 0) {
            logd("Cascade unlock ($path): promoted $promotedCount partial→full, removed $removedUpsells upsell items")
        }

        return json
    }
}
