package com.grindrplus.manager.server

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.common.Grindr
import com.grindrplus.tools.common.TestApks
import com.grindrplus.tools.common.TestKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundleVerifierTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val official = TestApks.sha1(TestKey.A)
    private val code = 149389L
    private val name = "26.0.1"
    private val split = "split_config.arm64_v8a.apk"

    private fun table(versionCode: Long): ByteArray = CanonicalJson.write(
        mapOf(
            "entries" to emptyMap<String, Any>(),
            "features" to emptyMap<String, Any>(),
            "grindr" to mapOf("certSha1" to official, "versionCode" to versionCode, "versionName" to name),
            "revision" to 1,
            "scanner" to "0.1.0",
            "schema" to 1,
        )
    ).toByteArray(Charsets.UTF_8)

    private fun sha256(bytes: ByteArray): String {
        val f = tmp.newFile()
        f.writeBytes(bytes)
        return ApkFacts.sha256Hex(f)
    }

    /**
     * Builds a bundle zip the way the publisher does: base + one split, the note and (optionally)
     * the table. [splitKey] signs the split; [tableCode] goes into the table.
     */
    private fun bundle(
        splitKey: TestKey = TestKey.A,
        tableCode: Long? = code,
        tamperAfterNote: Boolean = false,
        unlisted: Map<String, ByteArray> = emptyMap(),
    ): Pair<File, IndexEntry> {
        val apkDir = tmp.newFolder()
        val base = TestApks.build(apkDir, "base.apk", versionName = name, versionCode = code, key = TestKey.A)
        val splitApk = TestApks.build(
            apkDir, split, versionName = name, versionCode = code, split = "config.arm64_v8a", key = splitKey,
        )
        val contents = sortedMapOf(
            "base.apk" to base.readBytes(),
            split to splitApk.readBytes(),
        )
        if (tableCode != null) contents[BundleVerifier.TABLE] = table(tableCode)

        val note = CanonicalJson.write(
            mapOf(
                "files" to contents.map { (n, bytes) -> mapOf("name" to n, "sha256" to sha256(bytes)) },
                "schema" to 1,
                "tableRevision" to if (tableCode != null) 1 else 0,
                "versionCode" to code,
                "versionName" to name,
            )
        ).toByteArray(Charsets.UTF_8)
        if (tamperAfterNote) contents[split] = contents.getValue(split) + byteArrayOf(0)
        contents[BundleVerifier.NOTE] = note
        contents.putAll(unlisted)

        val zip = File(tmp.newFolder(), "grindr-$code.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((n, bytes) in contents) {
                out.putNextEntry(ZipEntry(n).apply { time = 315532800000L })
                out.write(bytes)
                out.closeEntry()
            }
        }
        val entry = IndexEntry(
            versionName = name,
            versionCode = code,
            file = zip.name,
            size = zip.length(),
            sha256 = ApkFacts.sha256Hex(zip),
            tableRevision = 1,
        )
        return zip to entry
    }

    private fun rejection(zip: File, entry: IndexEntry): String =
        assertThrows(BundleRejected::class.java) {
            BundleVerifier.verify(zip, entry, File(tmp.root, "work"), officialSha1 = official)
        }.message.orEmpty()

    @Test
    fun rejectsChecksumMismatch() {
        val (zip, entry) = bundle()
        val wrong = entry.copy(sha256 = "0".repeat(64))
        assertEquals("The download is damaged; try again", rejection(zip, wrong))
    }

    @Test
    fun rejectsSizeMismatch() {
        val (zip, entry) = bundle()
        // Right checksum, wrong size: still refused.
        assertEquals("The download is damaged; try again", rejection(zip, entry.copy(size = entry.size + 1)))
        assertEquals("The download is damaged; try again", rejection(zip, entry.copy(size = entry.size - 1)))
    }

    @Test
    fun rejectsZipGrownAfterListing() {
        val (zip, entry) = bundle()
        zip.appendBytes(byteArrayOf(0))
        assertEquals("The download is damaged; try again", rejection(zip, entry))
    }

    @Test
    fun rejectsFileNotMatchingNote() {
        val (zip, entry) = bundle(tamperAfterNote = true)
        assertEquals("A file in the download is damaged: $split", rejection(zip, entry))
    }

    @Test
    fun rejectsForeignSigner() {
        val (zip, entry) = bundle(splitKey = TestKey.B)
        assertEquals("Not signed by Grindr: $split", rejection(zip, entry))
    }

    @Test
    fun rejectsTableVersionMismatch() {
        val (zip, entry) = bundle(tableCode = code + 1)
        assertEquals("The name table is for a different Grindr version", rejection(zip, entry))
    }

    @Test
    fun rejectsMissingTable() {
        val (zip, entry) = bundle(tableCode = null)
        assertEquals("This download has no name table", rejection(zip, entry))
    }

    @Test
    fun acceptsGoodBundle() {
        val (zip, entry) = bundle()
        val work = File(tmp.root, "work")

        val result = BundleVerifier.verify(zip, entry, work, officialSha1 = official)

        assertEquals(name, result.versionName)
        assertEquals(code, result.versionCode)
        assertEquals(String(table(code), Charsets.UTF_8), result.tableJson)
        assertEquals(BundleVerifier.folderFor(work, code), result.folder)
        assertTrue(File(result.folder, "base.apk").isFile)
        assertTrue(File(result.folder, split).isFile)
    }

    @Test
    fun leavesOtherFilesInWorkDirAlone() {
        val (zip, entry) = bundle()
        val work = tmp.newFolder("work")
        val keep = File(work, "keystore.jks").apply { writeText("keep me") }

        BundleVerifier.verify(zip, entry, work, officialSha1 = official)

        assertEquals("keep me", keep.readText())
    }

    @Test
    fun refusesZipInsideItsOwnUnpackFolder() {
        val (built, entry) = bundle()
        val work = File(tmp.root, "work")
        val folder = BundleVerifier.folderFor(work, code).apply { mkdirs() }
        val zip = built.copyTo(File(folder, built.name))

        rejection(zip, entry)
        assertTrue(zip.isFile)
    }

    @Test
    fun rejectsEntryLeavingTheFolder() {
        val (zip, entry) = bundle(unlisted = mapOf("../evil" to byteArrayOf(1)))
        assertEquals("The download holds a file it should not: ../evil", rejection(zip, entry))
        assertTrue(!File(tmp.root, "evil").exists())
    }

    @Test
    fun rejectsFileOutsideTheBundleFormat() {
        val (zip, entry) = bundle(unlisted = mapOf("readme.txt" to byteArrayOf(1)))
        assertEquals("The download holds a file it should not: readme.txt", rejection(zip, entry))
    }

    @Test
    fun defaultOfficialSignerIsGrindr() {
        // Test keys are not Grindr's, so the default check must refuse them.
        val (zip, entry) = bundle()
        val message = assertThrows(BundleRejected::class.java) {
            BundleVerifier.verify(zip, entry, File(tmp.root, "work"))
        }.message
        assertTrue(message.orEmpty().startsWith("Not signed by Grindr: "))
        assertTrue(Grindr.CERT_SHA1 != official)
    }
}
