package com.grindrplus.hooks

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The roles-header fix (Enable unlimited where Grindr's roles getter is gone) finds a request's header array by shape
 * and must REPLACE the roles value, never ADD the header. Anything that doesn't fit the shape is left alone.
 */
class RolesHeaderTest {

    // A request/headers pair laid out like okhttp's: one headers field, one flat name/value String[] inside it.
    class FakeHeaders(val namesAndValues: Array<String>) {
        companion object {
            @JvmField
            val EMPTY = FakeHeaders(arrayOf())
        }
    }

    class FakeRequest(val url: String, val method: String, val headers: FakeHeaders?, val tag: Any? = null)

    // Ambiguous: the headers-like class has two String[] fields.
    class TwoArrayHeaders(val namesAndValues: Array<String>, val extra: Array<String>)

    class RequestWithTwoArrayHeaders(val url: String, val headers: TwoArrayHeaders)

    // Ambiguous: the request has two fields that each look like a headers object.
    class RequestWithTwoHeaders(val headers: FakeHeaders, val trailers: FakeHeaders)

    @Test
    fun presentHeaderBecomesEmpty() {
        val values = arrayOf("Authorization", "Grindr3 token", RolesHeader.NAME, "[Plus,Xtra]", "L-Device-Info", "device")
        val request = FakeRequest("https://example.invalid/", "GET", FakeHeaders(values))

        assertEquals(RolesHeader.Result.REWRITTEN, RolesHeader.rewrite(request))
        assertEquals("[]", values[3])
    }

    @Test
    fun otherHeadersUntouched() {
        val values = arrayOf("Authorization", "Grindr3 token", RolesHeader.NAME, "[Plus]", "L-Device-Info", "device")
        RolesHeader.rewrite(FakeRequest("https://example.invalid/", "GET", FakeHeaders(values)))

        assertArrayEquals(
            arrayOf("Authorization", "Grindr3 token", RolesHeader.NAME, "[]", "L-Device-Info", "device"),
            values
        )
    }

    @Test
    fun absentHeaderLeavesRequestUnchanged() {
        val values = arrayOf("Authorization", "Grindr3 token", "L-Device-Info", "device")
        val before = values.copyOf()

        assertEquals(RolesHeader.Result.ABSENT, RolesHeader.rewrite(FakeRequest("u", "GET", FakeHeaders(values))))
        assertArrayEquals(before, values)
        assertEquals(4, values.size) // never added
    }

    @Test
    fun nameMatchIsCaseInsensitive() {
        val values = arrayOf("l-grindr-roles", "[Plus]", "Accept", "application/json")

        assertEquals(RolesHeader.Result.REWRITTEN, RolesHeader.rewrite(FakeRequest("u", "GET", FakeHeaders(values))))
        assertEquals("l-grindr-roles", values[0])
        assertEquals("[]", values[1])
        assertEquals("application/json", values[3])
    }

    @Test
    fun valueNamedLikeTheHeaderIsNotTreatedAsAName() {
        // Only names (even slots) are matched; a value that happens to equal the header name is left alone.
        val values = arrayOf("X-Note", RolesHeader.NAME, "Accept", "application/json")
        val before = values.copyOf()

        assertEquals(RolesHeader.Result.ABSENT, RolesHeader.rewrite(FakeRequest("u", "GET", FakeHeaders(values))))
        assertArrayEquals(before, values)
    }

    @Test
    fun twoStringArraysIsAmbiguousAndUnchanged() {
        val values = arrayOf(RolesHeader.NAME, "[Plus]")
        val extra = arrayOf(RolesHeader.NAME, "[Plus]")
        val request = RequestWithTwoArrayHeaders("u", TwoArrayHeaders(values, extra))

        assertNull(RolesHeader.shapeOf(RequestWithTwoArrayHeaders::class.java))
        assertEquals(RolesHeader.Result.AMBIGUOUS, RolesHeader.rewrite(request))
        assertEquals("[Plus]", values[1])
        assertEquals("[Plus]", extra[1])
    }

    @Test
    fun twoHeaderLikeFieldsIsAmbiguousAndUnchanged() {
        val a = arrayOf(RolesHeader.NAME, "[Plus]")
        val b = arrayOf(RolesHeader.NAME, "[Plus]")
        val request = RequestWithTwoHeaders(FakeHeaders(a), FakeHeaders(b))

        assertEquals(RolesHeader.Result.AMBIGUOUS, RolesHeader.rewrite(request))
        assertEquals("[Plus]", a[1])
        assertEquals("[Plus]", b[1])
    }

    @Test
    fun staticFieldsAreIgnoredWhenFindingTheShape() {
        // FakeHeaders has a static EMPTY of its own type (as okhttp's Headers does); it must not count.
        assertNotNull(RolesHeader.shapeOf(FakeRequest::class.java))
    }

    @Test
    fun oddLengthArrayIsAmbiguousAndUnchanged() {
        val values = arrayOf(RolesHeader.NAME, "[Plus]", "Accept")
        val before = values.copyOf()

        assertEquals(RolesHeader.Result.AMBIGUOUS, RolesHeader.rewritePairs(values))
        assertArrayEquals(before, values)
    }

    @Test
    fun nullRequestOrNullHeadersIsAbsent() {
        assertEquals(RolesHeader.Result.ABSENT, RolesHeader.rewrite(null))
        assertEquals(RolesHeader.Result.ABSENT, RolesHeader.rewrite(FakeRequest("u", "GET", null)))
    }

    @Test
    fun nonRequestObjectIsAmbiguousNotAnError() {
        assertEquals(RolesHeader.Result.AMBIGUOUS, RolesHeader.rewrite("just a string"))
    }
}
