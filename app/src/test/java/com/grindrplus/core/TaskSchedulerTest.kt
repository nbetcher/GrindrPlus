package com.grindrplus.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskSchedulerTest {
    @Test
    fun periodic_sameNameLeavesOneRunning() = runTest {
        val scheduler = TaskScheduler(backgroundScope)
        val first = scheduler.periodic("t", 60_000) {}
        val second = scheduler.periodic("t", 60_000) {}
        runCurrent()

        assertFalse(first.isActive)
        assertTrue(second.isActive)
        scheduler.cancelTask("t")
        runCurrent()
        assertFalse(second.isActive)
    }

    @Test
    fun once_replacedJobDoesNotForgetTheNewOne() = runTest {
        val scheduler = TaskScheduler(backgroundScope)
        scheduler.once("t") { awaitCancellation() }
        runCurrent()
        val second = scheduler.once("t") { awaitCancellation() }
        runCurrent() // The first one ends now, after the second took its name.

        assertTrue(second.isActive)
        assertTrue(scheduler.isTaskRunning("t"))
    }

    @Test
    fun periodic_zeroIntervalStillWaits() = runTest {
        val scheduler = TaskScheduler(backgroundScope)
        var runs = 0
        scheduler.periodic("t", 0) {
            runs++
            // Ends the loop when nothing ever waits; virtual time would not move on.
            if (runs > 10) awaitCancellation()
        }
        advanceTimeBy(30_000)
        assertEquals(1, runs)
    }
}
