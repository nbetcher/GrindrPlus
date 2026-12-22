package com.grindrplus.hooks.profile

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ProfileFailuresTest {
    /** Like Grindr's error for a call: the network error is its cause, a refused answer has none. */
    private fun httpError(cause: Throwable? = null) = RuntimeException("call failed", cause)

    @Test
    fun anAnswerWithoutTheProfileMeansItIsGone() {
        assertEquals(ProfileFailure.NOT_THERE, profileFailure(null, null))
        assertEquals(ProfileFailure.NOT_THERE, profileFailure(httpError(), 404))
        assertEquals(ProfileFailure.NOT_THERE, profileFailure(httpError(), 403))
    }

    @Test
    fun noAnswerAtAllIsTheConnection() {
        for (cause in listOf(UnknownHostException(), SocketTimeoutException(), IOException("reset"))) {
            // Grindr gives these a status of its own; it must not count.
            assertEquals(ProfileFailure.NO_CONNECTION, profileFailure(httpError(cause), 0))
            assertEquals(ProfileFailure.NO_CONNECTION, profileFailure(httpError(cause), 404))
        }
    }

    @Test
    fun otherAnswersSayNothingAboutThePerson() {
        for (status in listOf(400, 401, 429, 500, 503)) {
            assertEquals(ProfileFailure.OTHER, profileFailure(httpError(), status))
        }
        assertEquals(ProfileFailure.OTHER, profileFailure(httpError(), null))
        assertEquals(ProfileFailure.OTHER, profileFailure(httpError(IllegalStateException()), null))
    }

    @Test
    fun onlyAMissingProfileMentionsABlock() {
        assertEquals(
            "Couldn't load this profile. They may have blocked you or closed their account.",
            profileNotLoadedText(ProfileFailure.NOT_THERE)
        )
        assertEquals(
            "Couldn't load this profile. Check your connection.",
            profileNotLoadedText(ProfileFailure.NO_CONNECTION)
        )
        assertEquals("Couldn't load this profile. Try again later.", profileNotLoadedText(ProfileFailure.OTHER))
    }
}
