package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.remote.SftpRemote
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.common.Grindr
import com.grindrplus.tools.common.TestApks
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
import java.io.IOException
import java.io.PrintStream
import java.util.zip.ZipFile

class PublishTest {
    @get:Rule val tmp = TemporaryFolder()

    private val code = 149389L
    private val zipPath = "published/grindr-149389.zip"
    private val stagedPath = "staging/grindr-149389.zip"
    private val indexPath = "published/index.json"

    /** A bundle zip as `fetch` makes it. */
    private fun bundleZip(versionCode: Long = code): File {
        val dir = tmp.newFolder()
        val bundle = BundleFile(listOf(
            TestApks.build(dir, "com.grindrapp.android.apk"),
            TestApks.build(dir, "config.arm64_v8a.apk", split = "config.arm64_v8a"),
        ))
        val out = File(tmp.newFolder(), "grindr-$versionCode.zip")
        Repacker.repack(bundle, BundleFacts("26.0.1", versionCode), out)
        return out
    }

    /**
     * A name table; [marker] changes its content without changing anything else. [coreStatus] is the status of its
     * second core name (`resolved` gives a table the mod can start with).
     */
    private fun table(
        revision: Int,
        versionCode: Long = code,
        marker: String = "tk.a",
        coreStatus: String = "resolved",
    ): File {
        val json = mapOf(
            "entries" to mapOf(
                "albums.service" to mapOf("kind" to "class", "status" to "resolved", "value" to marker, "via" to "manual"),
                "usersession.userSession" to mapOf(
                    "kind" to "class",
                    "status" to coreStatus,
                    "value" to if (coreStatus == "resolved") "tk.u" else "",
                    "via" to "recipe",
                ),
                "feature.only" to mapOf("kind" to "class", "status" to "unresolved", "value" to "", "via" to "recipe"),
            ),
            "features" to mapOf(
                "core" to listOf("albums.service", "usersession.userSession"),
                "Some feature" to listOf("feature.only"),
            ),
            "grindr" to mapOf("certSha1" to Grindr.CERT_SHA1, "versionCode" to versionCode, "versionName" to "26.0.1"),
            "revision" to revision,
            "scanner" to "0.1.0",
            "schema" to 1,
        )
        return File(tmp.newFolder(), "$versionCode.json").apply { writeText(CanonicalJson.write(json)) }
    }

    private fun staged(): FakeRemote = FakeRemote().also { Publish.stage(it, bundleZip(), code) }

    private fun publish(remote: FakeRemote, table: File) = Publish.publish(remote, code, table, tmp.newFolder())

    private fun saved(bytes: ByteArray): File = tmp.newFile().apply { writeBytes(bytes) }

    private fun entryBytes(zip: ByteArray, name: String): ByteArray? =
        ZipFile(saved(zip)).use { z -> z.getEntry(name)?.let { e -> z.getInputStream(e).use { it.readBytes() } } }

    private fun indexEntry(remote: FakeRemote): IndexEntry? =
        Index.entryOf(remote.files[indexPath]?.toString(Charsets.UTF_8), code)

    @Test
    fun publishAddsTableAndListsVersion() {
        val remote = staged()
        val table = table(1)
        publish(remote, table)

        assertEquals(setOf(zipPath, indexPath), remote.files.keys)
        val zipBytes = remote.files.getValue(zipPath)
        val zipFile = saved(zipBytes)

        ZipFile(zipFile).use { z ->
            val entries = z.entries().toList()
            assertEquals(
                listOf("base.apk", "bundle-note.json", "name-table.json", "split_config.arm64_v8a.apk"),
                entries.map { it.name },
            )
            for (e in entries) {
                assertNull("extra field on ${e.name}", e.extra)
                assertEquals(Repacker.FIXED_TIME, e.timeLocal)
            }
        }
        assertArrayEquals(table.readBytes(), entryBytes(zipBytes, "name-table.json"))

        val note = JSONObject(String(entryBytes(zipBytes, "bundle-note.json")!!, Charsets.UTF_8))
        assertEquals(1, note.getInt("schema"))
        assertEquals(1, note.getInt("tableRevision"))
        assertEquals(code, note.getLong("versionCode"))
        assertEquals("26.0.1", note.getString("versionName"))
        val files = note.getJSONArray("files")
        val listed = (0 until files.length()).associate {
            files.getJSONObject(it).getString("name") to files.getJSONObject(it).getString("sha256")
        }
        assertEquals(listOf("base.apk", "name-table.json", "split_config.arm64_v8a.apk"), listed.keys.toList())
        for ((name, sha) in listed) assertEquals(name, ApkFacts.sha256Hex(saved(entryBytes(zipBytes, name)!!)), sha)

        val expected = IndexEntry("26.0.1", code, "grindr-149389.zip", zipBytes.size.toLong(), ApkFacts.sha256Hex(zipFile), 1)
        assertEquals(Index.write(listOf(expected)), remote.files.getValue(indexPath).toString(Charsets.UTF_8))
    }

