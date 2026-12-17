package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.TestApks
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone
import java.util.zip.ZipFile

class RepackerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val facts = BundleFacts("26.0.1", 149389)

    private fun xapkStyleBundle(): BundleFile {
        val dir = tmp.newFolder()
        return BundleFile(listOf(
            TestApks.build(dir, "com.grindrapp.android.apk"),
            TestApks.build(dir, "config.arm64_v8a.apk", split = "config.arm64_v8a"),
            TestApks.build(dir, "config.xxhdpi.apk", split = "config.xxhdpi"),
        ))
    }

    private fun entryNames(zip: File): List<String> =
        ZipFile(zip).use { z -> z.entries().asSequence().map { it.name }.toList() }

    @Test
    fun noteListsEveryApkWithSha256() {
        val bundle = xapkStyleBundle()
        val out = File(tmp.root, "grindr-149389.zip")
        Repacker.repack(bundle, facts, out)

        val note = ZipFile(out).use { z -> String(z.getInputStream(z.getEntry("bundle-note.json")).readBytes()) }
        val json = JSONObject(note)
        assertEquals(1, json.getInt("schema"))
        assertEquals(0, json.getInt("tableRevision"))
        assertEquals(149389L, json.getLong("versionCode"))
        assertEquals("26.0.1", json.getString("versionName"))

        val files = json.getJSONArray("files")
        val listed = (0 until files.length()).map { files.getJSONObject(it) }
        assertEquals(
            listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.xxhdpi.apk"),
            listed.map { it.getString("name") },
        )
        val expected = mapOf(
            "base.apk" to ApkFacts.sha256Hex(bundle.apks.first { it.name == "com.grindrapp.android.apk" }),
            "split_config.arm64_v8a.apk" to ApkFacts.sha256Hex(bundle.apks.first { it.name == "config.arm64_v8a.apk" }),
            "split_config.xxhdpi.apk" to ApkFacts.sha256Hex(bundle.apks.first { it.name == "config.xxhdpi.apk" }),
        )
        listed.forEach { assertEquals(expected[it.getString("name")], it.getString("sha256")) }

        // The checksums describe the files actually inside the zip.
        val unpacked = tmp.newFolder("unpacked")
        ZipFile(out).use { z ->
            for (name in expected.keys) {
                val f = File(unpacked, name)
                z.getInputStream(z.getEntry(name)).use { input -> f.outputStream().use { input.copyTo(it) } }
                assertEquals(expected[name], ApkFacts.sha256Hex(f))
            }
        }
    }

    @Test
    fun renamesXapkStyleFiles() {
        val out = File(tmp.root, "out.zip")
        Repacker.repack(xapkStyleBundle(), facts, out)
        assertEquals(
            listOf("base.apk", "bundle-note.json", "split_config.arm64_v8a.apk", "split_config.xxhdpi.apk"),
            entryNames(out),
        )
    }

    @Test
    fun entriesCarryNoExtraField() {
        val out = File(tmp.root, "out.zip")
        Repacker.repack(xapkStyleBundle(), facts, out)
        ZipFile(out).use { z ->
            for (entry in z.entries()) {
                assertNull("extra field on ${entry.name}", entry.extra)
                assertEquals(Repacker.FIXED_TIME, entry.timeLocal)
            }
        }
    }

    @Test
    fun repackIsByteIdentical() {
        val bundle = xapkStyleBundle()
        val first = File(tmp.root, "first.zip")
        val second = File(tmp.root, "second.zip")
        val saved = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            Repacker.repack(bundle, facts, first)
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))
            Repacker.repack(bundle, facts, second)
        } finally {
            TimeZone.setDefault(saved)
        }
        assertArrayEquals(first.readBytes(), second.readBytes())
    }
}
