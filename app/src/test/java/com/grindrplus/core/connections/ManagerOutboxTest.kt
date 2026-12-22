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

    private fun change(name: String, value: Any) =
        OutboxMessage.SettingsPatch(JSONArray().put(ConfigPatch.set(listOf(name), value)).toString())

    private fun default(name: String, value: Any) =
        OutboxMessage.SettingsPatch(JSONArray().put(ConfigPatch.set(listOf(name), value, ifAbsent = true)).toString())

    private fun applied(outbox: ManagerOutbox): JSONObject =
        JSONObject().also { ConfigPatch.apply(it, outbox.pendingSettings()) }

    @Test
    fun outbox_settingsChangesSurviveGrindrClosing() {
        val file = outboxFile()
        loadedOutbox(file).apply {
            add(change("x", 1))
            add(change("y", 1))
            add(change("x", 2))
        }

        // Not loaded by hand: asking for the pending settings is enough.
        val restarted = ManagerOutbox(file)
        assertEquals(2, applied(restarted).getInt("x"))
        assertEquals(1, applied(restarted).getInt("y"))
        assertEquals(1, restarted.pendingCount())

        // Newer changes still win over the ones from before.
        restarted.add(change("x", 3))
        assertEquals(3, applied(ManagerOutbox(file)).getInt("x"))
    }

    @Test
    fun outbox_deliveredSettingsAreGoneAtOnce() {
        val file = outboxFile()
        val outbox = loadedOutbox(file)
        outbox.add(change("x", 1))
        outbox.add(OutboxMessage.RawLog("later"))

        var fileWhileSendingTheLog: String? = null
        outbox.drainTo { message ->
            if (message is OutboxMessage.RawLog) fileWhileSendingTheLog = file.readText()
            true
        }

        // Before the rest was sent: a kill right then can't send the old value again.
        assertEquals("", fileWhileSendingTheLog)
        assertEquals(0, ManagerOutbox(file).pendingSettings().length())
    }

    @Test
    fun outbox_filledInDefaultsAreNotSaved() {
        val file = outboxFile()
        val outbox = loadedOutbox(file)
        outbox.add(default("x", 1))
        assertEquals(1, outbox.pendingCount())
        assertEquals(false, file.exists() && file.readText().isNotEmpty())

        outbox.add(change("y", 2))
        val restored = applied(ManagerOutbox(file))
        assertEquals(false, restored.has("x"))
        assertEquals(2, restored.getInt("y"))
    }

    @Test
    fun outbox_settingsAreNeverDroppedByTheCaps() {
        val outbox = loadedOutbox(maxDurable = 1, hardMaxDurable = 2)
        outbox.add(change("x", 1))
        (1..5).forEach { outbox.add(OutboxMessage.BlockEvent("$it", "N", true, "pkg", occurredAt = it.toLong())) }

        val sent = drainAll(outbox)
        assertEquals(2, sent.count { it is OutboxMessage.BlockEvent })
        assertEquals(1, sent.count { it is OutboxMessage.SettingsPatch })
    }

    @Test
    fun outbox_cutOffLineDoesNotSwallowTheNextOne() {
        val file = outboxFile()
        loadedOutbox(file).add(change("x", 1))
        file.appendText("{\"type\":\"settings_pa")

        loadedOutbox(file).add(change("y", 2))

        val restored = applied(ManagerOutbox(file))
        assertEquals(1, restored.getInt("x"))
        assertEquals(2, restored.getInt("y"))
    }

    @Test
    fun outbox_keptMessageLetsOthersPassAndIsTriedLater() {
        val file = outboxFile()
        var now = -5_000L // The monotonic clock can start anywhere.
        val outbox = ManagerOutbox(file, clock = { now }).apply { load() }
        val alert = OutboxMessage.BlockEvent("1", "One", true, "pkg", occurredAt = 1L)
        val run = OutboxMessage.TaskRun("t", true, null, 1L, occurredAt = 2L)
        outbox.add(alert)
        outbox.add(run)

        val tried = mutableListOf<OutboxMessage>()
        val storageFull: (OutboxMessage) -> Delivery = {
            tried += it
            if (it is OutboxMessage.BlockEvent) Delivery.KEEP else Delivery.DONE
        }
        assertTrue(outbox.drain(storageFull))
        assertEquals(listOf<OutboxMessage>(alert, run), tried)

        // Not again before its time, and still safe on disk.
        now += ManagerOutbox.KEEP_RETRY_MS - 1
        assertTrue(outbox.drain(storageFull))
        assertEquals(2, tried.size)
        assertEquals(listOf<OutboxMessage>(alert), drainAll(loadedOutbox(file.copyTo(File(temp.root, "copy.jsonl")))))

        now += 1
        assertEquals(false, outbox.drain { tried += it; Delivery.DONE })
        assertEquals(listOf<OutboxMessage>(alert, run, alert), tried)
        assertEquals(0, loadedOutbox(file).pendingCount())
    }
}