    @Test
    fun failedUploadLeavesIndexUnchanged() {
        // A first version: its zip upload dies, so nothing is published and the staged copy stays.
        val fresh = staged()
        val freshBefore = fresh.snapshot()
        fresh.failOnUpload(1)
        assertThrows(IOException::class.java) { publish(fresh, table(1)) }
        assertEquals(freshBefore, fresh.snapshot())
        assertFalse(fresh.exists(indexPath))

        // A published version: a new revision whose zip upload dies, then one whose rename dies.
        val remote = staged()
        publish(remote, table(1))
        val before = remote.snapshot()

        remote.failOnUpload(1)
        assertThrows(IOException::class.java) { publish(remote, table(2, marker = "tk.b")) }
        assertEquals(before, remote.snapshot())

        remote.failOnRename(1)
        assertThrows(IOException::class.java) { publish(remote, table(2, marker = "tk.b")) }
        assertEquals(before, remote.snapshot())

        // The zip goes in but the index upload dies: the old index stays whole and no temp file is left.
        remote.failOnUpload(2)
        assertThrows(IOException::class.java) { publish(remote, table(2, marker = "tk.b")) }
        assertArrayEquals(before.getValue(indexPath).toByteArray(), remote.files.getValue(indexPath))
        assertTrue(remote.files.keys.none { it.endsWith(".tmp") })

        // Running the same publish again finishes the job.
        publish(remote, table(2, marker = "tk.b"))
        val entry = indexEntry(remote)!!
        assertEquals(2, entry.tableRevision)
        assertEquals(ApkFacts.sha256Hex(saved(remote.files.getValue(zipPath))), entry.sha256)
    }

    @Test
    fun republishWithHigherRevisionReplaces() {
        val remote = staged()
        publish(remote, table(1))
        val newer = table(2, marker = "tk.b")
        publish(remote, newer)

        assertEquals(setOf(zipPath, indexPath), remote.files.keys)
        val zipBytes = remote.files.getValue(zipPath)
        assertArrayEquals(newer.readBytes(), entryBytes(zipBytes, "name-table.json"))
        val note = JSONObject(String(entryBytes(zipBytes, "bundle-note.json")!!, Charsets.UTF_8))
        assertEquals(2, note.getInt("tableRevision"))

        val versions = JSONObject(remote.files.getValue(indexPath).toString(Charsets.UTF_8)).getJSONArray("versions")
        assertEquals(1, versions.length())
        val entry = indexEntry(remote)!!
        assertEquals(2, entry.tableRevision)
        assertEquals(zipBytes.size.toLong(), entry.size)
        assertEquals(ApkFacts.sha256Hex(saved(zipBytes)), entry.sha256)
    }

    @Test
    fun sameRevisionDifferentTableIsRefused() {
        val remote = staged()
        publish(remote, table(1))
        val before = remote.snapshot()

        val e = assertThrows(BundleRejected::class.java) { publish(remote, table(1, marker = "tk.b")) }
        assertEquals("This table changed but its revision didn't; raise \"revision\"", e.message)
        assertEquals(before, remote.snapshot())
    }

    @Test
    fun lowerRevisionIsRefused() {
        val remote = staged()
        publish(remote, table(2))
        val before = remote.snapshot()

        val e = assertThrows(BundleRejected::class.java) { publish(remote, table(1)) }
        assertEquals("This table's revision is lower than the published one (2); raise \"revision\"", e.message)
        assertEquals(before, remote.snapshot())
    }

    @Test
    fun samePublishTwiceChangesNothing() {
        val remote = staged()
        val table = table(1)
        publish(remote, table)
        val before = remote.snapshot()
        remote.changes.clear()

        publish(remote, table)
        assertEquals(before, remote.snapshot())
        assertEquals(emptyList<String>(), remote.changes)
    }

    @Test
    fun publishIsByteIdentical() {
        val first = FakeRemote()
        val second = FakeRemote()
        val zip = bundleZip()
        Publish.stage(first, zip, code)
        Publish.stage(second, zip, code)
        val table = table(1)
        publish(first, table)
        publish(second, table)
        assertEquals(first.snapshot(), second.snapshot())
    }

