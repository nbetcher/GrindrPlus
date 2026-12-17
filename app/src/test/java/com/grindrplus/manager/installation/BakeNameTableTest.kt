package com.grindrplus.manager.installation

import com.grindrplus.core.grindr.NameTableLoader
import com.grindrplus.manager.installation.steps.BakeNameTableStep
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.common.TestApks
import com.grindrplus.tools.common.TestKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class BakeNameTableTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val code = 149389L
    private val name = "26.0.1"

    private fun table(versionCode: Long): String = CanonicalJson.write(
        mapOf(
            "entries" to emptyMap<String, Any>(),
            "features" to emptyMap<String, Any>(),
            "grindr" to mapOf(
                "certSha1" to TestApks.sha1(TestKey.A),
                "versionCode" to versionCode,
                "versionName" to name,
            ),
            "revision" to 1,
            "scanner" to "0.1.0",
            "schema" to 1,
        )
    )

    private fun assetBytes(apk: File): ByteArray? = ZipFile(apk).use { zip ->
        zip.getEntry("assets/" + NameTableLoader.BAKED_ASSET)?.let { entry ->
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    @Test
    fun addsTableAsset() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", versionName = name, versionCode = code)
        val json = table(code)

        BakeNameTableStep.bake(folder, { json })

        val bytes = assetBytes(base)
        assertNotNull(bytes)
        assertArrayEquals(json.toByteArray(Charsets.UTF_8), bytes)
        // Only base.apk is left in the folder: the temp file is gone.
        assertEquals(listOf("base.apk"), folder.list()!!.sorted())
    }

    @Test
    fun refusesTableForOtherVersion() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", versionName = name, versionCode = code)
        val before = base.readBytes()

        val e = assertThrows(BundleRejected::class.java) {
            BakeNameTableStep.bake(folder, { table(code + 1) })
        }
        assertEquals("The name table is for a different Grindr version.", e.message)
        assertNull(assetBytes(base))
        assertArrayEquals(before, base.readBytes())
    }
}
