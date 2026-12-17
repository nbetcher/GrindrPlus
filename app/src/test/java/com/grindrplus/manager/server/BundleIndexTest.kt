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
    fun rejectsOtherSchema() {
        val json = """{ "schema": 2, "versions": [ ${entry(149389, "26.0.1")} ] }"""
        assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(json) }
    }

    @Test
    fun rejectsFileNameWithFolders() {
        val json = """
            { "schema": 1, "versions": [ {
              "file": "../staging/grindr-1.zip", "sha256": "00", "size": 1,
              "tableRevision": 1, "versionCode": 1, "versionName": "1"
            } ] }
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(json) }
    }

    @Test
    fun rejectsEscapedFileName() {
        val json = """
            { "schema": 1, "versions": [ {
              "file": "%2e%2e%2fstaging%2fgrindr-1.zip", "sha256": "00", "size": 1,
              "tableRevision": 1, "versionCode": 1, "versionName": "1"
            } ] }
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) { BundleIndex.parse(json) }
    }
}
