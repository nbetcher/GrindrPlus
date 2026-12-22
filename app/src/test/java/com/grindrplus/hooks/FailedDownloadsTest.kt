package com.grindrplus.hooks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailedDownloadsTest {
    private val failed = FailedDownloads<Long>(waitMs = 100)

    @Test
    fun sameLinkWaitsAfterAFailure() {
        assertTrue(failed.mayTry(1, "a", 0))
        failed.onFailure(1, "a", 0)
        assertFalse(failed.mayTry(1, "a", 0))
        assertFalse(failed.mayTry(1, "a", 99))
        assertTrue(failed.mayTry(1, "a", 100))
    }

    @Test
    fun newLinkAndOtherItemsAreTriedAtOnce() {
        failed.onFailure(1, "a", 0)
        assertTrue(failed.mayTry(1, "b", 1))
        assertTrue(failed.mayTry(2, "a", 1))
    }

    @Test
    fun successForgetsTheFailure() {
        failed.onFailure(1, "a", 0)
        failed.onSuccess(1)
        assertTrue(failed.mayTry(1, "a", 1))
    }
}
