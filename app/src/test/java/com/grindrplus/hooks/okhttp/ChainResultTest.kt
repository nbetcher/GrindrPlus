package com.grindrplus.hooks.okhttp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The "body touched" rule: before the body is read anything going wrong keeps Grindr's response; after it, the
 * call gets a rebuilt response or a normal network error (IOException), never anything else.
 */
class ChainResultTest {

    private val response = Any()
    private val logs = mutableListOf<String>()
    private val log: (String) -> Unit = { logs += it }

    @Test
    fun grindrErrorPassesThroughUntouched() {
        var called = false
        val outcome = ChainResult.after(IOException("timeout"), null, { _, _ -> called = true; Any() }, log)
        assertSame(ChainResult.Outcome.Keep, outcome)
        assertFalse(called)

        val withResponse = ChainResult.after(IOException("timeout"), response, { _, _ -> called = true; Any() }, log)
        assertSame(ChainResult.Outcome.Keep, withResponse)
        assertFalse(called)

        val noResponse = ChainResult.after(null, null, { _, _ -> called = true; Any() }, log)
        assertSame(ChainResult.Outcome.Keep, noResponse)
        assertFalse(called)
    }

    @Test
    fun failureAfterBodyReadIsIOException() {
        val problem = IllegalStateException("broken")
        val outcome = ChainResult.after(null, response, { _, markRead -> markRead(); throw problem }, log)
        assertTrue(outcome is ChainResult.Outcome.Fail)
        assertSame(problem, (outcome as ChainResult.Outcome.Fail).error.cause)

        val io = IOException("read failed")
        val ioOutcome = ChainResult.after(null, response, { _, markRead -> markRead(); throw io }, log)
        assertSame(io, (ioOutcome as ChainResult.Outcome.Fail).error)
    }

    @Test
    fun anyFailureBeforeMarkReadKeepsResponse() {
        val failures = listOf<Throwable>(IOException("a"), RuntimeException("b"), Error("c"))
        for (failure in failures) {
            logs.clear()
            val outcome = ChainResult.after(null, response, { _, _ -> throw failure }, log)
            assertSame(ChainResult.Outcome.Keep, outcome)
            assertEquals(1, logs.size)
        }
    }

    @Test
    fun nullAfterMarkReadIsFail() {
        val outcome = ChainResult.after(null, response, { _, markRead -> markRead(); null }, log)
        assertTrue(outcome is ChainResult.Outcome.Fail)
    }

    @Test
    fun rebuiltResponseReplaces() {
        val rebuilt = Any()
        val outcome = ChainResult.after(null, response, { _, markRead -> markRead(); rebuilt }, log)
        assertSame(rebuilt, (outcome as ChainResult.Outcome.Replace).response)
    }

    @Test
    fun rewriteErrorAfterReadRebuildsOriginalText() {
        val text = ChainResult.textAfterRewrite("{\"a\":1}", { throw IllegalArgumentException("bad json") }, log)
        assertEquals("{\"a\":1}", text)
        assertEquals(1, logs.size)
        assertEquals("", ChainResult.textAfterRewrite("", { "changed" }, log))
        assertEquals("changed", ChainResult.textAfterRewrite("x", { "changed" }, log))
    }

    @Test
    fun uninterestingPathIsNotRead() {
        val outcome = ChainResult.after(null, response, { _, _ -> null }, log)
        assertSame(ChainResult.Outcome.Keep, outcome)
        assertTrue(logs.isEmpty())
    }
}
