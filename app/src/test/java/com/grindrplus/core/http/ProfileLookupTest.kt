package com.grindrplus.core.http

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileLookupTest {
    @Test
    fun aRefusalCountsOnlyInGrindrsOwnForm() {
        assertEquals(ProfileLookup.NotVisible, profileLookup(403, """{"code":1}"""))
        assertEquals(ProfileLookup.Unknown, profileLookup(403, "<html>Access denied</html>"))
        assertEquals(ProfileLookup.Unknown, profileLookup(403, ""))
        assertEquals(ProfileLookup.Unknown, profileLookup(403, null))
    }

    @Test
    fun otherAnswers() {
        assertEquals(ProfileLookup.NotVisible, profileLookup(404, null))
        assertEquals(ProfileLookup.NotVisible, profileLookup(200, """{"profiles":[]}"""))
        assertEquals(ProfileLookup.Visible("Al"), profileLookup(200, """{"profiles":[{"displayName":"Al"}]}"""))
        assertEquals(ProfileLookup.Unknown, profileLookup(200, "{}"))
        assertEquals(ProfileLookup.Unknown, profileLookup(200, "not json"))
        assertEquals(ProfileLookup.Unknown, profileLookup(500, """{"profiles":[]}"""))
    }

    @Test
    fun aBlockListThatCannotBeReadIsNotAnEmptyOne() {
        assertEquals(setOf(5L, 6L), blockedIds("""{"blocking":[{"profileId":5},{"profileId":"6"}]}"""))
        assertEquals(emptySet<Long>(), blockedIds("""{"blocking":[]}"""))
        for (bad in listOf(null, "", "{}", "<html>", """{"blocking":[{"id":5}]}""")) assertNull(blockedIds(bad))
    }

    @Test
    fun onlyTwoKnownAndDifferentIdsAreAnotherAccount() {
        assertTrue(isOtherAccount("1", "2"))
        assertFalse(isOtherAccount("1", "1"))
        // Logged out, or not known yet.
        assertFalse(isOtherAccount("1", ""))
        assertFalse(isOtherAccount("", "2"))
        assertFalse(isOtherAccount("", ""))
    }

    @Test
    fun loggedPathsHideProfileIds() {
        assertEquals("/v3/me/blocks/#", loggablePath("/v3/me/blocks/123456789"))
        assertEquals("/v4/cascade", loggablePath("/v4/cascade"))
    }
}
