package com.grindrplus.manager.server

import android.content.SharedPreferences
import com.grindrplus.tools.common.BundleRejected
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

class ServerClientTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** Settings with nothing stored: the default address. */
    private val settings = ServerSettings(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
            when (method.name) {
                "getInt" -> 2
                "contains" -> false
                else -> null
            }
        } as SharedPreferences
    )

    private val entry = IndexEntry("26.0.1", 149389, "grindr.zip", 10, "0".repeat(64), 1)

    private fun download(code: Int, body: ResponseBody): File {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("test")
                .body(body)
                .build()
        }.build()
        val target = File(tmp.root, "grindr-149389.zip")
        runBlocking { ServerClient(settings, http, IndexSignature(null)).download(entry, target) { _, _ -> } }
        return target
    }

    /** A body that doesn't say beforehand how long it is. */
    private fun unknownLength(bytes: ByteArray) = Buffer().write(bytes).asResponseBody(null, -1L)

    @Test
    fun savesAFileOfTheListedSize() {
        val bytes = ByteArray(10) { it.toByte() }
        assertArrayEquals(bytes, download(200, unknownLength(bytes)).readBytes())
    }

    @Test
    fun stopsAnAnswerLongerThanListed() {
        assertThrows(BundleRejected::class.java) { download(200, unknownLength(ByteArray(11))) }
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
    }

    @Test
    fun refusesAnAnnouncedSizeThatIsNotTheListedOne() {
        assertThrows(BundleRejected::class.java) { download(200, ByteArray(9).toResponseBody()) }
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
    }

    @Test
    fun saysWhenTheServerNoLongerHasTheFile() {
        val gone = assertThrows(ServerException::class.java) { download(404, ByteArray(0).toResponseBody()) }
        assertTrue(gone.notFound)
        val broken = assertThrows(ServerException::class.java) { download(500, ByteArray(0).toResponseBody()) }
        assertFalse(broken.notFound)
    }

    @Test
    fun recognisesAFullPhone() {
        val full = IOException("write failed: ENOSPC (No space left on device)")
        assertTrue(isStorageFull(full))
        assertTrue(isStorageFull(IOException("Failed to extract", full)))
        assertFalse(isStorageFull(IOException("unexpected end of stream")))
    }
}
