# Anti Block

This feature detects when the user has been blocked and sends a notification
from the Gplus app (or a toast, with `anti_block_use_toasts`). The code lives in
`hooks/AntiBlock.kt` (the Grindr hooks) and `hooks/antiblock/` (the detection).

## Two detection paths

1. **Live** (app open). Grindr's websocket sends `chat.v1.conversation.delete`, which is
   also sent when the other user deletes his account. `BlockAlerts` takes the partner id from
   the conversation id `"<id>:<id>"`, skips it if the user caused it (see below) or if the user
   has the partner in the `blocks` table, then looks the profile up on the paced server line
   (`CallPriority.BACKGROUND`):
   - profile not visible (empty `profiles`, 403 or 404): "Blocked by" alert
   - profile visible: "Unblocked by" alert
   - lookup failed or dropped: nothing
2. **Background** (blocks that happened while Grindr was closed). The list of one-to-one chat
   partners from `SELECT conversation_id FROM chat_conversations` is saved in
   `filesDir/grindrplus_chat_partners.json`. About 20 s after start, and then on activity resume
   at most every 2 minutes, the current list is compared with the saved one. Each partner who
   vanished gets the same skips and the same lookup, but only a profile that is no longer
   visible alerts. This path never sends "Unblocked by". Failed lookups are retried at the next
   check; at most 10 lookups run per check, the rest wait for the next one.

Both paths remember who they already alerted for, so the same block is not reported twice.
A partner is forgotten from that list when their chat comes back. Nothing runs when our own
profile id or the server client isn't ready yet, or when the chat list is empty.

## The user's own actions (60 s rule)

`OwnActions` remembers for 60 s what the user did:
- chats deleted from the inbox (`yx.c#b`, a list of conversation ids)
- blocks and unblocks sent by the mod (`Client.blockUser`/`unblockUser`)
- an unblock in Grindr's unblock screen (`vb0.w#T`), or a delete whose list we can't read:
  these explain every vanished chat for 60 s

A vanished chat explained by one of these never alerts. The `ConversationDeleteNotification`
constructor drops the conversation ids the user can't have deleted, so a chat with someone who
blocked the user stays visible. `tn.c#b` no longer stops any delete.

`force_old_anti_block_behavior` keeps the old test behavior: every delete notification is
emptied and no alerts are sent.


## Conversations database
Conversations are also stored in the `chat_conversations`, `_messages` etc. tables. 
Conversations get deleted by `ConversationRepo::updateConversationsInternal` 
and/or `::purgeInvalidatedConversations` when the event arrives or when the app refreshes the conversations. 
The method has an argument `isDeleteMissingConversations`, which if set to false, keeps
the conversation in the db. This however is not enough to keep it visible in the app.
The app uses primarily conversation list from the rest service.

If we wanted to keep the conversations visible, we would need to hook the rest service and inject
these not-deleted conversations into the result.

This should do to prevent the conversations from being deleted. This however also applies when
the user himself deletes the conversation - it stays in the db.
```kotlin
findClass("com.grindrapp.android.persistence.repository.ConversationRepo")
    .hook("purgeInvalidatedConversations", HookStage.BEFORE) { param ->
        val emptyList = emptyList<String>()
        param.setArg(0, emptyList)
    }


findClass("com.grindrapp.android.persistence.repository.ConversationRepo\$updateConversationsInternal\$2")
    .hookConstructor(HookStage.BEFORE) { param ->
        param.setArg(1, false) // search for '$isDeleteMissingConversations'
    }
```