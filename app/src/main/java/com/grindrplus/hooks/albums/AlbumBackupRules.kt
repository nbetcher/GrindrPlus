package com.grindrplus.hooks.albums

import java.io.IOException

/**
 * Rules for the album backup. The backup only ever stands in for Grindr when Grindr can't be
 * reached; it never stands in when Grindr says the share is gone.
 */
enum class AlbumFailureKind {
    /** Grindr couldn't be reached or errored out. The backup may be used. */
    CONNECTION,

    /** Grindr refused: unshared, expired or view-once used up. The backup is deleted. */
    SHARE_ENDED,

    /** Anything else (logged out, unknown shape). The backup is neither used nor deleted. */
    OTHER
}

object AlbumBackupRules {
    private val connectionCodes = setOf(408, 429)
    private val shareEndedCodes = setOf(403, 404, 410)

    fun classify(httpCode: Int?, isConnectionError: Boolean): AlbumFailureKind = when {
        isConnectionError -> AlbumFailureKind.CONNECTION
        httpCode == null -> AlbumFailureKind.OTHER
        httpCode in shareEndedCodes -> AlbumFailureKind.SHARE_ENDED
        httpCode in connectionCodes || httpCode in 500..599 -> AlbumFailureKind.CONNECTION
        else -> AlbumFailureKind.OTHER
    }

    /**
     * True only for an album shared with no time limit and no view limit. A photo with any
     * positive views-left count, or an album with an expiry date, is never saved.
     */
    fun isUntimedShare(viewableUntil: Long?, remainingViews: List<Int?>): Boolean {
        if (viewableUntil != null && viewableUntil > 0) return false
        return remainingViews.all { it == null || it < 0 }
    }

    /** Saved albums that a full "shared with me" list from Grindr no longer contains. */
    fun endedShares(savedAlbumIds: Set<Long>, currentlySharedIds: Set<Long>): Set<Long> =
        savedAlbumIds - currentlySharedIds

    /** True when [t], or anything that caused it, is a network-level failure. */
    fun isConnectionError(t: Throwable?): Boolean {
        var current = t
        var depth = 0
        while (current != null && depth < 8) {
            if (current is IOException) return true
            current = current.cause
            depth++
        }
        return false
    }
}
