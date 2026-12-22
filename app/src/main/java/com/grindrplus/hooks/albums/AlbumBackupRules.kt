package com.grindrplus.hooks.albums

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Rules for the album backup. The backup only ever stands in for Grindr when Grindr can't be
 * reached; it never stands in when Grindr says the share is gone.
 */
enum class AlbumFailureKind {
    /** Grindr couldn't be reached, or is overloaded. The backup may be used. */
    CONNECTION,

    /** Grindr refused: unshared, expired or view-once used up. The backup is deleted. */
    SHARE_ENDED,

    /**
     * Anything else (logged out, a plain server error, unknown shape). Not sure means no album is
     * shown: the backup is neither used nor deleted.
     */
    OTHER
}

/** What to do when Grindr didn't give the list of albums a person shares. */
sealed interface SharedListPlan {
    /** Grindr's own failure stands. */
    data object KeepAnswer : SharedListPlan

    /** Nothing is shared any more: delete everything saved from this person. */
    data object ForgetSaved : SharedListPlan

    /** List these saved albums. */
    data class ShowSaved(val albumIds: List<Long>) : SharedListPlan
}

object AlbumBackupRules {
    // 520 to 527 and 530 come from the network in front of Grindr when it can't reach the server.
    private val connectionCodes = setOf(408, 429, 502, 503, 504, 530) + (520..527)
    private val shareEndedCodes = setOf(403, 404, 410)

    /** A status from Grindr always wins over a connection error. */
    fun classify(httpCode: Int?, isConnectionError: Boolean): AlbumFailureKind = when {
        httpCode == null -> if (isConnectionError) AlbumFailureKind.CONNECTION else AlbumFailureKind.OTHER
        httpCode in shareEndedCodes -> AlbumFailureKind.SHARE_ENDED
        httpCode in connectionCodes -> AlbumFailureKind.CONNECTION
        else -> AlbumFailureKind.OTHER
    }

    /** Of the [savedIds] of one person, only those that can really be opened may be listed. */
    fun afterListFailure(
        kind: AlbumFailureKind,
        savedIds: List<Long>,
        idsWithBackup: Set<Long>
    ): SharedListPlan = when (kind) {
        AlbumFailureKind.SHARE_ENDED -> SharedListPlan.ForgetSaved
        AlbumFailureKind.OTHER -> SharedListPlan.KeepAnswer
        AlbumFailureKind.CONNECTION -> savedIds.filter { it in idsWithBackup }
            .let { if (it.isEmpty()) SharedListPlan.KeepAnswer else SharedListPlan.ShowSaved(it) }
    }

    /**
     * True only for an album shared with no time limit and no view limit. A photo with any
     * positive views-left count, or an album with an expiry date, is never saved.
     */
    fun isUntimedShare(viewableUntil: Long?, remainingViews: List<Int?>): Boolean {
        if (viewableUntil != null && viewableUntil > 0) return false
        return remainingViews.all { it == null || it < 0 }
    }

    /**
     * True when a chat message about a shared album, as Grindr got it, says the share is over or has an end time
     * now. Over is what Grindr itself shows as "unshared": not viewable, and without an owner or anything in it. An
     * album that is only locked still has both.
     */
    fun messageEndsBackup(
        isViewable: Boolean,
        hasOwner: Boolean,
        hasMedia: Boolean,
        viewableUntil: Long?
    ): Boolean = (!isViewable && !(hasOwner && hasMedia)) || (viewableUntil != null && viewableUntil > 0)

    /** Saved albums that a person's list from Grindr no longer contains. */
    fun endedShares(savedAlbumIds: Set<Long>, currentlySharedIds: Set<Long>): Set<Long> =
        savedAlbumIds - currentlySharedIds

    /** True when [t], or anything that caused it, says the server could not be reached. */
    fun isConnectionError(t: Throwable?): Boolean {
        var current = t
        var depth = 0
        while (current != null && depth < 8) {
            if (current is ConnectException || current is UnknownHostException || current is SocketTimeoutException) return true
            current = current.cause
            depth++
        }
        return false
    }
}
