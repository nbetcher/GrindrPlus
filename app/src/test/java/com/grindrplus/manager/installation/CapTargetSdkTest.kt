package com.grindrplus.manager.installation

import com.grindrplus.manager.installation.steps.CapTargetSdkStep
import com.grindrplus.tools.common.TestApks
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class CapTargetSdkTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun android17TargetIsLoweredTo36() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", versionName = "26.28.0", versionCode = 201109, targetSdk = 37)

        assertEquals(37, CapTargetSdkStep.cap(folder))

        assertEquals(36, CapTargetSdkStep.targetSdkOf(base))
        // Only base.apk is left: the temp file is gone.
        assertEquals(listOf("base.apk"), folder.list()!!.sorted())
    }

    @Test
    fun olderTargetIsLeftUntouched() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", targetSdk = 35)
        val before = base.readBytes()

        assertNull(CapTargetSdkStep.cap(folder))

        assertArrayEquals(before, base.readBytes())
    }

    @Test
    fun target36IsLeftUntouched() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", targetSdk = 36)
        val before = base.readBytes()

        assertNull(CapTargetSdkStep.cap(folder))

        assertArrayEquals(before, base.readBytes())
    }

    /** The real Grindr 26.28.0 (targets 37), when this computer has the bundle: lowered to 36, nothing else changed. */
    @Test
    fun realGrindr26280IsLoweredTo36() {
        val bundle = File("D:/Nearby Sharing/Grindr_26.28.0.aspk")
        assumeTrue("26.28.0 sample bundle not found", bundle.isFile)
        val folder = tmp.newFolder("splitApks")
        val base = File(folder, "base.apk")
        ZipFile(bundle).use { zip -> zip.getInputStream(zip.getEntry("base.apk")).use { input -> base.outputStream().use { input.copyTo(it) } } }
        assertEquals(37, CapTargetSdkStep.targetSdkOf(base))

        assertEquals(37, CapTargetSdkStep.cap(folder))

        assertEquals(36, CapTargetSdkStep.targetSdkOf(base))
        val facts = com.grindrplus.tools.common.ApkFacts.of(base)
        assertEquals("com.grindrapp.android", facts.packageName)
        assertEquals(201109L, facts.versionCode)
    }
}
