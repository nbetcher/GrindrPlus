package com.grindrplus.hooks.okhttp

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import java.lang.reflect.Modifier

/**
 * The Assignments interceptor's way in where okhttp's interceptor names are gone (26.28.0).
 *
 * It hooks, after it ran, okhttp's own "run every interceptor and return the final response" method of the call
 * class. That method runs exactly once per call (for both the waiting and the background way of running a call)
 * and sits outside every interceptor, where the mod's interceptor sits on 26.0.1. A plain method hook (not an
 * added interceptor object) lets Grindr's own network errors pass through untouched, and lets the mod fail a call
 * with a normal network error when it must.
 */
object ChainHook {
    private const val HOOK_NAME = "Assignments interceptor"

    /** The anonymous flags address on newer Grindr versions (26.0.1 used `/public/v1/public-features`). */
    private const val NEW_PUBLIC_ASSIGNMENTS_PATH = "/public/v1/assignments"

    /** What this path reuses from the Assignments interceptor, passed in as it is. */
    class Tools(
        val noteGrindrAnswer: (host: String?, code: Int) -> Unit,
        val markAppSettledOnce: () -> Unit,
        val rewriteCascade: (text: String, path: String) -> String,
        val modifyAssignments: (text: String, path: String) -> String,
        val isDumpMode: () -> Boolean,
        val assignmentPaths: Set<String>,
        val dumpPaths: Set<String>,
        val dumpKeywords: List<String>,
    )

    fun install(classLoader: ClassLoader, tools: Tools) {
        try {
            val callClass = classLoader.loadClass(GrindrNames.name(K.LIB_OKHTTP_REAL_CALL))
            val responseClass = classLoader.loadClass(GrindrNames.name(K.LIB_OKHTTP_RESPONSE))
            val bodyClass = classLoader.loadClass(GrindrNames.name(K.LIB_OKHTTP_RESPONSE_BODY))

            val shape = OkhttpShape.of(responseClass, bodyClass)
            if (shape == null) {
                logi("Assignments interceptor is off: this Grindr version's network library didn't look as expected")
                return
            }

            val name = GrindrNames.name(K.LIB_OKHTTP_REAL_CALL_RUN_CHAIN)
            val runChain = callClass.declaredMethods.filter {
                it.name == name && it.parameterTypes.isEmpty() && it.returnType == responseClass &&
                    !Modifier.isStatic(it.modifiers)
            }.singleOrNull()
            if (runChain == null) {
                logi("Assignments interceptor is off: the network library's call step wasn't found exactly once")
                return
            }

            val paths = Paths(
                assignments = tools.assignmentPaths + NEW_PUBLIC_ASSIGNMENTS_PATH,
                dump = tools.dumpPaths + NEW_PUBLIC_ASSIGNMENTS_PATH,
            )

            runChain.hook(HookStage.AFTER) { param ->
                try {
                    val outcome = ChainResult.after(
                        param.throwable(),
                        param.getResult(),
                        { response, markRead -> rewrite(shape, tools, paths, response, markRead) },
                        ::loge,
                    )
                    when (outcome) {
                        is ChainResult.Outcome.Replace -> param.setResult(outcome.response)
                        is ChainResult.Outcome.Fail -> param.setThrowable(outcome.error)
                        ChainResult.Outcome.Keep -> Unit
                    }
                } catch (_: Throwable) {
                    // ChainResult never throws; nothing else here may break Grindr's call.
                }
            }
            logi("Assignments interceptor is on (hooked the network library's call step)")
        } catch (t: Throwable) {
            loge("Assignments interceptor is off: couldn't hook the network library (${t.javaClass.simpleName})")
        }
    }

    private class Paths(val assignments: Set<String>, val dump: Set<String>)

    /**
     * Same rules as the 26.0.1 interceptor: note Grindr's own successful answers, release the server line on the
     * first grid answer, and rewrite only successful answers with a body on the interesting addresses. Returns null
     * (body not read) to leave the response alone; once [markRead] was called it always returns a rebuilt response
     * or throws.
     */
    private fun rewrite(shape: OkhttpShape, tools: Tools, paths: Paths, response: Any, markRead: () -> Unit): Any? {
        val line = ResponseLine.parse(response.toString()) ?: return null
        tools.noteGrindrAnswer(line.host, line.code)

        val path = line.path
        val dumpMode = tools.isDumpMode()
        val isCascadePath = path.contains("/cascade")
        if (isCascadePath) tools.markAppSettledOnce()

        val isInterestingPath = when {
            isCascadePath -> true
            dumpMode -> path in paths.dump || tools.dumpKeywords.any { path.lowercase().contains(it) }
            else -> path in paths.assignments
        }
        if (!isInterestingPath || line.code !in 200..299) return null

        val body = shape.body(response) ?: return null
        val contentType = shape.contentType(body)

        markRead()
        val text = shape.string(body)
        val changed = ChainResult.textAfterRewrite(
            text,
            { original ->
                when {
                    isCascadePath -> tools.rewriteCascade(original, path)
                    dumpMode -> {
                        logi("=== RAW DUMP: $path ===")
                        Logger.writeRaw("--- RAW_DUMP_START $path ---")
                        Logger.writeRaw(DumpText.withoutSecrets(original))
                        Logger.writeRaw("--- RAW_DUMP_END $path ---")
                        // Dumping must not change which flags Grindr gets.
                        if (path in paths.assignments) tools.modifyAssignments(original, path) else original
                    }
                    else -> tools.modifyAssignments(original, path)
                }
            },
            ::loge,
        )
        // Always rebuild from the text that was read, changed or not.
        return shape.withBody(response, shape.newBody(changed, contentType))
    }

    private fun logi(message: String) {
        Logger.i(message, LogSource.HOOK, HOOK_NAME)
    }

    private fun loge(message: String) {
        Logger.e(message, LogSource.HOOK, HOOK_NAME)
    }
}
