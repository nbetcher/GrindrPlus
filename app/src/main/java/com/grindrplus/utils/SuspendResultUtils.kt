package com.grindrplus.utils

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Rewrites the result of a Retrofit service call with [onResult], whether the call answered at
 * once or suspended. Call it from inside a [RetrofitUtils.hookService] handler, after invoking
 * the original handler, with that handler's `args` and result.
 *
 * When the call suspended, the rewrite is applied when the caller's coroutine resumes. The
 * resume hook is put in place by `hookService` *before* the original handler runs, so a call
 * that fails almost at once (e.g. offline) is still rewritten, and nothing is left behind once
 * the call has resumed. If the resume still beats this call (a few microseconds of window),
 * the result is left as it is rather than rewriting some later, unrelated resume.
 */
fun withSuspendResult(args: Array<Any?>, result: Any, onResult: (Array<Any?>, Any) -> Any): Any {
    if (!SuspendRewrites.isSuspended(result)) return onResult(args, result)

    val continuation = args.lastOrNull() ?: return result
    when (SuspendRewrites.registry.attach(continuation) { value -> onResult(args, value) }) {
        SuspendRewriteRegistry.Attach.ATTACHED -> {}
        SuspendRewriteRegistry.Attach.ALREADY_RESUMED ->
            Logger.w("Call finished before its result could be changed; left as is", LogSource.MODULE)
        SuspendRewriteRegistry.Attach.NOT_TRACKED ->
            Logger.d("withSuspendResult used outside RetrofitUtils.hookService; result left as is", LogSource.MODULE)
    }
    return result
}

/** Xposed side of [withSuspendResult]: one permanent resume hook per continuation class. */
internal object SuspendRewrites {
    val registry = SuspendRewriteRegistry()

    /** Classes with the resume hook in place (true) or that can't be hooked (false). */
    private val hookedClasses = ConcurrentHashMap<Class<*>, Boolean>()

    fun isSuspended(result: Any?): Boolean = result?.toString() == "COROUTINE_SUSPENDED"

    /**
     * Runs [block] (the service call) with its continuation (the last of [args]) tracked, so a
     * [withSuspendResult] inside [block] can rewrite the value the call resumes with.
     */
    fun <T> track(args: Array<Any?>, block: () -> T): T {
        val continuation = args.lastOrNull()
        if (continuation == null || !ensureHooked(continuation.javaClass)) return block()
        return registry.track(continuation, ::isSuspended, block)
    }

    private fun ensureHooked(clazz: Class<*>): Boolean {
        hookedClasses[clazz]?.let { return it }
        // Only continuations (coroutine state machines) declare invokeSuspend.
        val hasInvokeSuspend = clazz.declaredMethods.any { it.name == "invokeSuspend" }
        val hooked = hasInvokeSuspend && try {
            clazz.hook("invokeSuspend", HookStage.BEFORE) { param ->
                val continuation = param.nullableThisObject() ?: return@hook
                if (!registry.isTracked(continuation)) return@hook
                val value = param.args().getOrNull(0)
                val rewritten = try {
                    registry.onResume(continuation, value)
                } catch (t: Throwable) {
                    Logger.e("Changing a call result failed: ${t.message}", LogSource.MODULE)
                    Logger.writeRaw(t.stackTraceToString())
                    value
                }
                if (rewritten !== value) param.setArg(0, rewritten)
            }.isNotEmpty()
        } catch (t: Throwable) {
            Logger.e("Couldn't hook ${clazz.name}.invokeSuspend: ${t.message}", LogSource.MODULE)
            false
        }
        return hookedClasses.putIfAbsent(clazz, hooked) ?: hooked
    }
}

/**
 * Bookkeeping of [withSuspendResult], free of Xposed so it can be tested.
 * A tracked continuation is resumed exactly once for the tracked call; its entry is used up by
 * that resume (or dropped when the call didn't suspend), so later resumes of the same
 * continuation are never touched.
 */
internal class SuspendRewriteRegistry {
    enum class Attach { ATTACHED, ALREADY_RESUMED, NOT_TRACKED }

    private class Entry(continuation: Any) {
        // Weak, so the entry doesn't keep its own key alive in the weak map.
        val continuation = WeakReference(continuation)
        var depth = 0
        var resumed = false
        var rewrite: ((Any) -> Any)? = null
    }

    // Keys are continuations, which use identity equals/hashCode. Entries are removed when the
    // call resumes or didn't suspend; the map is weak so a call that never resumes at all
    // (rare: cancellation also resumes) can still be collected once nothing else holds it.
    private val pending: MutableMap<Any, Entry> = Collections.synchronizedMap(WeakHashMap())
    private val current = ThreadLocal<Entry?>()

    fun <T> track(continuation: Any, isSuspended: (Any?) -> Boolean, block: () -> T): T {
        val entry = synchronized(pending) {
            val existing = pending[continuation]
            (existing?.takeIf { !it.resumed } ?: Entry(continuation).also { pending[continuation] = it })
                .also { it.depth++ }
        }
        val outer = current.get()
        current.set(entry)
        var suspended = false
        try {
            val result = block()
            suspended = isSuspended(result)
            return result
        } finally {
            current.set(outer)
            synchronized(pending) {
                entry.depth--
                // An answer that didn't suspend never resumes the continuation: forget the entry.
                if (entry.depth == 0 && !suspended && pending[continuation] === entry) {
                    pending.remove(continuation)
                }
            }
        }
    }

    /** Called from inside [track]'s block. Several rewrites of one call run innermost first. */
    fun attach(continuation: Any, rewrite: (Any) -> Any): Attach {
        val entry = current.get()?.takeIf { it.continuation.get() === continuation }
            ?: return Attach.NOT_TRACKED
        return synchronized(pending) {
            if (entry.resumed) {
                Attach.ALREADY_RESUMED
            } else {
                val before = entry.rewrite
                entry.rewrite = if (before == null) rewrite else { value -> rewrite(before(value)) }
                Attach.ATTACHED
            }
        }
    }

    fun isTracked(continuation: Any): Boolean = pending.containsKey(continuation)

    /** The value to resume [continuation] with. Uses up the entry of the tracked call. */
    fun onResume(continuation: Any, value: Any?): Any? {
        val rewrite = synchronized(pending) {
            val entry = pending.remove(continuation) ?: return value
            entry.resumed = true
            entry.rewrite
        } ?: return value
        // A cancelled or crashed call resumes with kotlin.Result.Failure: no answer, so nothing to rewrite.
        // Compared by name because Grindr has its own copy of Kotlin.
        if (value == null || value.javaClass.name == "kotlin.Result\$Failure") return value
        return rewrite(value)
    }
}
