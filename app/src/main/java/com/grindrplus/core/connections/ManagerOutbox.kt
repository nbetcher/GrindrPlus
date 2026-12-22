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
     * (same key: the newest value wins). Defaults that are only filled in ("if absent") are not
     * written to disk: every start makes them again.
     */
    data class SettingsPatch(val patch: String) : OutboxMessage(true)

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

/** What became of a message handed to [ManagerOutbox.drain]. */
enum class Delivery {
    /** Delivered, or refused for good: forget it. */
    DONE,
    /** The manager can't store it right now: keep it, go on with the others, try again later. */
    KEEP,
    /** The link is gone: keep it and everything after it. */
    STOP
}

/**
 * One ordered queue of messages for the manager.
 *
 * - Durable messages are stored as JSON lines in [durableFile]. The file is read by [load]
 *   (called on the link's worker) or [pendingSettings], whichever comes first; [add] works before that.
 * - Settings patches are merged: a new one is folded into any pending one. On disk each change is
 *   one appended line; the lines are in order, so [load] merges them the same way.
 * - Log lines are capped at [maxLogLines]; the oldest are dropped first.
 * - Durable messages are capped: above [maxDurable] the oldest task results go first; block
 *   alerts and notifications are only dropped above [hardMaxDurable]. Settings are never dropped.
 *
 * Nothing in here may use [com.grindrplus.core.Logger] or [com.grindrplus.core.Config]: settings are
 * added while Config holds its lock.
 */
