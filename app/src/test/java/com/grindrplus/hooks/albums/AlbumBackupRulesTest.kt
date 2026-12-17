package com.grindrplus.hooks.albums

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class AlbumBackupRulesTest {
    @Test fun classify_connectionErrorUsesBackup() {
        assertEquals(AlbumFailureKind.CONNECTION, AlbumBackupRules.classify(null, true))
    }

    @Test fun classify_serverErrorsUseBackup() {
        listOf(500, 502, 503, 504, 408, 429).forEach {
            assertEquals("code $it", AlbumFailureKind.CONNECTION, AlbumBackupRules.classify(it, false))
        }
    }

    @Test fun classify_refusalsMeanShareEnded() {
        listOf(403, 404, 410).forEach {
            assertEquals("code $it", AlbumFailureKind.SHARE_ENDED, AlbumBackupRules.classify(it, false))
        }
    }

    @Test fun classify_unknownNeverUsesBackup() {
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

    @Test fun connectionError_foundInCauseChain() {
        assertTrue(AlbumBackupRules.isConnectionError(RuntimeException(SocketTimeoutException())))
        assertTrue(AlbumBackupRules.isConnectionError(IOException()))
        assertFalse(AlbumBackupRules.isConnectionError(IllegalStateException()))
        assertFalse(AlbumBackupRules.isConnectionError(null))
    }
}
