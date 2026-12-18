package com.grindrplus.hooks.okhttp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The okhttp parts are found by shape. Fake classes laid out like 26.28.0's: a response with one body field and a
 * short-named method returning a builder (one settable body field, one no-input method returning the response),
 * and a body class with a static create(String, media type), contentType() and string(). Anything ambiguous or
 * missing means "not ready".
 */
class OkhttpShapeTest {

    class FakeMediaType(val value: String)

    class FakeBody(private val text: String, private val type: FakeMediaType?) {
        fun contentType(): FakeMediaType? = type
        fun string(): String = text

        companion object {
            @JvmStatic
            fun create(text: String, type: FakeMediaType?): FakeBody = FakeBody(text, type)
        }
    }

    class FakeResponse(val code: Int, val message: String, val body: FakeBody?) {
        fun q(): FakeBuilder = FakeBuilder(this)
    }

    class FakeBuilder(from: FakeResponse) {
        var code: Int = from.code
        var message: String = from.message
        var body: FakeBody? = from.body
        fun a(): FakeResponse = FakeResponse(code, message, body)
    }

    // Two fields of the body type on the response: which one is the body can't be told.
    class TwoBodyResponse(val code: Int, val body: FakeBody?, val cachedBody: FakeBody?) {
        fun q(): TwoBodyBuilder = TwoBodyBuilder(this)
    }

    class TwoBodyBuilder(from: TwoBodyResponse) {
        var body: FakeBody? = from.body
        fun a(): TwoBodyResponse = TwoBodyResponse(0, body, null)
    }

    // A body class without the static create(String, media type).
    class NoCreateBody(private val text: String, private val type: FakeMediaType?) {
        fun contentType(): FakeMediaType? = type
        fun string(): String = text
    }

    class NoCreateResponse(val code: Int, val body: NoCreateBody?) {
        fun q(): NoCreateBuilder = NoCreateBuilder(this)
    }

    class NoCreateBuilder(from: NoCreateResponse) {
        var body: NoCreateBody? = from.body
        fun a(): NoCreateResponse = NoCreateResponse(0, body)
    }

    // The builder's body field can't be set (final).
    class FinalFieldResponse(val code: Int, val body: FakeBody?) {
        fun q(): FinalFieldBuilder = FinalFieldBuilder(this)
    }

    class FinalFieldBuilder(from: FinalFieldResponse) {
        val body: FakeBody? = from.body
        fun a(): FinalFieldResponse = FinalFieldResponse(0, body)
    }

    @Test
    fun readyOnOkhttpLikeShapes() {
        val shape = OkhttpShape.of(FakeResponse::class.java, FakeBody::class.java)
        assertNotNull(shape)
        shape!!

        val type = FakeMediaType("application/json")
        val body = FakeBody("{\"assignments\":[]}", type)
        val response = FakeResponse(200, "OK", body)

        assertSame(body, shape.body(response))
        assertSame(type, shape.contentType(body))
        assertEquals("{\"assignments\":[]}", shape.string(body))

        val rebuilt = shape.withBody(response, shape.newBody("{\"changed\":true}", shape.contentType(body)))
        assertNotSame(response, rebuilt)
        rebuilt as FakeResponse
        assertEquals(200, rebuilt.code)
        assertEquals("OK", rebuilt.message)
        assertEquals("{\"changed\":true}", rebuilt.body!!.string())
        assertSame(type, rebuilt.body!!.contentType())

        // A null content type is allowed (okhttp then uses UTF-8).
        assertNull((shape.newBody("x", null) as FakeBody).contentType())
    }

    @Test
    fun twoBodyFieldsIsNotReady() {
        assertNull(OkhttpShape.of(TwoBodyResponse::class.java, FakeBody::class.java))
    }

    @Test
    fun missingStaticCreateIsNotReady() {
        assertNull(OkhttpShape.of(NoCreateResponse::class.java, NoCreateBody::class.java))
    }

    @Test
    fun finalBuilderBodyFieldIsNotReady() {
        assertNull(OkhttpShape.of(FinalFieldResponse::class.java, FakeBody::class.java))
    }
}
