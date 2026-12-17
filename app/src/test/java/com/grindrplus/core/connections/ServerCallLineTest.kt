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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ServerCallLineTest {

    private fun TestScope.newLine(settled: Boolean = true): ServerCallLine {
        val line = ServerCallLine(
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = Random(7)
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
            assertTrue("gap $gap", gap in 2_000..3_250)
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
        assertTrue("user started ${userStart - firstEnd} ms after 429", userStart - firstEnd >= 24_000)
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

        assertTrue("second started ${secondStart - afterFirst} ms later", secondStart - afterFirst >= 24_000)
    }

    @Test
    fun line_401StopsUntilResume() = runTest {
        val line = newLine()

        val first = async {
            line.call(CallPriority.USER) {
                delay(1_000)
                CallOutcome<String>(401, null)
            }
        }
        advanceTimeBy(100)
        val pending = async {
            line.call(CallPriority.USER) { CallOutcome(200, "pending") }
        }

        first.await()
        assertNull(pending.await())
        assertNull(line.call(CallPriority.USER) { CallOutcome(200, "new") })

        line.resume()
        val afterResume = line.call(CallPriority.USER) { CallOutcome(200, "resumed") }
        assertNotNull(afterResume)
        assertEquals("resumed", afterResume)
    }
}
