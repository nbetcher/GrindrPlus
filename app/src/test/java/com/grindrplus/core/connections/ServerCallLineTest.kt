package com.grindrplus.core.connections

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ServerCallLineTest {

    private fun TestScope.newLine(settled: Boolean = true, loginToken: () -> String? = { null }): ServerCallLine {
        val line = ServerCallLine(
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = Random(7),
            loginToken = loginToken
        )
        if (settled) line.markAppSettled()
        return line
    }

    @Test
    fun line_holdsUntilSettledOrTimeout() = runTest {
        // No settle signal: the call waits out the 15 s startup hold.
        val held = newLine(settled = false)
        var heldStart = -1L
        held.call(CallPriority.USER) {
            heldStart = currentTime
            CallOutcome(200, 1)
        }
        assertTrue("started at $heldStart", heldStart >= 15_000)

        // Settle signal after 1 s: the call runs right then.
        val created = currentTime
        val settled = newLine(settled = false)
        var settledStart = -1L
        val pending = async {
            settled.call(CallPriority.USER) {
                settledStart = currentTime
                CallOutcome(200, 1)
            }
        }
        delay(1_000)
        settled.markAppSettled()
        pending.await()
        assertEquals(created + 1_000, settledStart)
    }

    @Test
    fun line_spacesCalls() = runTest {
        val line = newLine()
        val starts = mutableListOf<Long>()
        List(3) {
            async {
                line.call(CallPriority.USER) {
                    starts.add(currentTime)
                    CallOutcome(200, it)
                }
            }
        }.awaitAll()

        assertEquals(3, starts.size)
        starts.zipWithNext { a, b -> b - a }.forEach { gap ->
            assertTrue("gap $gap", gap in 1_700..3_594)
        }
    }

    @Test
    fun line_userBeforeBackground() = runTest {
        val line = newLine()
        val order = mutableListOf<String>()

        val busy = async {
            line.call(CallPriority.USER) {
                order.add("A")
                delay(1_000)
                CallOutcome(200, "A")
            }
        }
        advanceTimeBy(100)

        val background = async {
            line.call(CallPriority.BACKGROUND) {
                order.add("B")
                CallOutcome(200, "B")
            }
        }
        val user = async {
            line.call(CallPriority.USER) {
                order.add("C")
                CallOutcome(200, "C")
            }
        }
        listOf(busy, background, user).awaitAll()

        assertEquals(listOf("A", "C", "B"), order)
    }

    @Test
    fun line_dropsStaleBackground() = runTest {
        val line = newLine()
        var firstEnd = -1L
        var userStart = -1L
        var backgroundRan = false

        val first = async {
            line.call(CallPriority.USER) {
                delay(100)
                firstEnd = currentTime
                CallOutcome<String>(429, null)
            }
        }
        advanceTimeBy(50)

        val background = async {
            line.call(CallPriority.BACKGROUND) {
                backgroundRan = true
                CallOutcome(200, "B")
            }
        }
        val user = async {
            line.call(CallPriority.USER) {
                userStart = currentTime
                CallOutcome(200, "C")
            }
        }

        first.await()
        assertNull(background.await())
        assertEquals("C", user.await())
        assertTrue(!backgroundRan)
        assertTrue("user started ${userStart - firstEnd} ms after 429", userStart - firstEnd >= 20_400)
    }

    @Test
    fun line_mergesDuplicates() = runTest {
        val line = newLine()
        var invocations = 0

        val results = List(2) {
            async {
                line.call(CallPriority.BACKGROUND, dedupeKey = "profile:1") {
                    invocations++
                    CallOutcome(200, "same")
                }
            }
        }.awaitAll()

        assertEquals(1, invocations)
        assertEquals(listOf("same", "same"), results)
    }

    @Test
    fun line_backsOffOn429() = runTest {
        val line = newLine()
        line.call(CallPriority.USER) { CallOutcome<Int>(429, null) }
        val afterFirst = currentTime

        var secondStart = -1L
        line.call(CallPriority.USER) {
            secondStart = currentTime
            CallOutcome(200, 2)
        }

        assertTrue("second started ${secondStart - afterFirst} ms later", secondStart - afterFirst >= 20_400)
    }

    @Test
    fun line_401PausesThenProbes() = runTest {
        val line = newLine()
        var firstEnd = -1L

        val first = async {
            line.call(CallPriority.USER) {
                delay(1_000)
                firstEnd = currentTime
                CallOutcome<String>(401, null)
            }
        }
        advanceTimeBy(100)
        var queuedBackgroundRan = false
        val queuedBackground = async {
            line.call(CallPriority.BACKGROUND) {
                queuedBackgroundRan = true
                CallOutcome(200, "background")
            }
        }
        var userStart = -1L
        val queuedUser = async {
            line.call(CallPriority.USER) {
                userStart = currentTime
                CallOutcome(200, "user")
            }
        }

        first.await()
        // Queued background calls are dropped, queued user calls wait.
        assertNull(queuedBackground.await())
        assertTrue(!queuedBackgroundRan)
        assertTrue(line.isPausedForAuth)
        assertFalse(line.isAccepting)
        // New background calls are refused during the pause.
        assertNull(line.call(CallPriority.BACKGROUND) { CallOutcome(200, "new") })

        // After the pause (about 60 s) the waiting user call goes out as the probe.
        assertEquals("user", queuedUser.await())
        val waited = userStart - firstEnd
        assertTrue("probe after $waited ms", waited in 40_800..86_250)
        assertFalse(line.isPausedForAuth)
        assertTrue(line.isAccepting)
    }

    @Test
    fun line_401PauseDoublesUntilAnswered() = runTest {
        val line = newLine()
        line.call(CallPriority.USER) { CallOutcome<String>(401, null) }
        val firstEnd = currentTime

        var secondStart = -1L
        line.call(CallPriority.USER) {
            secondStart = currentTime
            CallOutcome<String>(401, null)
        }
        val secondEnd = currentTime

        var thirdStart = -1L
        line.call(CallPriority.USER) {
            thirdStart = currentTime
            CallOutcome(200, "ok")
        }

        assertTrue("first pause ${secondStart - firstEnd}", secondStart - firstEnd in 40_800..86_250)
        assertTrue("second pause ${thirdStart - secondEnd}", thirdStart - secondEnd in 81_600..172_500)
        assertTrue(line.isAccepting)
    }

    @Test
    fun line_resumeEndsPauseAtOnce() = runTest {
        val line = newLine()
        line.call(CallPriority.USER) { CallOutcome<String>(401, null) }
        val pausedAt = currentTime

        var start = -1L
        val waiting = async {
            line.call(CallPriority.USER) {
                start = currentTime
                CallOutcome(200, "resumed")
            }
        }
        advanceTimeBy(5_000)
        line.resume()

        assertEquals("resumed", waiting.await())
        assertTrue("ran ${start - pausedAt} ms after 401", start - pausedAt in 5_000..6_000)
        assertTrue(line.isAccepting)
    }

    @Test
    fun line_thrownRequestIsPlainFailure() = runTest {
        val line = newLine()
        assertNull(line.call<String>(CallPriority.USER) { throw java.io.IOException("offline") })
        val failedAt = currentTime
        assertTrue(line.isAccepting)

        var nextStart = -1L
        assertEquals("next", line.call(CallPriority.BACKGROUND) {
            nextStart = currentTime
            CallOutcome(200, "next")
        })
        // Normal spacing, no back-off.
        assertTrue("gap ${nextStart - failedAt}", nextStart - failedAt in 1_700..3_594)
    }

    @Test
    fun line_cancelledCallIsNeverSent() = runTest {
        val line = newLine()
        val first = async {
            line.call(CallPriority.USER) {
                delay(1_000)
                CallOutcome(200, "A")
            }
        }
        advanceTimeBy(100)
        var cancelledRan = false
        val cancelled = async {
            line.call(CallPriority.USER) {
                cancelledRan = true
                CallOutcome(200, "B")
            }
        }
        advanceTimeBy(100)
        cancelled.cancel()

        first.await()
        advanceTimeBy(60_000)
        assertEquals("C", line.call(CallPriority.USER) { CallOutcome(200, "C") })
        assertFalse(cancelledRan)
    }

    @Test
    fun line_canSendAtOnceOnlyWhenNothingWaits() = runTest {
        val line = newLine(settled = false)
        advanceTimeBy(100)
        assertFalse("start-up hold", line.canSendAtOnce)
        line.markAppSettled()
        assertTrue("idle", line.canSendAtOnce)

        val running = async {
            line.call(CallPriority.USER) {
                delay(1_000)
                CallOutcome(200, "A")
            }
        }
        advanceTimeBy(500)
        assertFalse("a call is running", line.canSendAtOnce)
        running.await()
        assertFalse("spacing", line.canSendAtOnce)
        advanceTimeBy(5_000)
        assertTrue("idle again", line.canSendAtOnce)

        // The hold also ends by itself, without any call.
        val unsettled = newLine(settled = false)
        advanceTimeBy(15_001)
        assertTrue("hold over", unsettled.canSendAtOnce)
    }

    @Test
    fun line_newLoginEndsThePause() = runTest {
        var token = "old"
        val line = newLine(loginToken = { token })
        line.call(CallPriority.USER) { CallOutcome<String>(401, null) }
        val pausedAt = currentTime

        var start = -1L
        val waiting = async {
            line.call(CallPriority.USER) {
                start = currentTime
                CallOutcome(200, "sent")
            }
        }
        // The same login stays paused.
        advanceTimeBy(20_000)
        assertEquals(-1L, start)
        assertTrue(line.isPausedForAuth)

        token = "new"
        assertEquals("sent", waiting.await())
        assertTrue("ran ${start - pausedAt} ms after the 401", start - pausedAt in 20_000..26_000)
    }

    @Test
    fun line_newLoginIsSeenWithNothingQueued() = runTest {
        var token = "old"
        val line = newLine(loginToken = { token })
        line.call(CallPriority.USER) { CallOutcome<String>(401, null) }
        advanceTimeBy(10_000)
        assertNull(line.call(CallPriority.BACKGROUND) { CallOutcome(200, "dropped") })

        token = "new"
        assertEquals("sent", line.call(CallPriority.BACKGROUND) { CallOutcome(200, "sent") })
    }
}
