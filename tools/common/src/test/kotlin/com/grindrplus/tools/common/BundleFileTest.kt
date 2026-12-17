package com.grindrplus.tools.common

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundleFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zipOf(out: File, files: Map<String, ByteArray>): File {
        ZipOutputStream(out.outputStream()).use { zip ->
            files.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return out
    }

    @Test
    fun opensBundleAndFindsBase() {
        val src = tmp.newFolder("src")
        val base = TestApks.build(src, "base.apk")
        val split = TestApks.build(src, "split_config.arm64_v8a.apk", split = "config.arm64_v8a")
        val bundle = zipOf(
            File(tmp.root, "g.apkm"),
            mapOf("split_config.arm64_v8a.apk" to split.readBytes(), "base.apk" to base.readBytes(), "icon.png" to byteArrayOf(1)),
        )
        val opened = BundleFile.open(bundle, tmp.newFolder("work"))
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk"), opened.apks.map { it.name })
        assertEquals("base.apk", opened.base().name)
    }

    @Test
    fun baseFoundByManifestNotName() {
        val src = tmp.newFolder("src")
        val base = TestApks.build(src, "com.grindrapp.android.apk")
        val split = TestApks.build(src, "config.arm64_v8a.apk", split = "config.arm64_v8a")
        val bundle = zipOf(
            File(tmp.root, "g.xapk"),
            mapOf("com.grindrapp.android.apk" to base.readBytes(), "config.arm64_v8a.apk" to split.readBytes()),
        )
        assertEquals("com.grindrapp.android.apk", BundleFile.open(bundle, tmp.newFolder("work")).base().name)
    }
}
