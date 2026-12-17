package com.grindrplus.core.connections

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything the module sends to the manager. Durable messages are written to disk
 * and survive Grindr being closed; the rest live in memory only.
 */
sealed class OutboxMessage(val durable: Boolean) {
    data class BlockEvent(
        val profileId: String,
        val displayName: String,
        val isBlock: Boolean,
        val packageName: String
    ) : OutboxMessage(true)

    data class TaskRun(
        val taskId: String,
        val success: Boolean,
        val error: String?,
        val durationMs: Long
    ) : OutboxMessage(true)

    data class Notification(
        val title: String,
        val message: String,
        val notificationId: Int,
        val channelId: String,
        val channelName: String,
        val channelDescription: String,
        val actionLabels: List<String> = emptyList(),
        val actionIntents: List<String> = emptyList(),
        val actionData: List<String> = emptyList()
    ) : OutboxMessage(true)

    /** Removes the manager's forced location for [packageName]. */
    data class ForcedLocationDelete(val packageName: String) : OutboxMessage(true)

    /** Only the newest pending copy is ever sent. */
    data class SettingsSave(val json: String) : OutboxMessage(false)

    data class LogLine(
        val level: String,
        val source: String,
        val message: String,
        val hookName: String?
    ) : OutboxMessage(false)

    data class RawLog(val content: String) : OutboxMessage(false)

    internal val droppable: Boolean
        get() = this is LogLine || this is RawLog
}

/**
 * One ordered queue of messages for the manager.
 *
 * - Durable messages are stored as JSON lines in [durableFile] and reloaded on creation.
 * - Settings saves are merged: a new one replaces any pending one.
 * - Log lines are capped at [maxLogLines]; the oldest are dropped first. Nothing else is dropped.
 */
class ManagerOutbox(
    private val durableFile: File,
    private val maxLogLines: Int = 500
) {
    private class Entry(val message: OutboxMessage)

    private val lock = Any()
    private val drainLock = Any()
    private val queue = ArrayList<Entry>()
    private var droppableCount = 0

    init {
        loadDurable()
    }

    fun add(message: OutboxMessage) {
        synchronized(lock) {
            when {
                message is OutboxMessage.SettingsSave -> {
                    queue.removeAll { it.message is OutboxMessage.SettingsSave }
                    queue.add(Entry(message))
                }

                message.droppable -> {
                    queue.add(Entry(message))
                    droppableCount++
                    while (droppableCount > maxLogLines) {
                        val oldest = queue.indexOfFirst { it.message.droppable }
                        if (oldest < 0) break
                        queue.removeAt(oldest)
                        droppableCount--
                    }
                }

                else -> {
                    queue.add(Entry(message))
                    if (message.durable) appendDurable(message)
                }
            }
        }
    }

    /**
     * Sends pending messages in order. Stops at the first message [send] returns `false` for
     * (or throws on), keeping that message and everything after it.
     */
    fun drainTo(send: (OutboxMessage) -> Boolean) {
        synchronized(drainLock) {
            while (true) {
                val head = synchronized(lock) { queue.firstOrNull() } ?: return

                val delivered = try {
                    send(head.message)
                } catch (_: Exception) {
                    false
                }
                if (!delivered) return

                synchronized(lock) {
                    // The head may already be gone (merged or dropped while it was being sent).
                    val index = queue.indexOfFirst { it === head }
                    if (index >= 0) {
                        queue.removeAt(index)
                        if (head.message.droppable) droppableCount--
                    }
                    if (head.message.durable) rewriteDurable()
                }
            }
        }
    }

    fun pendingCount(): Int = synchronized(lock) { queue.size }

    fun hasPending(predicate: (OutboxMessage) -> Boolean): Boolean =
        synchronized(lock) { queue.any { predicate(it.message) } }

    private fun loadDurable() {
        val lines = try {
            if (durableFile.exists()) durableFile.readLines() else return
        } catch (_: Exception) {
            return
        }

        synchronized(lock) {
            for (line in lines) {
                if (line.isBlank()) continue
                val message = try {
                    decode(JSONObject(line))
                } catch (_: Exception) {
                    null
                } ?: continue
                queue.add(Entry(message))
            }
        }
    }

    private fun appendDurable(message: OutboxMessage) {
        try {
            durableFile.parentFile?.mkdirs()
            durableFile.appendText(encode(message).toString() + "\n")
        } catch (_: Exception) {
            // Still delivered from memory while this process lives.
        }
    }

    private fun rewriteDurable() {
        try {
            val text = queue
                .filter { it.message.durable }
                .joinToString(separator = "") { encode(it.message).toString() + "\n" }
            writeFileAtomically(durableFile, text)
        } catch (_: Exception) {
            // The next successful rewrite catches up.
        }
    }

    private fun encode(message: OutboxMessage): JSONObject = when (message) {
        is OutboxMessage.BlockEvent -> JSONObject()
            .put("type", "block_event")
            .put("profileId", message.profileId)
            .put("displayName", message.displayName)
            .put("isBlock", message.isBlock)
            .put("packageName", message.packageName)

        is OutboxMessage.TaskRun -> JSONObject()
            .put("type", "task_run")
            .put("taskId", message.taskId)
            .put("success", message.success)
            .put("error", message.error ?: JSONObject.NULL)
            .put("durationMs", message.durationMs)

        is OutboxMessage.Notification -> JSONObject()
            .put("type", "notification")
            .put("title", message.title)
            .put("message", message.message)
            .put("notificationId", message.notificationId)
            .put("channelId", message.channelId)
            .put("channelName", message.channelName)
            .put("channelDescription", message.channelDescription)
            .put("actionLabels", JSONArray(message.actionLabels))
            .put("actionIntents", JSONArray(message.actionIntents))
            .put("actionData", JSONArray(message.actionData))

        is OutboxMessage.ForcedLocationDelete -> JSONObject()
            .put("type", "forced_location_delete")
            .put("packageName", message.packageName)

        else -> throw IllegalArgumentException("Not a durable message: ${message::class.java.simpleName}")
    }

    private fun decode(json: JSONObject): OutboxMessage? = when (json.optString("type")) {
        "block_event" -> OutboxMessage.BlockEvent(
            profileId = json.getString("profileId"),
            displayName = json.getString("displayName"),
            isBlock = json.getBoolean("isBlock"),
            packageName = json.getString("packageName")
        )

        "task_run" -> OutboxMessage.TaskRun(
            taskId = json.getString("taskId"),
            success = json.getBoolean("success"),
            error = if (json.isNull("error")) null else json.getString("error"),
            durationMs = json.getLong("durationMs")
        )

        "notification" -> OutboxMessage.Notification(
            title = json.getString("title"),
            message = json.getString("message"),
            notificationId = json.getInt("notificationId"),
            channelId = json.getString("channelId"),
            channelName = json.getString("channelName"),
            channelDescription = json.getString("channelDescription"),
            actionLabels = json.optJSONArray("actionLabels").toStringList(),
            actionIntents = json.optJSONArray("actionIntents").toStringList(),
            actionData = json.optJSONArray("actionData").toStringList()
        )

        "forced_location_delete" -> OutboxMessage.ForcedLocationDelete(json.getString("packageName"))

        else -> null
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { getString(it) }
    }
}