class ManagerOutbox(
    private val durableFile: File,
    private val maxLogLines: Int = 500,
    private val maxDurable: Int = 500,
    private val hardMaxDurable: Int = 2000,
    // Monotonic: only used for the wait before a kept message is tried again.
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private class Entry(val message: OutboxMessage) {
        /** Not tried again before this time ([clock]); null when it wasn't kept. */
        var retryAt: Long? = null
    }

    // Lock order: drainLock -> fileLock -> lock. Log lines only take [lock], so logging on
    // Grindr's main thread never waits for a file.
    private val drainLock = Any()
    private val fileLock = Any()
    private val lock = Any()
    private val queue = ArrayList<Entry>() // lock
    private var droppableCount = 0 // lock
    private var durableCount = 0 // lock; without settings patches
    private var loaded = false // written under both fileLock and lock
    private var fileNeedsRewrite = false // fileLock

    /**
     * Reads the durable messages saved by earlier sessions and puts them ahead of anything
     * added since. Runs once; later calls do nothing. When the file can't be read right now it
     * is left alone, and the next call tries again.
     */
    fun load() {
        if (synchronized(lock) { loaded }) return

        synchronized(fileLock) {
            if (synchronized(lock) { loaded }) return
            val saved = readDurable() ?: return

            val addedDurable = synchronized(lock) {
                val addedBeforeLoad = queue.toList()
                queue.clear()
                saved.map { Entry(it) }.plus(addedBeforeLoad).forEach { entry ->
                    val message = entry.message
                    if (message is OutboxMessage.SettingsPatch) enqueuePatch(message) else queue.add(entry)
                }
                durableCount = queue.count { it.message.isCounted }
                loaded = true

                trimDurable() || addedBeforeLoad.any { it.message.durable }
            }
            // Durable messages added before the load were only kept in memory. Several settings
            // lines become one, so the file doesn't keep growing while the manager is away.
            if (fileNeedsRewrite || addedDurable ||
                saved.count { it is OutboxMessage.SettingsPatch } > 1
            ) {
                rewriteDurable()
            }
        }
    }

    fun add(message: OutboxMessage) {
        if (message.droppable) {
            synchronized(lock) {
                queue.add(Entry(message))
                droppableCount++
                while (droppableCount > maxLogLines) {
                    val oldest = queue.indexOfFirst { it.message.droppable }
                    if (oldest < 0) break
                    queue.removeAt(oldest)
                    droppableCount--
                }
            }
            return
        }

        // Held around both steps, so a rewrite can't slip in between and save the message twice.
        synchronized(fileLock) {
            val trimmed = synchronized(lock) {
                if (message is OutboxMessage.SettingsPatch) {
                    enqueuePatch(message)
                    false
                } else {
                    queue.add(Entry(message))
                    durableCount++
                    trimDurable()
                }
            }
            val line = encodeLine(message) ?: return
            if (!synchronized(lock) { loaded }) return // [load] saves it
            if (trimmed || fileNeedsRewrite) rewriteDurable() else appendDurable(line)
        }
    }

    /** All settings changes not delivered yet, oldest first (reads the saved ones if needed). */
    fun pendingSettings(): JSONArray {
        load()
        val patches = synchronized(lock) {
            queue.mapNotNull { (it.message as? OutboxMessage.SettingsPatch)?.patch }
        }
        return patches.fold(JSONArray()) { all, patch ->
            try {
                ConfigPatch.merge(all, JSONArray(patch))
            } catch (_: Exception) {
                all
            }
        }
    }

    /**
     * Sends pending messages in order. [Delivery.STOP] (or a [send] that throws) ends the round,
     * keeping that message and everything after it; a [Delivery.KEEP] message is skipped for
     * [KEEP_RETRY_MS] while the others go on. The saved file is rewritten at the end (and every
     * [REWRITE_EVERY] durable messages on long drains). Returns `true` when kept messages are
     * waiting to be tried again.
     */
    fun drain(send: (OutboxMessage) -> Delivery): Boolean {
        synchronized(drainLock) {
            load() // Only does something when the file couldn't be read before.
            var removedDurable = 0
            try {
                while (true) {
                    val now = clock()
                    val next = synchronized(lock) {
                        queue.firstOrNull { entry -> entry.retryAt?.let { now >= it } ?: true }
                    } ?: break

                    val delivery = try {
                        send(next.message)
                    } catch (_: Exception) {
                        Delivery.STOP
                    }
                    if (delivery == Delivery.STOP) break
                    if (delivery == Delivery.KEEP) {
                        synchronized(lock) { next.retryAt = clock() + KEEP_RETRY_MS }
                        continue
                    }

                    val removed = synchronized(lock) {
                        // It may already be gone (merged or dropped while it was being sent).
                        val index = queue.indexOfFirst { it === next }
                        if (index >= 0) {
                            queue.removeAt(index)
                            if (next.message.droppable) droppableCount--
                            if (next.message.isCounted) durableCount--
                        }
                        index >= 0
                    }
                    if (removed && next.message.durable) {
                        removedDurable++
                        // A delivered setting leaves the file at once: sent again after a kill, it
                        // could undo a newer change made in the manager.
                        if (next.message is OutboxMessage.SettingsPatch || removedDurable >= REWRITE_EVERY) {
                            synchronized(fileLock) { rewriteDurable() }
                            removedDurable = 0
                        }
                    }
                }
            } finally {
                if (removedDurable > 0) synchronized(fileLock) { rewriteDurable() }
            }
        }
        return synchronized(lock) { queue.any { it.retryAt != null } }
    }

    /** [drain] for callers that only know delivered (`true`) or stop here (`false`). */
    fun drainTo(send: (OutboxMessage) -> Boolean) {
        drain { if (send(it)) Delivery.DONE else Delivery.STOP }
    }

    fun pendingCount(): Int = synchronized(lock) { queue.size }

    fun hasPending(predicate: (OutboxMessage) -> Boolean): Boolean =
        synchronized(lock) { queue.any { predicate(it.message) } }

    /** Counts towards the caps. */
    private val OutboxMessage.isCounted: Boolean
        get() = durable && this !is OutboxMessage.SettingsPatch

    /** Lock held. Folds [message] into the pending patch, which moves to the end of the queue. */
    private fun enqueuePatch(message: OutboxMessage.SettingsPatch) {
        val pending = queue.indexOfLast { it.message is OutboxMessage.SettingsPatch }
        val merged = if (pending >= 0) {
            mergePatches(queue[pending].message as OutboxMessage.SettingsPatch, message)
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
            val oldest = queue.indexOfFirst { it.message.isCounted }
            if (oldest < 0) break
            queue.removeAt(oldest)
            durableCount--
            dropped = true
        }
        return dropped
    }

    /** fileLock held. The saved messages, or `null` when the file can't be read right now. */
    private fun readDurable(): List<OutboxMessage>? {
        val text = try {
            if (durableFile.exists()) durableFile.readText() else return emptyList()
        } catch (_: Exception) {
            return null
        }
        // A last line without its line break was cut off: don't let the next one stick to it.
        if (text.isNotEmpty() && !text.endsWith("\n")) fileNeedsRewrite = true

        return text.lines().mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val message = try {
                decode(JSONObject(line))
            } catch (_: Exception) {
                null
            }
            if (message == null) fileNeedsRewrite = true
            message
        }
    }

    /** fileLock held. */
    private fun appendDurable(line: String) {
        try {
            durableFile.parentFile?.mkdirs()
            durableFile.appendText(line + "\n")
        } catch (_: Exception) {
            // Still delivered from memory while this process lives; the next rewrite catches up.
            fileNeedsRewrite = true
        }
    }

    /**
     * fileLock held, lock not: the file is written without making log lines wait. Before [load]
     * the file still holds the earlier sessions' messages: left alone.
     */
    private fun rewriteDurable() {
        val messages = synchronized(lock) {
            if (!loaded) return
            queue.map { it.message }
        }
        try {
            val text = messages.mapNotNull { encodeLine(it) }.joinToString(separator = "") { it + "\n" }
            writeFileAtomically(durableFile, text)
            fileNeedsRewrite = false
        } catch (_: Exception) {
            fileNeedsRewrite = true
        }
    }

    /** The line saved for [message], or `null` when nothing of it belongs on disk. */
    private fun encodeLine(message: OutboxMessage): String? = when {
        !message.durable -> null
        message is OutboxMessage.SettingsPatch -> userChanges(message)?.let { changes ->
            JSONObject().put("type", "settings_patch").put("patch", changes.toString()).toString()
        }
        else -> encode(message).toString()
    }

    /** The real changes in [message], without defaults that are only filled in; `null` when none. */
    private fun userChanges(message: OutboxMessage.SettingsPatch): JSONArray? {
        val all = try {
            JSONArray(message.patch)
        } catch (_: Exception) {
            return null
        }
        val changes = JSONArray()
        for (i in 0 until all.length()) {
            val op = all.optJSONObject(i) ?: continue
            if (!op.optBoolean("ifAbsent", false)) changes.put(op)
        }
        return changes.takeIf { it.length() > 0 }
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

        "settings_patch" -> OutboxMessage.SettingsPatch(JSONArray(json.getString("patch")).toString())

        "forced_location_delete" -> OutboxMessage.ForcedLocationDelete(json.getString("packageName"))

        else -> null
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { getString(it) }
    }

    companion object {
        /** Few, so not many messages go out twice when Grindr is killed while sending. */
        private const val REWRITE_EVERY = 10
        /** How long a message the manager couldn't store waits before the next try. */
        const val KEEP_RETRY_MS = 60_000L
    }
}
