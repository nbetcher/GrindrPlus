package com.grindrplus.hooks.antiblock

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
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

    /**
     * The saved state of account [myId]: [saved] when it was stored for that account, otherwise
     * an empty one (another account's partners, or a file from before the owner was stored,
     * must not be compared with this account's chats).
     */
    fun forOwner(saved: Snapshot?, myId: Long): Snapshot =
        saved?.takeIf { it.owner == myId } ?: Snapshot(emptySet(), emptySet(), owner = myId)
}

/**
 * Partners the user removed themselves in the last [keepMs] (by the [clock]). Grindr deletes a
 * chat from its database a moment after the user asked, so a background check reading the
 * database in between would otherwise save the partner again.
 */
class RecentlyRemoved(private val keepMs: Long, private val clock: () -> Long) {
    private val removedAt = HashMap<Long, Long>()

    @Synchronized
    fun add(ids: Collection<Long>) {
        val now = clock()
        ids.forEach { removedAt[it] = now }
    }

    @Synchronized
    fun current(): Set<Long> {
        val now = clock()
        removedAt.values.removeAll { now - it >= keepMs }
        return removedAt.keys.toSet()
    }
}

/**
 * Saved state of the background check.
 * [partners]: chat partners seen last time (plus vanished ones still waiting for a lookup).
 * [alerted]: partners we already sent a "blocked" alert for.
 * [names]: last known chat names, so alerts can show a name after the chat is gone.
 * [owner]: profile id of the account all this belongs to; null in files saved before it was kept.
 * [retry]: partners from live delete events whose profile lookup got no answer; looked up again
 * at the next background check (their chat stays, so they never "vanish").
 */
data class Snapshot(
    val partners: Set<Long>,
    val alerted: Set<Long>,
    val names: Map<Long, String> = emptyMap(),
    val owner: Long? = null,
    val retry: Set<Long> = emptySet(),
) {
    /** The user removed these partners themselves: forget them (an "alerted" mark stays). */
    fun withoutPartners(ids: Set<Long>): Snapshot =
        copy(partners = partners - ids, names = names - ids, retry = retry - ids)
}

class SnapshotStore(private val file: File) {
    /**
     * The saved state, or null when there is none or it is damaged. Throws [IOException] when the file can't be
     * read now: that must not look like "nothing saved", or the next write would replace it.
     */
    fun read(): Snapshot? {
        if (!file.exists()) return null
        val text = file.readText()
        return try {
            val json = JSONObject(text)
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
                owner = json.opt("owner")?.toString()?.toLongOrNull(),
                retry = json.optJSONArray("retry").toLongSet(),
            )
        } catch (_: JSONException) {
            null
        }
    }

    fun write(s: Snapshot) {
        val json = JSONObject().apply {
            put("partners", JSONArray().apply { s.partners.forEach { put(it) } })
            put("alerted", JSONArray().apply { s.alerted.forEach { put(it) } })
            put("names", JSONObject().apply { s.names.forEach { (id, name) -> put(id.toString(), name) } })
            s.owner?.let { put("owner", it) }
            put("retry", JSONArray().apply { s.retry.forEach { put(it) } })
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
