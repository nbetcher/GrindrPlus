package com.grindrplus.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SuspendRewriteRegistryTest {
    private val suspended = Any()
    private val isSuspended: (Any?) -> Boolean = { it === suspended }

    @Test
    fun rewriteAppliedOnResume() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()

        registry.track(continuation, isSuspended) {
            assertEquals(SuspendRewriteRegistry.Attach.ATTACHED, registry.attach(continuation) { "rewritten:$it" })
            suspended
        }

        assertTrue(registry.isTracked(continuation))
        assertEquals("rewritten:answer", registry.onResume(continuation, "answer"))
    }

    @Test
    fun onlyFirstResumeIsRewritten() {
        // The same continuation resumes again at the caller's next suspension point:
        // that unrelated value must not be touched.
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        registry.track(continuation, isSuspended) {
            registry.attach(continuation) { "rewritten" }
            suspended
        }

        assertEquals("rewritten", registry.onResume(continuation, "first"))
        assertFalse(registry.isTracked(continuation))
        assertEquals("second", registry.onResume(continuation, "second"))
    }

    @Test
    fun resumeBeforeAttachLeavesResultAndNothingBehind() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        var outcome: SuspendRewriteRegistry.Attach? = null

        registry.track(continuation, isSuspended) {
            // Fast failure: the call resumes on another thread before the rewrite is attached.
            assertEquals("fast", registry.onResume(continuation, "fast"))
            outcome = registry.attach(continuation) { "rewritten" }
            suspended
        }

        assertEquals(SuspendRewriteRegistry.Attach.ALREADY_RESUMED, outcome)
        assertFalse(registry.isTracked(continuation))
        assertEquals("later", registry.onResume(continuation, "later"))
    }

    @Test
    fun callThatDidNotSuspendLeavesNoEntry() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        registry.track(continuation, isSuspended) { "direct answer" }
        assertFalse(registry.isTracked(continuation))
        assertEquals("next", registry.onResume(continuation, "next"))
    }

    @Test
    fun callThatThrowsLeavesNoEntry() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        try {
            registry.track(continuation, isSuspended) { throw IllegalStateException("boom") }
        } catch (_: IllegalStateException) {
        }
        assertFalse(registry.isTracked(continuation))
    }

    @Test
    fun attachOutsideTrackIsNotTracked() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        assertEquals(SuspendRewriteRegistry.Attach.NOT_TRACKED, registry.attach(continuation) { it })
        assertFalse(registry.isTracked(continuation))
    }

    @Test
    fun attachForOtherContinuationIsNotTracked() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        registry.track(continuation, isSuspended) {
            assertEquals(SuspendRewriteRegistry.Attach.NOT_TRACKED, registry.attach(Any()) { it })
            suspended
        }
    }

    @Test
    fun nestedRewritesRunInnermostFirst() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        registry.track(continuation, isSuspended) {
            val inner = registry.track(continuation, isSuspended) {
                registry.attach(continuation) { "$it+inner" }
                suspended
            }
            registry.attach(continuation) { "$it+outer" }
            inner
        }
        assertEquals("v+inner+outer", registry.onResume(continuation, "v"))
    }

    @Test
    fun cancelledCallIsNotRewritten() {
        // What a coroutine resumes with when the call was cancelled or crashed.
        val failure = Class.forName("kotlin.Result\$Failure")
            .getConstructor(Throwable::class.java)
            .newInstance(java.util.concurrent.CancellationException())
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        registry.track(continuation, isSuspended) {
            registry.attach(continuation) { "rewritten" }
            suspended
        }
        assertSame(failure, registry.onResume(continuation, failure))
        assertFalse(registry.isTracked(continuation))
    }

    @Test
    fun nullResumeValuePassesThrough() {
        val registry = SuspendRewriteRegistry()
        val continuation = Any()
        registry.track(continuation, isSuspended) {
            registry.attach(continuation) { "rewritten" }
            suspended
        }
        assertSame(null, registry.onResume(continuation, null))
        assertFalse(registry.isTracked(continuation))
    }
}
