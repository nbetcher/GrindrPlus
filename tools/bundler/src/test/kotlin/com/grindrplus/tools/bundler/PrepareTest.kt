package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.sources.BundleSource
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.common.Grindr
import com.grindrplus.tools.common.TestApks
import com.grindrplus.tools.common.TestKey
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.zip.ZipFile

class PrepareTest {
    @get:Rule val tmp = TemporaryFolder()

    private val code = 149389L
    private val official = TestApks.sha1(TestKey.A)

    /** Gives a test bundle of Grindr 26.0.1 (149389), signed with the key the tests treat as Grindr's. */
    private inner class TestSource(val versionCode: Long = code) : BundleSource {
        var calls = 0
        override fun fetch(workDir: File): BundleFile {
            calls++
            val dir = File(workDir, "apks")
            return BundleFile(listOf(
                TestApks.build(dir, "com.grindrapp.android.apk", versionCode = versionCode),
                TestApks.build(dir, "config.arm64_v8a.apk", split = "config.arm64_v8a", versionCode = versionCode),
            ))
        }
    }

    private class NeverSource : BundleSource {
        override fun fetch(workDir: File): BundleFile = error("must not download")
    }

    /**
     * A name table; [coreStatus] and [coreVia] are the status and source of its second core name (`resolved` gives a
     * usable table), [core] its list of core names (null leaves the list out).
     */
    private fun table(
        revision: Int = 1,
        versionCode: Long = code,
        versionName: String = "26.0.1",
        coreStatus: String = "resolved",
        coreVia: String = "recipe",
        core: List<String>? = listOf("albums.service", "usersession.userSession"),
    ): File {
        val features = mutableMapOf("Some feature" to listOf("feature.only"))
        if (core != null) features["core"] = core
        val json = mapOf(
            "entries" to mapOf(
                "albums.service" to mapOf("kind" to "class", "status" to "resolved", "value" to "tk.a", "via" to "manual"),
                "usersession.userSession" to mapOf(
                    "kind" to "class",
                    "status" to coreStatus,
                    "value" to if (coreStatus == "resolved") "tk.u" else "",
                    "via" to coreVia,
                ),
                "feature.only" to mapOf("kind" to "class", "status" to "unresolved", "value" to "", "via" to "recipe"),
            ),
            "features" to features,
            "grindr" to mapOf("certSha1" to Grindr.CERT_SHA1, "versionCode" to versionCode, "versionName" to versionName),
            "revision" to revision,
            "scanner" to "0.1.0",
            "schema" to 1,
        )
        return File(tmp.newFolder(), "$versionCode.json").apply { writeText(CanonicalJson.write(json)) }
    }

    private fun prepare(source: BundleSource, table: File, out: File = tmp.newFolder()) =
        Prepare.prepare(source, "26.0.1", table, out, officialSha1 = official)

    @Test
    fun makesTheDownloadWithTheTableInside() {
        val table = table(revision = 3)
        val out = tmp.newFolder("out")
        val entry = prepare(TestSource(), table, out)

        assertEquals("grindr-149389-r3.zip", entry.file)
        assertEquals(code, entry.versionCode)
        assertEquals("26.0.1", entry.versionName)
        assertEquals(3, entry.tableRevision)
        val zip = File(out, entry.file)
        assertEquals(zip.length(), entry.size)
        assertEquals(ApkFacts.sha256Hex(zip), entry.sha256)
        assertEquals(listOf(entry.file), out.list()!!.toList())

        ZipFile(zip).use { z ->
            val entries = z.entries().toList()
            assertEquals(
                listOf("base.apk", "bundle-note.json", "name-table.json", "split_config.arm64_v8a.apk"),
                entries.map { it.name },
            )
            for (e in entries) {
                assertNull("extra field on ${e.name}", e.extra)
                assertEquals(Repacker.FIXED_TIME, e.timeLocal)
            }
            assertArrayEquals(table.readBytes(), z.getInputStream(z.getEntry("name-table.json")).use { it.readBytes() })
            val note = JSONObject(String(z.getInputStream(z.getEntry("bundle-note.json")).use { it.readBytes() }, Charsets.UTF_8))
            assertEquals(3, note.getInt("tableRevision"))
            assertEquals(code, note.getLong("versionCode"))
            val files = note.getJSONArray("files")
            val listed = (0 until files.length()).associate {
                files.getJSONObject(it).getString("name") to files.getJSONObject(it).getString("sha256")
            }
            assertEquals(listOf("base.apk", "name-table.json", "split_config.arm64_v8a.apk"), listed.keys.toList())
            for ((name, sha) in listed) {
                val bytes = z.getInputStream(z.getEntry(name)).use { it.readBytes() }
                assertEquals(name, ApkFacts.sha256Hex(File(tmp.root, "check").apply { writeBytes(bytes) }), sha)
            }
        }
    }

