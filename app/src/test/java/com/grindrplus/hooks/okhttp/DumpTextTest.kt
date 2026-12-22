package com.grindrplus.hooks.okhttp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DumpTextTest {
    @Test
    fun privateValuesAreHidden() {
        val text = """{"authToken":"a\"b","sessionId" : "s1","Email":"me@example.com","phoneNumber":12345,
            "xmppTokens":["t1","t2"],"profileId":"7","key":"token-feature","value":"on"}"""

        val shown = JSONObject(DumpText.withoutSecrets(text))

        for (name in listOf("authToken", "sessionId", "Email", "phoneNumber", "xmppTokens")) {
            assertEquals(name, "***", shown.getString(name))
        }
        assertEquals("7", shown.getString("profileId"))
        assertEquals("token-feature", shown.getString("key"))
        assertEquals("on", shown.getString("value"))
    }

    @Test
    fun brokenAnswerIsCoveredToo() {
        assertEquals("""{"refresh_token":"***"""", DumpText.withoutSecrets("""{"refresh_token":"abc.def"""))
    }

    @Test
    fun longValueDoesNotOverflow() {
        val secret = "x\\n".repeat(200_000)
        assertFalse(DumpText.withoutSecrets("{\"password\":\"$secret\"}").contains('x'))
    }
}
