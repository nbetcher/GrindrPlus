package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.sources.ApkeepSource
import com.grindrplus.tools.common.TestApks
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ApkeepSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun latestPicksHighestVersion() {
        val exec = FakeExec { "26.9.1\n26.28.0\n26.10.0" }
        assertEquals("26.28.0", ApkeepSource.latestVersionName(exec))
        assertEquals(listOf("apkeep", "-l", "-a", "com.grindrapp.android", "-d", "apk-pure"), exec.calls.single())
    }

    @Test
    fun latestIgnoresOtherText() {
        val exec = FakeExec { "Versions available for com.grindrapp.android on APKPure:\n| 26.9.1, 26.28.0, 26.10.0\n" }
        assertEquals("26.28.0", ApkeepSource.latestVersionName(exec))
    }

    @Test
    fun fetchOpensTheDownloadedFile() {
        val exec = FakeExec { cmd ->
            val dir = File(cmd.last())
            TestApks.build(dir, "com.grindrapp.android@26.0.1.apk")
            ""
        }
        val bundle = ApkeepSource("26.0.1", exec).fetch(tmp.newFolder("work"))
        assertEquals(listOf("com.grindrapp.android@26.0.1.apk"), bundle.apks.map { it.name })
        assertEquals(
            listOf("apkeep", "-a", "com.grindrapp.android@26.0.1", "-d", "apk-pure", "-o", "acknowledge_dangers=true"),
            exec.calls.single().dropLast(1),
        )
    }

    @Test
    fun missingVersionNamesWhatApkPureHas() {
        val exec = FakeExec { cmd -> if ("-l" in cmd) "26.29.0\n26.28.1\n26.0.1" else "" }
        val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            ApkeepSource("26.28.0", exec).fetch(tmp.newFolder("work"))
        }
        assertEquals(
            "Grindr 26.28.0 could not be downloaded: APKPure doesn't list it (its newest: 26.29.0, 26.28.1, 26.0.1)",
            e.message,
        )
    }

    @Test
    fun listedButNotSavedGivesApkeepsLastWords() {
        val exec = FakeExec { cmd -> if ("-l" in cmd) "26.28.0" else "Downloading com.grindrapp.android...\nFailed: no XAPK for arm64-v8a\n" }
        val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            ApkeepSource("26.28.0", exec).fetch(tmp.newFolder("work"))
        }
        assertEquals(
            "Grindr 26.28.0 could not be downloaded: apkeep said: Downloading com.grindrapp.android... / Failed: no XAPK for arm64-v8a",
            e.message,
        )
    }
}
