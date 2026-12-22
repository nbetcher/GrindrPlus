package com.grindrplus.hooks.albums

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AlbumBackupRulesTest {
    @Test fun classify_connectionErrorUsesBackup() {
        assertEquals(AlbumFailureKind.CONNECTION, AlbumBackupRules.classify(null, true))
    }

    @Test fun classify_unreachableServerUsesBackup() {
        listOf(502, 503, 504, 408, 429, 520, 527, 530).forEach {
            assertEquals("code $it", AlbumFailureKind.CONNECTION, AlbumBackupRules.classify(it, false))
        }
    }

    @Test fun classify_refusalsMeanShareEnded() {
        listOf(403, 404, 410).forEach {
            assertEquals("code $it", AlbumFailureKind.SHARE_ENDED, AlbumBackupRules.classify(it, false))
        }
    }

    @Test fun classify_statusWinsOverConnectionError() {
        assertEquals(AlbumFailureKind.SHARE_ENDED, AlbumBackupRules.classify(403, true))
        assertEquals(AlbumFailureKind.OTHER, AlbumBackupRules.classify(401, true))
    }

    @Test fun classify_unknownNeverUsesBackup() {
        assertEquals(AlbumFailureKind.OTHER, AlbumBackupRules.classify(500, false))
        assertEquals(AlbumFailureKind.OTHER, AlbumBackupRules.classify(501, false))
        assertEquals(AlbumFailureKind.OTHER, AlbumBackupRules.classify(null, false))
        assertEquals(AlbumFailureKind.OTHER, AlbumBackupRules.classify(401, false))
        assertEquals(AlbumFailureKind.OTHER, AlbumBackupRules.classify(400, false))
    }

    @Test fun untimed_noExpiryNoViewLimit() {
        assertTrue(AlbumBackupRules.isUntimedShare(null, listOf(null, -1)))
        assertTrue(AlbumBackupRules.isUntimedShare(0L, emptyList()))
    }

    @Test fun untimed_expiryDateIsNeverSaved() {
        assertFalse(AlbumBackupRules.isUntimedShare(1_800_000_000_000L, listOf(-1)))
    }

    @Test fun untimed_anyViewsLeftCountIsNeverSaved() {
        assertFalse(AlbumBackupRules.isUntimedShare(null, listOf(-1, 1)))
        assertTrue(AlbumBackupRules.isUntimedShare(null, listOf(-1, -1)))
    }

    @Test fun untimed_zeroViewsLeftIsNeverSaved() {
        // 0 views left is treated as limited (used up), never "unlimited".
        assertFalse(AlbumBackupRules.isUntimedShare(null, listOf(0)))
    }

    @Test fun endedShares_areSavedButNoLongerShared() {
        assertEquals(setOf(2L, 4L), AlbumBackupRules.endedShares(setOf(1L, 2L, 4L), setOf(1L, 3L)))
    }

    @Test fun message_unsharedEndsTheBackup() {
        assertTrue(AlbumBackupRules.messageEndsBackup(isViewable = false, hasOwner = false, hasMedia = true, viewableUntil = null))
        assertTrue(AlbumBackupRules.messageEndsBackup(isViewable = false, hasOwner = true, hasMedia = false, viewableUntil = null))
    }

    @Test fun message_endTimeEndsTheBackup() {
        assertTrue(AlbumBackupRules.messageEndsBackup(isViewable = true, hasOwner = true, hasMedia = true, viewableUntil = 1_800_000_000_000L))
    }

    @Test fun message_sharedOrOnlyLockedKeepsTheBackup() {
        assertFalse(AlbumBackupRules.messageEndsBackup(isViewable = true, hasOwner = true, hasMedia = true, viewableUntil = null))
        assertFalse(AlbumBackupRules.messageEndsBackup(isViewable = true, hasOwner = false, hasMedia = false, viewableUntil = 0L))
        assertFalse(AlbumBackupRules.messageEndsBackup(isViewable = false, hasOwner = true, hasMedia = true, viewableUntil = null))
    }

    @Test fun listFailure_refusedForgetsEverythingSaved() {
        assertEquals(
            SharedListPlan.ForgetSaved,
            AlbumBackupRules.afterListFailure(AlbumFailureKind.SHARE_ENDED, listOf(1L), setOf(1L))
        )
    }

    @Test fun listFailure_unsureShowsNothingSaved() {
        assertEquals(
            SharedListPlan.KeepAnswer,
            AlbumBackupRules.afterListFailure(AlbumFailureKind.OTHER, listOf(1L), setOf(1L))
        )
    }

    @Test fun listFailure_noConnectionShowsOnlyAlbumsWithABackup() {
        // 1 has a row only (a timed album from an older version's list), 3 belongs to somebody else.
        assertEquals(
            SharedListPlan.ShowSaved(listOf(2L)),
            AlbumBackupRules.afterListFailure(AlbumFailureKind.CONNECTION, listOf(1L, 2L), setOf(2L, 3L))
        )
        assertEquals(
            SharedListPlan.KeepAnswer,
            AlbumBackupRules.afterListFailure(AlbumFailureKind.CONNECTION, listOf(1L), setOf(3L))
        )
    }

    @Test fun connectionError_foundInCauseChain() {
        assertTrue(AlbumBackupRules.isConnectionError(RuntimeException(SocketTimeoutException())))
        assertTrue(AlbumBackupRules.isConnectionError(UnknownHostException()))
        assertTrue(AlbumBackupRules.isConnectionError(ConnectException()))
        // A bad answer or a cancelled call is an IOException too.
        assertFalse(AlbumBackupRules.isConnectionError(IOException()))
        assertFalse(AlbumBackupRules.isConnectionError(IllegalStateException()))
        assertFalse(AlbumBackupRules.isConnectionError(null))
    }
}
