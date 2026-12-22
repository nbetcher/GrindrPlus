package com.grindrplus.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceRulesTest {
    private fun stop(time: Long) = ExitRecord(time, 10, 125, "fully stop com.grindrplus/0 by user request")
    private fun killed(time: Long, reason: Int = 13) = ExitRecord(time, reason, 400, "too many cached")

    @Test fun startsForEveryTriggerWhenItIsMissing() =
        StartTrigger.values().forEach { assertTrue(ServiceRules.shouldStart(it, true, false, false)) }

    @Test fun neverStartsWithTheSwitchOffOrWhenItAlreadyRuns() = StartTrigger.values().forEach {
        assertFalse(ServiceRules.shouldStart(it, false, false, false))
        assertFalse(ServiceRules.shouldStart(it, true, true, false))
    }

    @Test fun afterStopOnlyABootOrOpeningTheAppStartsIt() {
        val started = StartTrigger.values().filter { ServiceRules.shouldStart(it, true, false, true) }
        assertEquals(listOf(StartTrigger.BOOT, StartTrigger.MANAGER_OPENED), started)
    }

    @Test fun aBootMessageOnlyCountsAfterARealRestart() {
        val unknown = ServiceRules.UNKNOWN_BOOT
        assertEquals(StartTrigger.CHECK, ServiceRules.realTrigger(StartTrigger.BOOT, 7, 7))
        for ((cleared, current) in listOf(7 to 8, unknown to 7, 7 to unknown, unknown to unknown)) {
            assertEquals(StartTrigger.BOOT, ServiceRules.realTrigger(StartTrigger.BOOT, cleared, current))
        }
        for (other in StartTrigger.values().filter { it != StartTrigger.BOOT }) {
            assertEquals(other, ServiceRules.realTrigger(other, 7, 7))
            assertEquals(other, ServiceRules.realTrigger(other, 7, 8))
        }
    }

    @Test fun aBindEntersTheForegroundUnlessTheUserStoppedIt() {
        assertTrue(ServiceRules.foregroundOnBind(true, false))
        assertFalse(ServiceRules.foregroundOnBind(true, true))
        assertTrue(ServiceRules.foregroundOnBind(false, true)) // switch off: as before
    }

    @Test fun keepRunningDefaultsToOn() {
        for (text in listOf(null, "", "{}", "{\"keep_ser", "{\"keep_service_running\":null}")) assertTrue(ServiceRules.keepRunning(text))
        assertTrue(ServiceRules.keepRunning("{\"keep_service_running\":true}"))
        assertFalse(ServiceRules.keepRunning("{\"keep_service_running\":false}"))
    }

    @Test fun onlyTheStopButtonCountsAsStop() {
        assertTrue(ServiceRules.isUserStop(stop(1)))
        assertFalse(ServiceRules.isUserStop(ExitRecord(1, 10, 125, "remove task")))
        assertFalse(ServiceRules.isUserStop(ExitRecord(1, 10, 125, "a text from a newer Android")))
        assertFalse(ServiceRules.isUserStop(ExitRecord(1, 13, 125, "fully stop com.grindrplus/0 by user request")))
    }

    @Test fun forceStopCountsAsStopButAnUpdateDoesNot() {
        val forced = ExitRecord(1, 10, 125, "stop com.grindrplus due to from pid 1234")
        assertTrue(ServiceRules.isUserStop(forced))
        assertEquals("Service ended 03:12: Force Stop, by the user or the phone (reason 10, importance 125)", ServiceRules.exitLine(forced, "03:12"))

        val updated = ExitRecord(1, 10, 125, "stop com.grindrplus due to installPackageLI")
        assertFalse(ServiceRules.isUserStop(updated))
        assertEquals("Service ended 03:12: closed on request (reason 10, importance 125)", ServiceRules.exitLine(updated, "03:12"))
    }

    @Test fun stopCountsUntilItIsCleared() {
        assertTrue(ServiceRules.stoppedByUser(false, 100, listOf(killed(300), stop(200))))
        assertFalse(ServiceRules.stoppedByUser(false, 250, listOf(killed(300), stop(200))))
    }

    @Test fun stopStaysKnownWhenItsRecordIsGone() =
        assertTrue(ServiceRules.stoppedByUser(true, 100, listOf(killed(900), killed(800))))

    @Test fun logsNewExitsOldestFirstFiveAtMost() {
        val records = (1L..9L).map { killed(it * 10) }.reversed()
        assertEquals(listOf(50L, 60L, 70L, 80L, 90L), ServiceRules.toLog(records, 20, 1000).map { it.time })
        assertEquals(emptyList<ExitRecord>(), ServiceRules.toLog(records, 90, 1000))
    }

    /** A "last logged" time in the future means the clock was wrong then: it doesn't count. */
    @Test fun clockSetBackLogsAgainFromNow() =
        assertEquals(listOf(10L), ServiceRules.toLog(listOf(killed(10)), 5000, 100).map { it.time })

    /** After the clock was set back, a record "from the future" waits until the clock has passed it. */
    @Test fun recordsFromTheFutureWaitForTheClock() {
        val records = listOf(killed(500), killed(50))
        assertEquals(listOf(50L), ServiceRules.toLog(records, 0, 100).map { it.time })
        assertEquals(listOf(500L), ServiceRules.toLog(records, 50, 600).map { it.time })
    }

    @Test fun exitLinesUsePlainWords() {
        assertEquals("Service ended 03:12: Android needed memory (reason 3, importance 400)", ServiceRules.exitLine(killed(1, 3), "03:12"))
        assertEquals("Service ended 03:12: stopped by the user (reason 10, importance 125)", ServiceRules.exitLine(stop(1), "03:12"))
        assertEquals("Service ended 03:12: unknown (reason 99, importance 400)", ServiceRules.exitLine(killed(1, 99), "03:12"))
    }

    @Test fun alarmKindFollowsThePermission() {
        assertEquals(AlarmKind.EXACT, ServiceRules.alarmKind(true))
        assertEquals(AlarmKind.ORDINARY, ServiceRules.alarmKind(false))
    }

    @Test fun notificationHidesTheNameWhileDisguised() {
        assertEquals("GrindrPlus" to "Background service active", ServiceRules.notificationText(false))
        assertEquals("CalculatorPlus" to "Running in the background", ServiceRules.notificationText(true))
    }
}
