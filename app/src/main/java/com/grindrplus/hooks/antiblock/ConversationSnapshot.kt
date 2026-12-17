package com.grindrplus.hooks.antiblock

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Works out who the user has one-to-one chats with, from Grindr's conversation ids. */
object ConversationSnapshot {
    /** The other person in a one-to-one conversation id `"<id>:<id>"`, or null. */
    fun partnerOf(conversationId: String, myId: Long): Long? {
        val parts = conversationId.split(":")
        if (parts.size != 2) return null
        val first = parts[0].trim().toLongOrNull() ?: return null
        val second = parts[1].trim().toLongOrNull() ?: return null
        return when {
            first == second -> null
            first == myId -> second
            second == myId -> first
            else -> null
        }
    }

    /** Chat partners in one-to-one conversations. Empty when our own id isn't known yet. */
    fun partners(conversationIds: List<String>, myId: Long?): Set<Long> {
        if (myId == null) return emptySet()
        return conversationIds.mapNotNullTo(LinkedHashSet()) { partnerOf(it, myId) }
    }

    fun vanished(previous: Set<Long>, current: Set<Long>): Set<Long> = previous - current
}

/**
 * Saved state of the background check.
 * [partners]: chat partners seen last time (plus vanished ones still waiting for a lookup).
 * [alerted]: partners we already sent a "blocked" alert for.
 * [names]: last known chat names, so alerts can show a name after the chat is gone.
 */
data class Snapshot(
    val partners: Set<Long>,
    val alerted: Set<Long>,
    val names: Map<Long, String> = emptyMap(),
)

class SnapshotStore(private val file: File) {
    fun read(): Snapshot? {
        return try {
            if (!file.exists()) return null
            val json = JSONObject(file.readText())
            val names = mutableMapOf<Long, String>()
            json.optJSONObject("names")?.let { obj ->
                obj.keys().forEach { key ->
                    key.toLongOrNull()?.let { id -> names[id] = obj.optString(key) }
                }
            }
            Snapshot(
                partners = json.optJSONArray("partners").toLongSet(),
                alerted = json.optJSONArray("alerted").toLongSet(),
                names = names,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun write(s: Snapshot) {
        val json = JSONObject().apply {
            put("partners", JSONArray().apply { s.partners.forEach { put(it) } })
            put("alerted", JSONArray().apply { s.alerted.forEach { put(it) } })
            put("names", JSONObject().apply { s.names.forEach { (id, name) -> put(id.toString(), name) } })
        }
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        try {
            Files.move(temp.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun JSONArray?.toLongSet(): Set<Long> {
        if (this == null) return emptySet()
        val result = LinkedHashSet<Long>()
        for (i in 0 until length()) {
            optString(i).toLongOrNull()?.let { result.add(it) }
        }
        return result
    }
}
