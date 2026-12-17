package com.grindrplus.tools.bundler

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexTest {
    private fun entry(code: Long, revision: Int = 1, sha: String = "aa") =
        IndexEntry("26.$code", code, "grindr-$code.zip", 1000 + code, sha, revision)

    @Test
    fun upsertKeepsSortedAndReplacesSameCode() {
        var index = Index.upsert(null, entry(300))
        index = Index.upsert(index, entry(100))
        index = Index.upsert(index, entry(200))
        index = Index.upsert(index, entry(100, revision = 2, sha = "bb"))

        val versions = JSONObject(index).getJSONArray("versions")
        assertEquals(3, versions.length())
        assertEquals(listOf(100L, 200L, 300L), (0 until versions.length()).map { versions.getJSONObject(it).getLong("versionCode") })
        val first = versions.getJSONObject(0)
        assertEquals("bb", first.getString("sha256"))
        assertEquals(2, first.getInt("tableRevision"))
        assertEquals("grindr-100.zip", first.getString("file"))
        assertEquals(1100L, first.getLong("size"))
        assertEquals("26.100", first.getString("versionName"))

        assertEquals(2, Index.revisionOf(index, 100))
        assertEquals(1, Index.revisionOf(index, 300))
        assertNull(Index.revisionOf(index, 400))
        assertNull(Index.revisionOf(null, 100))

        // Canonical: the same list always gives the same text, whatever order it was built in.
        val other = listOf(entry(200), entry(300), entry(100, revision = 2, sha = "bb"))
            .fold(null as String?) { acc, e -> Index.upsert(acc, e) }
        assertEquals(index, other)
        assertEquals(1, JSONObject(index).getInt("schema"))
        assertTrue(index.endsWith("}\n"))
    }

    @Test
    fun unreadableIndexIsNotOverwritten() {
        val e = assertThrows(IllegalStateException::class.java) { Index.upsert("{ not json", entry(1)) }
        assertEquals("The server's index.json can't be read; fix or remove it by hand", e.message)
    }
}
