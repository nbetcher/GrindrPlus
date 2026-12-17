package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.logd
import com.grindrplus.hooks.antiblock.ConversationSnapshot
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
    private val chatDeleteConversationPlugin = "tn.c" // search for '"com.grindrapp.android.chat.ChatDeleteConversationPlugin",' and use the outer class
    private val inboxFragmentV2DeleteConversations = "yx.c" // search for '("chat_read_receipt", conversationId, null);'
    private val individualUnblockActivityViewModel = "vb0.w" // search for 'SnackbarEvent.i.ERROR, R.string.unblock_individual_sync_blocks_failure, null, new SnackbarEvent'
    private val conversationDeleteNotification = "com.grindrapp.android.chat.model.ConversationDeleteNotification"

    override fun init() {
        // The user unblocking someone makes Grindr delete and re-sync chats; none of that is a block.
        // search for '.setValue(new DialogMessage(116, null, 2, null));'
        findClass(individualUnblockActivityViewModel)
            .hook("T", HookStage.BEFORE) { _ ->
                OwnActions.noteBulkDelete()
            }

        if (Config.get("force_old_anti_block_behavior", false) as Boolean) {
            findClass(conversationDeleteNotification)
                .hookConstructor(HookStage.BEFORE) { param ->
                    param.setArg(0, emptyList<String>())
                }
            return
        }

        // The user deleting chats from the inbox.
        // search for '("chat_read_receipt", conversationId, null);'
        findClass(inboxFragmentV2DeleteConversations)
            .hook("b", HookStage.BEFORE) { param ->
                val ids = param.args().firstOrNull() as? List<*>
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
            .hook("b", HookStage.BEFORE) { _ ->
                logd("Deleting conversations")
            }

        // Keep chats with people who blocked us: drop every delete the user can't have made.
        findClass(conversationDeleteNotification)
            .hookConstructor(HookStage.BEFORE) { param ->
                val ids = param.args().firstOrNull() as? List<*> ?: return@hookConstructor
                val kept = ids.filter { it is String && isOwnDelete(it) }
                if (kept.size != ids.size) {
                    param.setArg(0, kept)
                }
            }
    }

    /** [id] is normally a conversation id `"<id>:<id>"`; a plain profile id also works. */
    private fun isOwnDelete(id: String): Boolean {
        val myId = GrindrPlus.myProfileId.toLongOrNull()
        val partner = myId?.let { ConversationSnapshot.partnerOf(id, it) }
            ?: id.trim().toLongOrNull()
        return OwnActions.explains(partner ?: OwnActions.NO_PROFILE, id)
    }

    companion object {
        const val NAME = "Anti Block"
    }
}
