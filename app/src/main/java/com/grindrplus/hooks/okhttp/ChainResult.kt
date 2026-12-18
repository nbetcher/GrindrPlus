package com.grindrplus.hooks.okhttp

import java.io.IOException
import java.lang.reflect.InvocationTargetException

/**
 * Decides what okhttp gets back after the mod looked at a finished call's response. Only one rule matters for
 * safety: once the response body has started to be read, Grindr's response can't be handed back any more (its
 * body is used up), so the call either gets a rebuilt response or fails as a normal network error
 * ([IOException]). Before that point, anything that goes wrong keeps Grindr's response as it was.
 */
object ChainResult {
    sealed interface Outcome {
        /** Leave Grindr's result (or Grindr's own error) exactly as it is. */
        object Keep : Outcome

        /** Hand back this rebuilt response instead. */
        data class Replace(val response: Any) : Outcome

        /** Fail the call with this network error. */
        data class Fail(val error: IOException) : Outcome
    }

    /**
     * [thrown] and [response] are what Grindr's call ended with. [rewrite] gets the response and a `markRead`
     * function it must call just before it starts reading the body; it returns the new response, or null to
     * leave the response alone (only allowed before `markRead`). Never throws.
     */
    fun after(
        thrown: Throwable?,
        response: Any?,
        rewrite: (response: Any, markRead: () -> Unit) -> Any?,
        log: (String) -> Unit,
    ): Outcome {
        // Grindr's own error or empty result passes through untouched.
        if (thrown != null || response == null) return Outcome.Keep
        var read = false
        val result = try {
            rewrite(response) { read = true }
        } catch (t: Throwable) {
            val cause = unwrap(t)
            if (!read) {
                safeLog(log, "Assignments interceptor left an answer as it was (${cause.javaClass.simpleName})")
                return Outcome.Keep
            }
            safeLog(log, "Assignments interceptor couldn't finish an answer it had started reading (${cause.javaClass.simpleName})")
            return Outcome.Fail(cause as? IOException ?: IOException("GrindrPlus failed to rebuild the response", cause))
        }
        if (result != null) return Outcome.Replace(result)
        if (!read) return Outcome.Keep
        safeLog(log, "Assignments interceptor read an answer but couldn't rebuild it")
        return Outcome.Fail(IOException("GrindrPlus read the response but couldn't rebuild it"))
    }

    /**
     * The text to put back into a body that was read: [change] applied to [text], or [text] itself when it is
     * empty or [change] throws (one log line), so a read body is always rebuilt. Never throws.
     */
    fun textAfterRewrite(text: String, change: (String) -> String, log: (String) -> Unit): String {
        if (text.isEmpty()) return text
        return try {
            change(text)
        } catch (t: Throwable) {
            safeLog(log, "Assignments interceptor couldn't change an answer, kept its text (${t.javaClass.simpleName})")
            text
        }
    }

    /** Strips reflection wrappers so the real error is seen (and an IOException stays the same object). */
    private fun unwrap(t: Throwable): Throwable {
        var current = t
        while (current is InvocationTargetException) {
            val cause = current.targetException ?: return current
            if (cause === current) return current
            current = cause
        }
        return current
    }

    private fun safeLog(log: (String) -> Unit, line: String) {
        try {
            log(line)
        } catch (_: Throwable) {
        }
    }
}
