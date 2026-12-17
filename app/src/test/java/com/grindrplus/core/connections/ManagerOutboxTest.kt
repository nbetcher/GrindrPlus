package com.grindrplus.core.connections

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ManagerOutboxTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun outboxFile(): File = File(temp.root, "grindrplus_outbox.jsonl")

    private fun drainAll(outbox: ManagerOutbox): List<OutboxMessage> {
        val sent = mutableListOf<OutboxMessage>()
        outbox.drainTo { sent += it; true }
        return sent
    }

    @Test
    fun outbox_durableMessagesSurviveReloadAndKeepOrder() {
        val file = outboxFile()
        val a = OutboxMessage.BlockEvent("123", "A", true, "com.grindrapp.android")
        val b = OutboxMessage.TaskRun("Always Online", false, "boom", 42L)
        val c = OutboxMessage.LogLine("I", "module", "hello", null)

        ManagerOutbox(file).apply {
            add(a)
            add(b)
            add(c)
        }

        val reloaded = ManagerOutbox(file)
        assertEquals(listOf<OutboxMessage>(a, b), drainAll(reloaded))
        assertEquals(0, reloaded.pendingCount())
        assertEquals(0, ManagerOutbox(file).pendingCount())
    }

    @Test
    fun outbox_failedSendKeepsMessageAndRest() {
        val outbox = ManagerOutbox(outboxFile())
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
        assertEquals(listOf<OutboxMessage>(second, third), drainAll(outbox))
    }

    @Test
    fun outbox_settingsSavesMerge() {
        val outbox = ManagerOutbox(outboxFile())
        outbox.add(OutboxMessage.SettingsSave("1"))
        outbox.add(OutboxMessage.SettingsSave("2"))

        val sent = drainAll(outbox)
        assertEquals(1, sent.size)
        assertEquals("2", (sent.single() as OutboxMessage.SettingsSave).json)
    }

    @Test
    fun outbox_dropsOldestLogLinesNeverAlerts() {
        val outbox = ManagerOutbox(outboxFile(), maxLogLines = 3)
        val lines = (1..5).map { OutboxMessage.LogLine("I", "module", "line $it", null) }
        lines.forEach { outbox.add(it) }
        val alert = OutboxMessage.BlockEvent("9", "Nine", true, "pkg")
        outbox.add(alert)

        val sent = drainAll(outbox)
        assertEquals(lines.takeLast(3) + alert, sent)
    }
}
