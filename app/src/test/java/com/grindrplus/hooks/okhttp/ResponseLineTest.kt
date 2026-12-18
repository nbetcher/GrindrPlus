package com.grindrplus.hooks.okhttp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** okhttp's printed response line gives the status code, address, path and host without any okhttp method. */
class ResponseLineTest {

    @Test
    fun parsesCodeAndAddress() {
        val parsed = ResponseLine.parse(
            "Response{protocol=h2, code=200, message=OK, url=https://grindr.mobi/v3/assignment?x=1#top}"
        )
        assertNotNull(parsed)
        parsed!!
        assertEquals(200, parsed.code)
        assertEquals("https://grindr.mobi/v3/assignment?x=1#top", parsed.address)
        assertEquals("/v3/assignment", parsed.path)
        assertEquals("grindr.mobi", parsed.host)
    }

    @Test
    fun hostWithoutUserAndPort() {
        val parsed = ResponseLine.parse("Response{protocol=http/1.1, code=404, message=Not Found, url=https://u@api.grindr.mobi:8443}")!!
        assertEquals(404, parsed.code)
        assertEquals("api.grindr.mobi", parsed.host)
        assertEquals("/", parsed.path)
    }

    @Test
    fun emptyMessage() {
        val parsed = ResponseLine.parse("Response{protocol=h2, code=204, message=, url=https://grindr.mobi/v4/cascade}")!!
        assertEquals(204, parsed.code)
        assertEquals("/v4/cascade", parsed.path)
    }

    @Test
    fun commaInMessage() {
        val parsed = ResponseLine.parse(
            "Response{protocol=http/1.1, code=400, message=Bad, Request, url=https://grindr.mobi/v3/me}"
        )!!
        assertEquals(400, parsed.code)
        assertEquals("https://grindr.mobi/v3/me", parsed.address)
        assertEquals("/v3/me", parsed.path)
        assertEquals("grindr.mobi", parsed.host)
    }

    @Test
    fun braceInQueryGivesPathAndHost() {
        val parsed = ResponseLine.parse("Response{protocol=h2, code=200, message=OK, url=https://h/p?q={a}|^}")!!
        assertEquals("https://h/p?q={a}|^", parsed.address)
        assertEquals("h", parsed.host)
        assertEquals("/p", parsed.path)
    }

    @Test
    fun garbageGivesNull() {
        assertNull(ResponseLine.parse(null))
        assertNull(ResponseLine.parse(""))
        assertNull(ResponseLine.parse("hello"))
        assertNull(ResponseLine.parse("Response{protocol=h2, code=abc, message=OK, url=https://h/p}"))
        assertNull(ResponseLine.parse("Response{protocol=h2, code=200, message=OK}"))
        assertNull(ResponseLine.parse("Response{protocol=h2, code=200, message=OK, url=nothing}"))
        assertNull(ResponseLine.parse("Request{method=GET, url=https://h/p}"))
    }
}
