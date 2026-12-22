package com.grindrplus.manager

import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.manager.blocks.readBlockEvent
import com.grindrplus.manager.tasks.TaskErrorExplainer
import com.grindrplus.manager.tasks.TaskRunEvent
import com.grindrplus.manager.tasks.readTaskRun
import com.grindrplus.manager.tasks.taskHealth
import com.grindrplus.manager.ui.cloneLabel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryRulesTest {
    private val interval = 15 * 60 * 1000L
    private val hour = 60 * 60 * 1000L
    private val now = 1_800_000_000_000L

    /** On-time runs from [fromHoursAgo] to [toHoursAgo] hours before now. */
    private fun runs(fromHoursAgo: Int, toHoursAgo: Int, success: Boolean = true): List<TaskRunEvent> =
        (now - fromHoursAgo * hour..now - toHoursAgo * hour step interval).map {
            TaskRunEvent("Always Online", success, null, it, 10, GRINDR_PACKAGE_NAME)
        }

    @Test
    fun regularSuccessfulRunsAreHealthy() {
        assertEquals(1f, taskHealth(runs(23, 0), interval, now, enabled = true)!!, 0.001f)
    }

    @Test
    fun failedRunsAreNotHealthy() {
        assertEquals(0f, taskHealth(runs(23, 0, success = false), interval, now, enabled = true)!!, 0f)
        assertEquals(0f, taskHealth(runs(0, 0, success = false), interval, now, enabled = true)!!, 0f)
    }

    @Test
    fun aStoppedTaskLosesHealth() {
        assertEquals(0.5f, taskHealth(runs(24, 12), interval, now, enabled = true)!!, 0.05f)
        assertEquals(0f, taskHealth(runs(90, 72), interval, now, enabled = true)!!, 0f)
    }

    @Test
    fun aTaskSwitchedOffIsNotJudgedByTheTimeSince() {
        assertNull(taskHealth(runs(90, 72), interval, now, enabled = false))
        assertEquals(1f, taskHealth(runs(20, 12), interval, now, enabled = false)!!, 0.001f)
    }

    @Test
    fun aTaskThatRunsOnceADayIsNotAtZeroBetweenItsRuns() {
        fun oneRun(hoursAgo: Int) = runs(hoursAgo, hoursAgo)
        assertEquals(1f, taskHealth(oneRun(30), 24 * hour, now, enabled = true)!!, 0.001f)
        assertEquals(0f, taskHealth(oneRun(40), 24 * hour, now, enabled = true)!!, 0f)
    }

    @Test
    fun oldGapsDoNotCount() {
        val oldAndNew = runs(200, 199) + runs(23, 0)
        assertEquals(1f, taskHealth(oldAndNew, interval, now, enabled = true)!!, 0.001f)
    }

    @Test
    fun recordsWithoutAnImportantFieldAreSkipped() {
        assertNull(readBlockEvent(JSONObject("""{"displayName":"x","eventType":"block"}""")))
        assertNull(readTaskRun(JSONObject("""{"taskId":"x","success":true}""")))
    }

    @Test
    fun recordsWithoutALessImportantFieldAreKept() {
        val event = readBlockEvent(JSONObject("""{"profileId":"1","eventType":"block","timestamp":5}"""))
        assertNotNull(event)
        assertEquals("", event!!.displayName)
        assertEquals(GRINDR_PACKAGE_NAME, event.packageName)

        val run = readTaskRun(JSONObject("""{"taskId":"x","success":false,"error":null,"timestamp":5}"""))
        assertNotNull(run)
        assertNull(run!!.error)
        assertEquals(GRINDR_PACKAGE_NAME, run.packageName)
    }

    @Test
    fun aCallWithoutAnswerIsExplained() {
        val stored = "Cascade fetch failed: Cascade call got no answer (network error, or the server line dropped it)"
        assertEquals(
            "No connection to Grindr. Background data may be restricted for Grindr.",
            TaskErrorExplainer.explain(stored)
        )
    }

    @Test
    fun onlyClonesGetALabel() {
        assertNull(cloneLabel(null))
        assertNull(cloneLabel(GRINDR_PACKAGE_NAME))
        assertEquals("Clone One", cloneLabel("com.grindrapp.android.one"))
    }
}
