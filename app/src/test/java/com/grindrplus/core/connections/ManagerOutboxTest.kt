package com.grindrplus.core.connections

import com.grindrplus.core.ConfigPatch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ManagerOutboxTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun outboxFile(): File = File(temp.root, "grindrplus_outbox.jsonl")

    private fun loadedOutbox(file: File = outboxFile(), maxDurable: Int = 500, hardMaxDurable: Int = 2000) =
        ManagerOutbox(file, maxDurable = maxDurable, hardMaxDurable = hardMaxDurable).apply { load() }

    private fun drainAll(outbox: ManagerOutbox): List<OutboxMessage> {
        val sent = mutableListOf<OutboxMessage>()
        outbox.drainTo { sent += it; true }
        return sent
    }

    @Test
    fun outbox_durableMessagesSurviveReloadAndKeepOrder() {
        val file = outboxFile()
        val a = OutboxMessage.BlockEvent("123", "A", true, "com.grindrapp.android", occurredAt = 1000L)
        val b = OutboxMessage.TaskRun("Always Online", false, "boom", 42L, occurredAt = 2000L)
        val c = OutboxMessage.LogLine("I", "module", "hello", null)

        loadedOutbox(file).apply {
            add(a)
            add(b)
            add(c)
        }

        val reloaded = loadedOutbox(file)
        // Equal includes the time the event happened, read back from the file.
        assertEquals(listOf<OutboxMessage>(a, b), drainAll(reloaded))
        assertEquals(0, reloaded.pendingCount())
        assertEquals(0, loadedOutbox(file).pendingCount())
    }

    @Test
    fun outbox_addBeforeLoadIsKeptAfterSavedOnes() {
        val file = outboxFile()
        val saved = OutboxMessage.BlockEvent("1", "One", true, "pkg", occurredAt = 1L)
        loadedOutbox(file).add(saved)

        val outbox = ManagerOutbox(file)
        val early = OutboxMessage.BlockEvent("2", "Two", true, "pkg", occurredAt = 2L)
        outbox.add(early) // before load: no file read on the caller's thread
        outbox.load()

        assertEquals(listOf<OutboxMessage>(saved, early), drainAll(outbox))
        // ... and both were written once loaded, so nothing is lost or duplicated.
        val again = loadedOutbox(file)
        assertEquals(0, again.pendingCount())
    }

    @Test
    fun outbox_earlyMessagesArePersistedByLoad() {
        val file = outboxFile()
        val outbox = ManagerOutbox(file)
        val early = OutboxMessage.TaskRun("t", true, null, 1L, occurredAt = 5L)
        outbox.add(early)
        outbox.load()

        assertEquals(listOf<OutboxMessage>(early), drainAll(loadedOutbox(file)))
    }

    @Test
    fun outbox_failedSendKeepsMessageAndRest() {
        val outbox = loadedOutbox()
        val first = OutboxMessage.BlockEvent("1", "One", true, "pkg")
        val second = OutboxMessage.BlockEvent("2", "Two", false, "pkg")
        val third = OutboxMessage.RawLog("three")
        outbox.add(first)
        outbox.add(second)
        outbox.add(third)

        var calls = 0
        val sent = mutableListOf<OutboxMessage>()
        outbox.drainTo { message ->
            calls++
            if (calls == 2) {
                false
            } else {
                sent += message
                true
            }
        }

        assertEquals(listOf<OutboxMessage>(first), sent)
        assertEquals(2, outbox.pendingCount())
        // The file was rewritten at the end of the drain: only the undelivered one is left.
        assertEquals(listOf<OutboxMessage>(second), drainAll(loadedOutbox()))
        assertEquals(listOf<OutboxMessage>(second, third), drainAll(outbox))
    }

    @Test
    fun outbox_settingsPatchesMergeNewestWins() {
        val outbox = loadedOutbox()
        outbox.add(OutboxMessage.SettingsPatch(JSONArray().put(ConfigPatch.set(listOf("x"), 1)).toString()))
        outbox.add(OutboxMessage.SettingsPatch(JSONArray().put(ConfigPatch.set(listOf("y"), 1)).toString()))
        outbox.add(OutboxMessage.SettingsPatch(JSONArray().put(ConfigPatch.set(listOf("x"), 2)).toString()))

        val sent = drainAll(outbox)
        assertEquals(1, sent.size)
        val target = JSONObject()
        ConfigPatch.apply(target, JSONArray((sent.single() as OutboxMessage.SettingsPatch).patch))
        assertEquals(2, target.getInt("x"))
        assertEquals(1, target.getInt("y"))
    }

    @Test
    fun outbox_dropsOldestLogLinesNeverAlerts() {
        val outbox = ManagerOutbox(outboxFile(), maxLogLines = 3).apply { load() }
        val lines = (1..5).map { OutboxMessage.LogLine("I", "module", "line $it", null) }
        lines.forEach { outbox.add(it) }
        val alert = OutboxMessage.BlockEvent("9", "Nine", true, "pkg")
        outbox.add(alert)

        val sent = drainAll(outbox)
        assertEquals(lines.takeLast(3) + alert, sent)
    }

    @Test
    fun outbox_capDropsOldestTaskResultsFirst() {
        val outbox = loadedOutbox(maxDurable = 3, hardMaxDurable = 10)
        val alert = OutboxMessage.BlockEvent("1", "One", true, "pkg", occurredAt = 1L)
        val runs = (1..4).map { OutboxMessage.TaskRun("t", true, null, it.toLong(), occurredAt = it.toLong()) }
        outbox.add(alert)
        runs.forEach { outbox.add(it) }

        val sent = drainAll(outbox)
        assertEquals(listOf<OutboxMessage>(alert) + runs.takeLast(2), sent)
    }

    @Test
    fun outbox_alertsOnlyDroppedAboveHardCap() {
        val outbox = loadedOutbox(maxDurable = 2, hardMaxDurable = 3)
        val alerts = (1..5).map { OutboxMessage.BlockEvent("$it", "N", true, "pkg", occurredAt = it.toLong()) }
        alerts.forEach { outbox.add(it) }

        val sent = drainAll(outbox)
        assertEquals(alerts.takeLast(3), sent)
        assertTrue(sent.all { it is OutboxMessage.BlockEvent })
    }
}
