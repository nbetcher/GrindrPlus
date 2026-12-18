package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.BundleRejected
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class IndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sha(c: Char) = c.toString().repeat(64)

    private fun entry(code: Long, revision: Int = 1, sha: String = sha('a')) =
        IndexEntry("26.0.$code", code, Index.zipName(code, revision), 1000 + code, sha, revision)

    private fun codes(index: String): List<Long> {
        val versions = JSONObject(index).getJSONArray("versions")
        return (0 until versions.length()).map { versions.getJSONObject(it).getLong("versionCode") }
    }

    @Test
    fun addKeepsSortedAndReplacesSameCode() {
        var index = Index.add(null, entry(300))
        index = Index.add(index, entry(100))
        index = Index.add(index, entry(200))
        index = Index.add(index, entry(100, revision = 2, sha = sha('b')))

        assertEquals(listOf(100L, 200L, 300L), codes(index))
        val first = JSONObject(index).getJSONArray("versions").getJSONObject(0)
        assertEquals(sha('b'), first.getString("sha256"))
        assertEquals(2, first.getInt("tableRevision"))
        assertEquals("grindr-100-r2.zip", first.getString("file"))
        assertEquals(1100L, first.getLong("size"))
        assertEquals("26.0.100", first.getString("versionName"))
        assertEquals(2, JSONObject(index).getInt("schema"))

        // Canonical: the same list always gives the same text, whatever order it was built in.
        val other = listOf(entry(200), entry(300), entry(100, revision = 2, sha = sha('b')))
            .fold(null as String?) { acc, e -> Index.add(acc, e) }
        assertEquals(index, other)
        assertTrue(index.endsWith("}\n"))
    }

    @Test
    fun sameEntryTwiceChangesNothing() {
        val index = Index.add(null, entry(100))
        assertEquals(index, Index.add(index, entry(100)))
    }

    @Test
    fun lowerRevisionIsRefused() {
        val index = Index.add(null, entry(100, revision = 3))
        val e = assertThrows(BundleRejected::class.java) { Index.add(index, entry(100, revision = 2)) }
        assertEquals(
            "Grindr 100 is already listed with table revision 3, higher than 2; raise the table's \"revision\"",
            e.message,
        )
    }

    @Test
    fun sameFileWithOtherContentsIsRefused() {
        val index = Index.add(null, entry(100, sha = sha('a')))
        val e = assertThrows(BundleRejected::class.java) { Index.add(index, entry(100, sha = sha('c'))) }
        assertEquals("grindr-100-r1.zip is already listed with different contents; raise the table's \"revision\"", e.message)
    }

    @Test
    fun badEntriesAreRefused() {
        val wrongName = entry(100).copy(file = "grindr-100.zip")
        assertThrows(BundleRejected::class.java) { Index.add(null, wrongName) }
        val pathName = entry(100).copy(file = "../grindr-100-r1.zip")
        assertThrows(BundleRejected::class.java) { Index.add(null, pathName) }
        assertThrows(BundleRejected::class.java) { Index.add(null, entry(100).copy(sha256 = "ABC")) }
        assertThrows(BundleRejected::class.java) { Index.add(null, entry(100).copy(size = 0)) }
    }

    @Test
    fun unreadableOrOldIndexIsNotOverwritten() {
        val e = assertThrows(IllegalStateException::class.java) { Index.add("{ not json", entry(1)) }
        assertEquals("The index can't be read", e.message)
        val old = """{"schema": 1, "versions": []}"""
        val e2 = assertThrows(IllegalStateException::class.java) { Index.add(old, entry(1)) }
        assertEquals("The index has an unknown format", e2.message)
    }

    @Test
    fun entryRoundTripsThroughPrepareOutput() {
        val e = entry(149389, revision = 4)
        assertEquals(e, Index.readEntry(e.toJson()))
    }

    @Test
    fun cliAddsToNoneThenToFile() {
        val entryFile = File(tmp.root, "entry.json").apply { writeText(entry(200).toJson()) }
        val index = File(tmp.root, "index.json")
        assertEquals(EXIT_OK, cli("index-add", "--index", "none", "--entry", entryFile.path, "--out", index.path))
        val second = File(tmp.root, "entry2.json").apply { writeText(entry(100).toJson()) }
        assertEquals(EXIT_OK, cli("index-add", "--index", index.path, "--entry", second.path, "--out", index.path))
        assertEquals(listOf(100L, 200L), codes(index.readText()))

        val lower = File(tmp.root, "entry3.json").apply { writeText(entry(100, sha = sha('d')).toJson()) }
        val before = index.readText()
        assertEquals(EXIT_REFUSED, cli("index-add", "--index", index.path, "--entry", lower.path, "--out", index.path))
        assertEquals(before, index.readText())
    }

    private fun cli(vararg args: String): Int {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        return PrintStream(out, true, "UTF-8").use { o ->
            PrintStream(err, true, "UTF-8").use { e -> runCli(args.toList(), o, e) }
        }
    }
}
