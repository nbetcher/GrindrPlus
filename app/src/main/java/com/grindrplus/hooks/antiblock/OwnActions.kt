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

    /** Replaced by tests. */
    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    private val lock = Any()
    private val deletedConversations = HashMap<String, Long>()
    private val deletedPartners = HashMap<Long, Long>()
    private val blockChanges = HashMap<Long, Long>()
    private var bulkDeleteAt: Long? = null

    /** The user deleted these conversations (ids like `"<id>:<id>"`). */
    fun noteConversationsDeleted(ids: Collection<String>) = synchronized(lock) {
        val now = clock()
        prune(now)
        ids.forEach { conversationId ->
            deletedConversations[conversationId] = now
            conversationId.split(":")
                .mapNotNull { it.toLongOrNull() }
                .forEach { deletedPartners[it] = now }
        }
    }

    /** The user blocked or unblocked this profile. */
    fun noteBlockChange(profileId: String) = synchronized(lock) {
        val now = clock()
        prune(now)
        profileId.trim().toLongOrNull()?.let { blockChanges[it] = now }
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
