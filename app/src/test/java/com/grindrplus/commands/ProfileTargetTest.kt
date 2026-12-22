package com.grindrplus.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileTargetTest {
    private fun target(vararg args: String) = pickTarget(args.toList(), partner = "111")

    @Test
    fun withoutAnIdItIsTheOpenChat() {
        assertEquals("111", target())
        assertEquals("111", target("silent"))
        assertEquals("111", target("Silent", "no-reflect"))
    }

    @Test
    fun aGivenIdWinsInAnyOrder() {
        assertEquals("222", target("silent", "222"))
        assertEquals("222", target("222", "silent"))
        assertEquals("222", target("no-reflect", "silent", "222"))
    }

    @Test
    fun anythingElseIsRefused() {
        for (bad in listOf("?", "#222", "abc", "-1")) assertNull(target(bad))
    }

    @Test
    fun tableTextStaysSmall() {
        val rows = List(201) { mapOf<String, Any?>("id" to it.toLong(), "body" to "x".repeat(600), "raw" to ByteArray(3)) }
        val text = tableText("t", rows)
        assertTrue(text.length < 101_000)
        assertTrue(text, "raw: (3 bytes)" in text)
        assertTrue("x".repeat(501) !in text)

        val short = tableText("t", List(201) { mapOf<String, Any?>("id" to it.toLong()) })
        assertTrue(short.endsWith("Only the first 200 rows are shown"))
        assertTrue("id: 200" !in short)
        assertEquals("No rows found in table t.", tableText("t", emptyList()))
    }
}
