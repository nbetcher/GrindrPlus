package com.grindrplus.tools.common

import org.junit.Assert.assertEquals
import org.junit.Test

class CanonicalJsonTest {
    @Test
    fun sortsKeysAndEndsWithNewline() {
        assertEquals(
            "{\n  \"a\": [\n    true\n  ],\n  \"b\": 1\n}\n",
            CanonicalJson.write(mapOf("b" to 1, "a" to listOf(true))),
        )
    }

    @Test
    fun escapesStrings() {
        assertEquals("\"a\\\"b\\n\"\n", CanonicalJson.write("a\"b\n"))
    }
}
