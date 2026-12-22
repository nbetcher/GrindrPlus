package com.grindrplus.manager.installation

import com.grindrplus.manager.installation.steps.SelectSplitsStep
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.TestApks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StandardNamesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun splitsIn(folder: File) = folder.listFiles()!!.associate { it.name to ApkFacts.of(it).split }

    @Test
    fun xapkNamesBecomeTheUsualOnes() {
        val folder = tmp.newFolder("splitApks")
        TestApks.build(folder, "com.grindrapp.android.apk")
        TestApks.build(folder, "config.arm64_v8a.apk", split = "config.arm64_v8a")

        SelectSplitsStep.useStandardNames(folder, splitsIn(folder))

        assertEquals(
            mapOf("base.apk" to null, "split_config.arm64_v8a.apk" to "config.arm64_v8a"),
            splitsIn(folder),
        )
    }

    @Test
    fun usualNamesStay() {
        val folder = tmp.newFolder("splitApks")
        TestApks.build(folder, "base.apk")
        TestApks.build(folder, "split_config.de.apk", split = "config.de")

        SelectSplitsStep.useStandardNames(folder, splitsIn(folder))

        assertEquals(listOf("base.apk", "split_config.de.apk"), folder.list()!!.sorted())
    }

    @Test
    fun neverReplacesAnotherPart() {
        val folder = tmp.newFolder("splitApks")
        TestApks.build(folder, "base.apk")
        TestApks.build(folder, "other.apk")

        assertThrows(IOException::class.java) { SelectSplitsStep.useStandardNames(folder, splitsIn(folder)) }

        assertEquals(listOf("base.apk", "other.apk"), folder.list()!!.sorted())
    }
}
