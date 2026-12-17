package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.TestApks
import com.grindrplus.tools.common.TestKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundleCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val official = TestApks.sha1(TestKey.A)

    private fun rejection(block: () -> Unit): String {
        try {
            block()
        } catch (e: BundleRejected) {
            return e.message.orEmpty()
        }
        fail("Expected the bundle to be refused")
        error("unreachable")
    }

    @Test
    fun rejectsForeignSigner() {
        val dir = tmp.newFolder("b")
        val bundle = BundleFile(listOf(
            TestApks.build(dir, "base.apk"),
            TestApks.build(dir, "split_config.arm64_v8a.apk", split = "config.arm64_v8a", key = TestKey.B),
        ))
        val message = rejection { BundleCheck.verify(bundle, null, officialSha1 = official) }
        assertTrue(message, message.startsWith("Not signed by Grindr"))
        assertEquals("Not signed by Grindr: split_config.arm64_v8a.apk", message)
    }

    @Test
    fun rejectsOtherPackage() {
        val dir = tmp.newFolder("b")
        val bundle = BundleFile(listOf(TestApks.build(dir, "base.apk", packageName = "com.example.other")))
        val message = rejection { BundleCheck.verify(bundle, null, officialSha1 = official) }
        assertEquals("Not Grindr: base.apk is com.example.other", message)
    }

    @Test
    fun rejectsWrongVersion() {
        val dir = tmp.newFolder("b")
        val bundle = BundleFile(listOf(
            TestApks.build(dir, "base.apk"),
            TestApks.build(dir, "split_config.arm64_v8a.apk", split = "config.arm64_v8a"),
        ))
        val message = rejection { BundleCheck.verify(bundle, "26.1.0", officialSha1 = official) }
        assertEquals("Asked for 26.1.0 but got 26.0.1", message)
    }

    @Test
    fun rejectsMixedVersions() {
        val dir = tmp.newFolder("b")
        val bundle = BundleFile(listOf(
            TestApks.build(dir, "base.apk"),
            TestApks.build(
                dir, "split_config.arm64_v8a.apk", versionName = "26.0.2", versionCode = 149390,
                split = "config.arm64_v8a",
            ),
        ))
        val message = rejection { BundleCheck.verify(bundle, null, officialSha1 = official) }
        assertEquals("The files are from different Grindr versions", message)
    }

    @Test
    fun rejectsMissingAbiSplit() {
        val dir = tmp.newFolder("b")
        val bundle = BundleFile(listOf(
            TestApks.build(dir, "base.apk"),
            TestApks.build(dir, "split_config.armeabi_v7a.apk", split = "config.armeabi_v7a"),
            TestApks.build(dir, "split_config.xxhdpi.apk", split = "config.xxhdpi"),
        ))
        val message = rejection { BundleCheck.verify(bundle, null, officialSha1 = official) }
        assertEquals("Missing the part for arm64-v8a phones", message)
    }

    @Test
    fun acceptsGoodBundle() {
        val dir = tmp.newFolder("b")
        val bundle = BundleFile(listOf(
            TestApks.build(dir, "base.apk"),
            TestApks.build(dir, "split_config.arm64_v8a.apk", split = "config.arm64_v8a"),
            TestApks.build(dir, "split_config.xxhdpi.apk", split = "config.xxhdpi"),
        ))
        val facts = BundleCheck.verify(bundle, "26.0.1", expectVersionCode = 149389, officialSha1 = official)
        assertEquals(BundleFacts("26.0.1", 149389), facts)
    }
}
