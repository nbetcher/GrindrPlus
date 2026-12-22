package com.grindrplus.hooks.antiblock

import com.grindrplus.core.http.ProfileLookup

enum class BlockDecision { ALERT_BLOCKED, ALERT_UNBLOCKED, NOTHING }

/**
 * What to tell the user after looking up a partner whose chat disappeared.
 * - Not visible: they blocked us (unless we already said so).
 * - Visible: only a live delete event means "unblocked"; a chat that is just gone
 *   from the list (background check) says nothing about an unblock.
 * - Unknown (failed or dropped lookup): never alert.
 */
fun decide(lookup: ProfileLookup, fromLiveEvent: Boolean, alreadyAlerted: Boolean): BlockDecision {
    return when (lookup) {
        is ProfileLookup.NotVisible ->
            if (alreadyAlerted) BlockDecision.NOTHING else BlockDecision.ALERT_BLOCKED
        is ProfileLookup.Visible ->
            if (fromLiveEvent) BlockDecision.ALERT_UNBLOCKED else BlockDecision.NOTHING
        is ProfileLookup.Unknown -> BlockDecision.NOTHING
    }
}

/**
 * Whether a partner can't be seen because the user blocked them, or null when that can't be told (then never alert).
 * [explained]: the user just did something that explains it. [local]: Grindr's own table has the block (null: can't
 * be read). [server]: the account's block list on the server, which also has blocks from other devices and ones Grindr
 * hasn't written down yet (null: no answer).
 */
fun ownDoing(explained: Boolean, local: Boolean?, server: Set<Long>?, partner: Long): Boolean? = when {
    explained || local == true -> true
    server == null -> null
    else -> partner in server
}
