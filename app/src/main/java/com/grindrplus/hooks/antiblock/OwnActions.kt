package com.grindrplus.hooks.antiblock

/**
 * Short memory of what the user did themselves (deleting chats, blocking or
 * unblocking someone), so block alerts don't fire for the user's own actions.
 * Every note is forgotten after [MEMORY_MS].
 */
object OwnActions {
    const val MEMORY_MS = 60_000L

    /** Pass as `profileId` to [explains] when the partner isn't known. Matches nothing. */
    const val NO_PROFILE = -1L

    /** Milliseconds from a clock that only moves forward (not the wall clock). Replaced by tests. */
    @Volatile
    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /**
     * Told about chat partners the user just removed (deleted the chat, or blocked/unblocked
     * them through the mod), so saved state can forget them at once. Called outside the lock,
     * on the caller's thread (often Grindr's main thread): must return quickly.
     */
    @Volatile
    var onPartnersRemoved: ((Set<Long>) -> Unit)? = null

    private val lock = Any()
    private val deletedConversations = HashMap<String, Long>()
    private val deletedPartners = HashMap<Long, Long>()
    private val blockChanges = HashMap<Long, Long>()
    private var bulkDeleteAt: Long? = null

    /** The user deleted these conversations (ids like `"<id>:<id>"`). */
    fun noteConversationsDeleted(ids: Collection<String>) {
        // Both numbers of each id: one is the user's own, which is never a saved partner.
        val removed = LinkedHashSet<Long>()
        synchronized(lock) {
            val now = clock()
            prune(now)
            ids.forEach { conversationId ->
                deletedConversations[conversationId] = now
                conversationId.split(":")
                    .mapNotNull { it.trim().toLongOrNull() }
                    .forEach {
                        deletedPartners[it] = now
                        removed += it
                    }
            }
        }
        notifyRemoved(removed)
    }

    /** The user blocked or unblocked this profile. */
    fun noteBlockChange(profileId: String) {
        val id = profileId.trim().toLongOrNull() ?: return
        synchronized(lock) {
            val now = clock()
            prune(now)
            blockChanges[id] = now
        }
        notifyRemoved(setOf(id))
    }

    /** The user deleted chats, but we couldn't tell which ones. Explains everything for a while. */
    fun noteBulkDelete() = synchronized(lock) {
        val now = clock()
        prune(now)
        bulkDeleteAt = now
    }

    /** True when a vanished chat with [profileId] is explained by something the user just did. */
    fun explains(profileId: Long, conversationId: String?): Boolean = synchronized(lock) {
        val now = clock()
        prune(now)
        if (bulkDeleteAt != null) return true
        if (conversationId != null && deletedConversations.containsKey(conversationId)) return true
        if (profileId == NO_PROFILE) return false
        return deletedPartners.containsKey(profileId) || blockChanges.containsKey(profileId)
    }

    /**
     * True when a delete of conversation [id] (normally `"<id>:<id>"`, a plain profile id also
     * works) is the user's own doing. With [myId] unknown the partner can't be told apart from
     * the user, so a fresh block/unblock note for either number of the id is accepted.
     */
    fun explainsDelete(id: String, myId: Long?): Boolean {
        val partner = myId?.let { ConversationSnapshot.partnerOf(id, it) }
            ?: id.trim().toLongOrNull()
        if (partner != null) return explains(partner, id)
        if (explains(NO_PROFILE, id)) return true
        if (myId != null) return false
        // Own id unknown: only block notes count here. Delete notes also hold the user's own
        // id (from every deleted chat), which would explain any chat at all.
        val numbers = id.split(":").mapNotNull { it.trim().toLongOrNull() }
        return synchronized(lock) {
            prune(clock())
            numbers.any { blockChanges.containsKey(it) }
        }
    }

    private fun notifyRemoved(ids: Set<Long>) {
        if (ids.isEmpty()) return
        try {
            onPartnersRemoved?.invoke(ids)
        } catch (_: Throwable) {
            // Saved state is a best effort; the note itself is already recorded.
        }
    }

    /** Forget everything. For tests. */
    internal fun reset() = synchronized(lock) {
        deletedConversations.clear()
        deletedPartners.clear()
        blockChanges.clear()
        bulkDeleteAt = null
    }

    private fun prune(now: Long) {
        fun isOld(at: Long) = now - at >= MEMORY_MS
        deletedConversations.values.removeAll(::isOld)
        deletedPartners.values.removeAll(::isOld)
        blockChanges.values.removeAll(::isOld)
        if (bulkDeleteAt?.let(::isOld) == true) bulkDeleteAt = null
    }
}
