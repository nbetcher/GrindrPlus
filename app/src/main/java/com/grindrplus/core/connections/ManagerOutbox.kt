package com.grindrplus.core.connections

import com.grindrplus.core.ConfigPatch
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
        val packageName: String,
        /** When it happened (not when it reached the manager). */
        val occurredAt: Long = System.currentTimeMillis()
    ) : OutboxMessage(true)

    data class TaskRun(
        val taskId: String,
        val success: Boolean,
        val error: String?,
        val durationMs: Long,
        /** When it happened (not when it reached the manager). */
        val occurredAt: Long = System.currentTimeMillis()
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

    /**
     * Settings changes as a [ConfigPatch] JSON array. Pending patches are merged into one
     * (same key: the newest value wins).
     */
    data class SettingsPatch(val patch: String) : OutboxMessage(false)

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
 * - Durable messages are stored as JSON lines in [durableFile]. The file is read by [load]
 *   (called on the link's worker, never on Grindr's main thread); [add] works before that.
 * - Settings patches are merged: a new one is folded into any pending one.
 * - Log lines are capped at [maxLogLines]; the oldest are dropped first.
 * - Durable messages are capped: above [maxDurable] the oldest task results go first; block
 *   alerts and notifications are only dropped above [hardMaxDurable].
 */
class ManagerOutbox(
    private val durableFile: File,
    private val maxLogLines: Int = 500,
    private val maxDurable: Int = 500,
    private val hardMaxDurable: Int = 2000
) {
    private class Entry(val message: OutboxMessage)

    private val lock = Any()
    private val drainLock = Any()
    private val queue = ArrayList<Entry>()
    private var droppableCount = 0
    private var durableCount = 0
    private var loaded = false
    private var fileNeedsRewrite = false

    /**
     * Reads the durable messages saved by earlier sessions and puts them ahead of anything
     * added since. Runs once; later calls do nothing.
     */
    fun load() {
        if (synchronized(lock) { loaded }) return

        val saved = readDurable()

        synchronized(lock) {
            if (loaded) return
            val addedBeforeLoad = queue.toList()
            queue.clear()
            saved.forEach { queue.add(Entry(it)) }
            queue.addAll(addedBeforeLoad)
            durableCount = queue.count { it.message.durable }
            loaded = true

            trimDurable()
            // Durable messages added before the load were only kept in memory.
            if (fileNeedsRewrite || addedBeforeLoad.any { it.message.durable }) {
                rewriteDurable()
            }
        }
    }

    fun add(message: OutboxMessage) {
        synchronized(lock) {
            when {
                message is OutboxMessage.SettingsPatch -> {
                    val pending = queue.indexOfLast { it.message is OutboxMessage.SettingsPatch }
                    val merged = if (pending >= 0) {
                        val older = queue[pending].message as OutboxMessage.SettingsPatch
                        mergePatches(older, message)
                    } else {
                        null
                    }
                    if (merged != null) {
                        queue.removeAt(pending)
                        queue.add(Entry(merged))
                    } else {
                        queue.add(Entry(message))
                    }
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
                    if (message.durable) {
                        durableCount++
                        val trimmed = trimDurable()
                        if (loaded) {
                            if (trimmed || fileNeedsRewrite) rewriteDurable() else appendDurable(message)
                        }
                    }
                }
            }
        }
    }

    /**
     * Sends pending messages in order. Stops at the first message [send] returns `false` for
     * (or throws on), keeping that message and everything after it. The saved file is
     * rewritten once at the end (and every [REWRITE_EVERY] durable messages on long drains).
     */
    fun drainTo(send: (OutboxMessage) -> Boolean) {
        synchronized(drainLock) {
            var removedDurable = 0
            try {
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
                            if (head.message.durable) {
                                durableCount--
                                removedDurable++
                                if (removedDurable % REWRITE_EVERY == 0) rewriteDurable()
                            }
                        }
                    }
                }
            } finally {
                if (removedDurable % REWRITE_EVERY != 0) {
                    synchronized(lock) { rewriteDurable() }
                }
            }
        }
    }

    fun pendingCount(): Int = synchronized(lock) { queue.size }

    fun hasPending(predicate: (OutboxMessage) -> Boolean): Boolean =
        synchronized(lock) { queue.any { predicate(it.message) } }

    private fun mergePatches(
        older: OutboxMessage.SettingsPatch,
        newer: OutboxMessage.SettingsPatch
    ): OutboxMessage.SettingsPatch? = try {
        OutboxMessage.SettingsPatch(
            ConfigPatch.merge(JSONArray(older.patch), JSONArray(newer.patch)).toString()
        )
    } catch (_: Exception) {
        null // Unreadable: keep both as they are.
    }

    /**
     * Keeps the durable part within its caps. Lock held. Returns `true` if anything was dropped.
     */
    private fun trimDurable(): Boolean {
        var dropped = false
        while (durableCount > maxDurable) {
            val oldestTaskRun = queue.indexOfFirst { it.message is OutboxMessage.TaskRun }
            if (oldestTaskRun < 0) break
            queue.removeAt(oldestTaskRun)
            durableCount--
            dropped = true
        }
        while (durableCount > hardMaxDurable) {
            val oldest = queue.indexOfFirst { it.message.durable }
            if (oldest < 0) break
            queue.removeAt(oldest)
            durableCount--
            dropped = true
        }
        return dropped
    }

    private fun readDurable(): List<OutboxMessage> {
        val lines = try {
            if (durableFile.exists()) durableFile.readLines() else return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }

        return lines.mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            try {
                decode(JSONObject(line))
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun appendDurable(message: OutboxMessage) {
        try {
            durableFile.parentFile?.mkdirs()
            durableFile.appendText(encode(message).toString() + "\n")
        } catch (_: Exception) {
            // Still delivered from memory while this process lives; the next rewrite catches up.
            fileNeedsRewrite = true
        }
    }

    /** Lock held. Before [load] the file still holds the earlier sessions' messages: left alone. */
    private fun rewriteDurable() {
        if (!loaded) return
        try {
            val text = queue
                .filter { it.message.durable }
                .joinToString(separator = "") { encode(it.message).toString() + "\n" }
            writeFileAtomically(durableFile, text)
            fileNeedsRewrite = false
        } catch (_: Exception) {
            fileNeedsRewrite = true
        }
    }

    private fun encode(message: OutboxMessage): JSONObject = when (message) {
        is OutboxMessage.BlockEvent -> JSONObject()
            .put("type", "block_event")
            .put("profileId", message.profileId)
            .put("displayName", message.displayName)
            .put("isBlock", message.isBlock)
            .put("packageName", message.packageName)
            .put("occurredAt", message.occurredAt)

        is OutboxMessage.TaskRun -> JSONObject()
            .put("type", "task_run")
            .put("taskId", message.taskId)
            .put("success", message.success)
            .put("error", message.error ?: JSONObject.NULL)
            .put("durationMs", message.durationMs)
            .put("occurredAt", message.occurredAt)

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
            packageName = json.getString("packageName"),
            // Saved by an older version without a time: the best we have is now.
            occurredAt = json.optLong("occurredAt", System.currentTimeMillis())
        )

        "task_run" -> OutboxMessage.TaskRun(
            taskId = json.getString("taskId"),
            success = json.getBoolean("success"),
            error = if (json.isNull("error")) null else json.getString("error"),
            durationMs = json.getLong("durationMs"),
            occurredAt = json.optLong("occurredAt", System.currentTimeMillis())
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

    private companion object {
        const val REWRITE_EVERY = 100
    }
}