    @Test
    fun sameInputGivesTheSameBytes() {
        val table = table()
        val first = prepare(TestSource(), table)
        val second = prepare(TestSource(), table)
        assertEquals(first, second)
    }

    @Test
    fun incompleteCoreIsRefusedBeforeDownloading() {
        for (status in listOf("unresolved", "changed")) {
            val out = tmp.newFolder()
            val e = assertThrows(BundleRejected::class.java) { prepare(NeverSource(), table(coreStatus = status), out) }
            assertEquals(
                "This Grindr version (26.0.1, 149389) isn't ready yet: some names the mod needs to start are missing.",
                e.message,
            )
            assertTrue(out.list()!!.isEmpty())
        }
    }

    @Test
    fun tableWithoutCoreNamesIsRefused() {
        for (core in listOf(null, emptyList<String>())) {
            val e = assertThrows(BundleRejected::class.java) { prepare(NeverSource(), table(core = core)) }
            assertEquals("149389.json doesn't list the names the mod needs to start", e.message)
        }
    }

    @Test
    fun nameFoundBySimilarityIsRefused() {
        val e = assertThrows(BundleRejected::class.java) { prepare(NeverSource(), table(coreVia = "fingerprint")) }
        assertEquals("149389.json has a name found only by similarity: usersession.userSession", e.message)
    }

    @Test
    fun incompleteCoreExitsWith2() {
        // The real command uses apkeep, but the table is refused before it would run.
        val table = table(coreStatus = "unresolved")
        val out = File(tmp.root, "cli-out")
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val exit = PrintStream(stdout, true, "UTF-8").use { o ->
            PrintStream(stderr, true, "UTF-8").use { e ->
                runCli(listOf("prepare", "--version", "26.0.1", "--table", table.path, "--out", out.path), o, e)
            }
        }
        assertEquals(EXIT_REFUSED, exit)
        assertEquals(
            "This Grindr version (26.0.1, 149389) isn't ready yet: some names the mod needs to start are missing.",
            stderr.toString("UTF-8").trim(),
        )
        assertEquals("", stdout.toString("UTF-8"))
        assertFalse(out.exists())
    }

    @Test
    fun versionCodeMismatchIsRefused() {
        val out = tmp.newFolder()
        val e = assertThrows(BundleRejected::class.java) { prepare(TestSource(versionCode = 149390), table(), out) }
        assertEquals("Grindr 26.0.1 is version code 149390, but 149389.json is for 149389", e.message)
        assertTrue(out.list()!!.isEmpty())
    }

    @Test
    fun tableForAnotherVersionNameIsRefused() {
        val source = TestSource()
        val e = assertThrows(BundleRejected::class.java) { prepare(source, table(versionName = "26.0.2")) }
        assertEquals("149389.json is for Grindr 26.0.2, not 26.0.1", e.message)
        assertEquals(0, source.calls)
    }

    @Test
    fun revisionBelowOneIsRefused() {
        val e = assertThrows(BundleRejected::class.java) { prepare(NeverSource(), table(revision = 0)) }
        assertEquals("The table's revision must be 1 or more", e.message)
    }

    @Test
    fun failedDownloadNamesTheVersion() {
        val failing = object : BundleSource {
            override fun fetch(workDir: File): BundleFile = throw IllegalStateException("apkeep stopped with exit code 1")
        }
        val e = assertThrows(IllegalStateException::class.java) { prepare(failing, table()) }
        assertEquals(
            "Grindr 26.0.1 could not be downloaded from APKPure (it may no longer have this version): apkeep stopped with exit code 1",
            e.message,
        )

        // APKPure gave nothing at all: the version is named once, not twice.
        val nothing = object : BundleSource {
            override fun fetch(workDir: File): BundleFile = throw IllegalStateException("Grindr 26.0.1 could not be downloaded")
        }
        val e2 = assertThrows(IllegalStateException::class.java) { prepare(nothing, table()) }
        assertEquals("Grindr 26.0.1 could not be downloaded from APKPure (it may no longer have this version)", e2.message)
    }
}
