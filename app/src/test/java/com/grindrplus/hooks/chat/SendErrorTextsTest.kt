package com.grindrplus.hooks.chat

import com.grindrplus.core.http.ProfileLookup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendErrorTextsTest {
    private val visible = ProfileLookup.Visible("Tom")

    @Test
    fun loginAndSpeedLimitDoNotDependOnTheProfile() {
        for (lookup in listOf(null, visible, ProfileLookup.NotVisible, ProfileLookup.Unknown)) {
            assertEquals(
                "Grindr refused the message (401): your login needs a refresh. Reopen Grindr.",
                sendErrorText(401, lookup)
            )
            assertEquals(
                "Grindr refused the message (429): too many messages in a short time. Wait a while.",
                sendErrorText(429, lookup)
            )
            assertEquals("Grindr's server had a problem (500). Try again later.", sendErrorText(500, lookup))
            assertEquals("Grindr's server had a problem (503). Try again later.", sendErrorText(503, lookup))
        }
    }

    @Test
    fun otherRefusalsDependOnTheProfile() {
        assertEquals(
            "Grindr refused the message (403). Their profile is gone for you too: they probably blocked you or closed their account.",
            sendErrorText(403, ProfileLookup.NotVisible)
        )
        assertEquals(
            "Grindr refused the message (400), but their profile is still visible to you, so this is not a normal block.",
            sendErrorText(400, visible)
        )
        val unchecked = "Grindr refused the message (404). The reason couldn't be checked."
        assertEquals(unchecked, sendErrorText(404, ProfileLookup.Unknown))
        assertEquals(unchecked, sendErrorText(404, null))
    }

    @Test
    fun theProfileIsLookedUpOnlyWhenItMatters() {
        assertTrue(profileMatters(400))
        assertTrue(profileMatters(403))
        assertFalse(profileMatters(401))
        assertFalse(profileMatters(429))
        assertFalse(profileMatters(500))
    }

    @Test
    fun theLogWordHasNoName() {
        assertEquals("visible", lookupWord(visible))
        assertEquals("not visible", lookupWord(ProfileLookup.NotVisible))
        assertEquals("no answer", lookupWord(ProfileLookup.Unknown))
        assertEquals("not made", lookupWord(null))
    }

    @Test
    fun plainCodesAreKept() {
        assertEquals("code=7, type=chat.error, message=RATE_LIMITED", plainCodes(JSONObject()
            .put("code", 7).put("type", "chat.error").put("message", "RATE_LIMITED")))
        assertEquals("code=BLOCKED", plainCodes(JSONObject().put("error", JSONObject().put("code", "BLOCKED"))))
        assertEquals("", plainCodes(null))
        assertEquals("", plainCodes(JSONObject()))
    }

    @Test
    fun textsAndIdsAreLeftOut() {
        val payload = JSONObject()
            .put("message", "hello")
            .put("reason", "you can't write to this person")
            .put("code", 123456789)
            .put("type", "user.123456789")
            .put("body", "secret")
            .put("conversationId", "1:2")
        assertEquals("", plainCodes(payload))
        assertEquals("", plainCodes(JSONObject().put("message", "HELLO")))
        assertEquals("", plainCodes(JSONObject().put("message", JSONObject().put("text", "hello"))))
    }
}
