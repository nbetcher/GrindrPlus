package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.hooks.antiblock.OwnActions
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor

/**
 * Records the user's own chat deletes and unblocks, and keeps chats with people who
 * blocked the user visible. The alerts themselves are sent by
 * [com.grindrplus.hooks.antiblock.BlockAlerts], started from `GrindrPlus.init`.
 */
class AntiBlock : Hook(
    NAME,
    "Notifies you when someone blocks or unblocks you"
) {
    private val chatDeleteConversationPlugin get() = GrindrNames.name(K.CHAT_DELETE_CONVERSATION_PLUGIN) // search for '"com.grindrapp.android.chat.ChatDeleteConversationPlugin",' and use the outer class
    private val inboxFragmentV2DeleteConversations get() = GrindrNames.name(K.CHAT_INBOX_DELETE_CONVERSATIONS) // search for '("chat_read_receipt", conversationId, null);'
    private val individualUnblockActivityViewModel get() = GrindrNames.name(K.BLOCK_INDIVIDUAL_UNBLOCK_VIEW_MODEL) // search for 'SnackbarEvent.i.ERROR, R.string.unblock_individual_sync_blocks_failure, null, new SnackbarEvent'
    private val conversationDeleteNotification get() = GrindrNames.name(K.CHAT_CONVERSATION_DELETE_NOTIFICATION)

    override fun init() {
        // The user unblocking someone makes Grindr delete and re-sync chats; none of that is a block.
        // search for '.setValue(new DialogMessage(116, null, 2, null));'
        findClass(individualUnblockActivityViewModel)
            .hook(GrindrNames.name(K.BLOCK_INDIVIDUAL_UNBLOCK_VIEW_MODEL_UNBLOCK), HookStage.BEFORE) { _ ->
                OwnActions.noteBulkDelete()
            }

        if (Config.get("force_old_anti_block_behavior", false) as Boolean) {
            findClass(conversationDeleteNotification)
                .hookConstructor(HookStage.BEFORE) { param ->
                    param.setArg(GrindrNames.arg(K.CTOR_CONVERSATION_DELETE_NOTIFICATION_CONVERSATION_IDS), emptyList<String>())
                }
            return
        }

        // The user deleting chats from the inbox.
        // search for '("chat_read_receipt", conversationId, null);'
        findClass(inboxFragmentV2DeleteConversations)
            .hook(GrindrNames.name(K.CHAT_INBOX_DELETE_CONVERSATIONS_DELETE_CONVERSATIONS), HookStage.BEFORE) { param ->
                // Null when Grindr resumes its own paused call: the first run already noted the chats.
                val arg = param.args().getOrNull(GrindrNames.arg(K.CHAT_INBOX_DELETE_CONVERSATIONS_DELETE_CONVERSATIONS_CONVERSATION_IDS))
                    ?: return@hook
                val ids = arg as? List<*>
                if (ids != null && ids.all { it is String }) {
                    if (ids.isEmpty()) return@hook
                    OwnActions.noteConversationsDeleted(ids.filterIsInstance<String>())
                    logd("Request to delete ${ids.size} chats")
                } else {
                    OwnActions.noteBulkDelete()
                    logd("Request to delete chats (unknown list)")
                }
            }

        // The app's own deletes always go through here; deletes the user didn't make
        // are emptied earlier, in the ConversationDeleteNotification constructor below.
        // search for 'Deleting conversations'
        findClass(chatDeleteConversationPlugin)
            .hook(GrindrNames.name(K.CHAT_DELETE_CONVERSATION_PLUGIN_DELETE_CONVERSATIONS), HookStage.BEFORE) { _ ->
                logd("Deleting conversations")
            }

        // Keep chats with people who blocked us: drop every delete the user can't have made.
        findClass(conversationDeleteNotification)
            .hookConstructor(HookStage.BEFORE) { param ->
                val idsIndex = GrindrNames.arg(K.CTOR_CONVERSATION_DELETE_NOTIFICATION_CONVERSATION_IDS)
                val ids = param.args().getOrNull(idsIndex) as? List<*> ?: return@hookConstructor
                val kept = ids.filter { it is String && isOwnDelete(it) }
                if (kept.size != ids.size) {
                    param.setArg(idsIndex, kept)
                }
            }
    }

    /** [id] is normally a conversation id `"<id>:<id>"`; a plain profile id also works. */
    private fun isOwnDelete(id: String): Boolean =
        OwnActions.explainsDelete(id, GrindrPlus.myProfileId.toLongOrNull())

    companion object {
        const val NAME = "Anti Block"
    }
}
