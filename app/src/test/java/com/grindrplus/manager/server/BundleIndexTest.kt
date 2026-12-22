package com.grindrplus.manager.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BundleIndexTest {
    private fun entry(code: Long, name: String) = """
        {
          "file": "grindr-$code.zip",
          "sha256": "${"AB".repeat(32)}",
          "size": 1234,
          "tableRevision": 2,
          "versionCode": $code,
          "versionName": "$name"
        }
    """.trimIndent()

    @Test
    fun parsesNewestFirst() {
        val json = """
            {
              "schema": 1,
              "versions": [
                ${entry(149389, "26.0.1")},
                ${entry(163471, "26.9.1")},
                ${entry(150000, "26.1.0")}
              ]
            }
        """.trimIndent()

        val list = BundleIndex.parse(json)

        assertEquals(listOf(163471L, 150000L, 149389L), list.map { it.versionCode })
        assertEquals(
            IndexEntry(
                versionName = "26.9.1",
                versionCode = 163471,
                file = "grindr-163471.zip",
                size = 1234,
                sha256 = "ab".repeat(32),
                tableRevision = 2,
            ),
            list.first(),
        )
    }

    @Test
    fun parsesSchema2() {
        // The layout CI publishes: canonical JSON, sorted by versionCode.
        val json = """{"schema":2,"versions":[""" +
            """{"file":"grindr-149389-r1.zip","sha256":"${"0f".repeat(32)}","size":98765432,""" +
            """"tableRevision":1,"versionCode":149389,"versionName":"26.0.1"},""" +
            """{"file":"grindr-163471-r3.zip","sha256":"${"a1".repeat(32)}","size":123,""" +
            """"tableRevision":3,"versionCode":163471,"versionName":"26.9.1"}]}"""

        val list = BundleIndex.parse(json)

        assertEquals(
            listOf(
                IndexEntry("26.9.1", 163471, "grindr-163471-r3.zip", 123, "a1".repeat(32), 3),
                IndexEntry("26.0.1", 149389, "grindr-149389-r1.zip", 98765432, "0f".repeat(32), 1),
            ),
            list,
        )
    }

    @Test
    fun parsesEmptySchema2List() {
        assertEquals(emptyList<IndexEntry>(), BundleIndex.parse("""{"schema":2,"versions":[]}"""))
    }

    @Test
    fun rejectsOtherSchema() {
        for (schema in listOf("3", "0", "-1")) {
            val json = """{ "schema": $schema, "versions": [ ${entry(149389, "26.0.1")} ] }"""
            assertThrows(schema, IllegalArgumentException::class.java) { BundleIndex.parse(json) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            BundleIndex.parse("""{ "versions": [ ${entry(149389, "26.0.1")} ] }""")
        }
    }

    @Test
    fun rejectsBadChecksumOrSize() {
        val badSha = """{ "schema": 2, "versions": [ {
            "file": "grindr-1.zip", "sha256": "abc", "size": 1,
            "tableRevision": 1, "versionCode": 1, "versionName": "1" } ] }"""
        assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(badSha) }
        val zeroSize = """{ "schema": 2, "versions": [ {
            "file": "grindr-1.zip", "sha256": "${"ab".repeat(32)}", "size": 0,
            "tableRevision": 1, "versionCode": 1, "versionName": "1" } ] }"""
        assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(zeroSize) }
    }

    @Test
    fun rejectsFileNameWithFolders() {
        val json = """
            { "schema": 1, "versions": [ {
              "file": "../staging/grindr-1.zip", "sha256": "${"ab".repeat(32)}", "size": 1,
              "tableRevision": 1, "versionCode": 1, "versionName": "1"
            } ] }
        """.trimIndent()
        val e = assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(json) }
        assertEquals("The server's version list has a bad file name", e.message)
    }

    @Test
    fun rejectsEscapedFileName() {
        val json = """
            { "schema": 1, "versions": [ {
              "file": "%2e%2e%2fstaging%2fgrindr-1.zip", "sha256": "${"ab".repeat(32)}", "size": 1,
              "tableRevision": 1, "versionCode": 1, "versionName": "1"
            } ] }
        """.trimIndent()
        val e = assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(json) }
        assertEquals("The server's version list has a bad file name", e.message)
    }
}
