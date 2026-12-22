package com.grindrplus.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageCleanUpTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun File.put(path: String, size: Int = 10) = File(this, path).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(size))
    }

    @Test
    fun removesFreshInstallFilesButNoKeyAndNotThePickedDownload() {
        val install = tmp.newFolder("install")
        val files = tmp.newFolder("files")
        install.put("splitApks/res/layout/a.xml")
        install.put("LSPatchOutput/base.apk")
        install.put("verify/verify-149389/base.apk")
        install.put("grindr-149389.zip")
        install.put("grindr-140000.zip")
        install.put("grindr-custom.zip")
        install.put("grindr-201109.zip.part")
        install.put("mod-149389.zip")
        install.put("mod-149389.zip.tmp")
        files.put("grindr-old.zip")
        val keep = listOf(
            "keystore.jks", "keystore.jks.tmp", "keystore.jks.damaged-1", "known_signing_keys.txt", "grindrplus.json",
        )
        keep.forEach { files.put(it) }

        val freed = StorageUtils.cleanUpPrivateFiles(install, files, keepVersion = "149389")

        assertEquals(listOf("grindr-149389.zip"), install.list()!!.toList())
        assertEquals(keep.sorted(), files.list()!!.sorted())
        assertEquals(90L, freed)
    }

    @Test
    fun saysNothingWasFreedWhenThereWasNothing() {
        assertEquals(0L, StorageUtils.cleanUpPrivateFiles(tmp.newFolder("install"), tmp.newFolder("files"), null))
    }
}