    @Test
    fun tableForOtherVersionIsRefused() {
        val remote = staged()
        val before = remote.snapshot()
        remote.changes.clear()

        val e = assertThrows(BundleRejected::class.java) { publish(remote, table(1, versionCode = 149390)) }
        assertEquals("This table is for Grindr 149390, not 149389", e.message)
        assertEquals(before, remote.snapshot())
        assertEquals(emptyList<String>(), remote.changes)
    }

    @Test
    fun tableWithCoreNamesMissingIsRefused() {
        // A core name that was not found, and one that changed: either way the mod can't start on this version.
        for (status in listOf("unresolved", "changed")) {
            val remote = staged()
            val before = remote.snapshot()
            remote.changes.clear()

            val e = assertThrows(BundleRejected::class.java) { publish(remote, table(1, coreStatus = status)) }
            assertEquals(
                "This Grindr version (26.0.1, 149389) isn't ready yet: some names the mod needs to start are missing.",
                e.message,
            )
            assertEquals(before, remote.snapshot())
            assertEquals(emptyList<String>(), remote.changes)
        }

        // Refused before the server is even asked whether anything is staged.
        val empty = FakeRemote()
        val e = assertThrows(BundleRejected::class.java) { publish(empty, table(1, coreStatus = "unresolved")) }
        assertTrue(e.message, e.message!!.contains("isn't ready yet"))
        assertTrue(empty.files.isEmpty())
    }

    @Test
    fun coreNamesMissingExitsWith2() {
        val remote = staged()
        val before = remote.snapshot()
        val table = table(1, coreStatus = "unresolved")
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val saved = openRemote
        val exit = try {
            openRemote = { remote }
            PrintStream(out, true, "UTF-8").use { o ->
                PrintStream(err, true, "UTF-8").use { e ->
                    runCli(listOf("publish", "--version-code", "149389", "--table", table.path), o, e)
                }
            }
        } finally {
            openRemote = saved
        }
        assertEquals(EXIT_REFUSED, exit)
        assertEquals(
            "This Grindr version (26.0.1, 149389) isn't ready yet: some names the mod needs to start are missing.",
            err.toString("UTF-8").trim(),
        )
        assertEquals("", out.toString("UTF-8"))
        assertEquals(before, remote.snapshot())
    }

    @Test
    fun nothingStagedIsRefused() {
        val remote = FakeRemote()
        val e = assertThrows(BundleRejected::class.java) { publish(remote, table(1)) }
        assertEquals("Nothing staged for 149389; fetch it first", e.message)
        assertTrue(remote.files.isEmpty())
    }

    @Test
    fun stageRefusesBundleForOtherVersion() {
        val remote = FakeRemote()
        val e = assertThrows(BundleRejected::class.java) { Publish.stage(remote, bundleZip(149390), code) }
        assertEquals("This bundle is for Grindr 149390, not 149389", e.message)
        assertTrue(remote.files.isEmpty())
    }

    @Test
    fun stageUploadsUnderTheStagingFolderOnly() {
        val zip = bundleZip()
        val remote = FakeRemote()
        Publish.stage(remote, zip, code)
        assertEquals(setOf(stagedPath), remote.files.keys)
        assertArrayEquals(zip.readBytes(), remote.files.getValue(stagedPath))
    }

    @Test
    fun missingSettingNamesOnlyTheVariable() {
        val secret = "host-value-that-must-not-show"
        val e = assertThrows(IllegalStateException::class.java) {
            SftpRemote.fromEnv(mapOf("GRINDR_SFTP_HOST" to secret, "GRINDR_SFTP_PORT" to "22"))
        }
        assertEquals("Missing setting GRINDR_SFTP_USER", e.message)
    }

    @Test
    fun unusableKnownHostsIsRefusedBeforeConnecting() {
        val values = mapOf(
            "GRINDR_SFTP_HOST" to "127.0.0.1",
            "GRINDR_SFTP_PORT" to "1",
            "GRINDR_SFTP_USER" to "user-value",
            "GRINDR_SFTP_KEY" to "key-value-that-must-not-show",
            "GRINDR_SFTP_KNOWN_HOSTS" to "known-hosts-value-that-must-not-show",
            "GRINDR_SFTP_ROOT" to "/root-value",
        )
        val e = assertThrows(IllegalStateException::class.java) { SftpRemote.fromEnv(values) }
        assertEquals("GRINDR_SFTP_KNOWN_HOSTS has no usable host key line", e.message)
        for (v in values.values) assertFalse(e.message!!.contains(v))
    }
}
