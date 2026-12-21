package com.grindrplus.manager.installation

import com.grindrplus.manager.installation.steps.AndroidAutoStep
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.TestApks
import com.reandroid.apk.ApkModule
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class AndroidAutoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The declared description's resource id, or null when the app declares none. */
    private fun declaration(apk: File): Int? = ApkModule.loadApkFile(apk).use { module ->
        module.androidManifest.applicationElement.getElements { it.name == "meta-data" }.asSequence()
            .filter { it.searchAttributeByName("name")?.valueString == AndroidAutoStep.META_DATA }
            .map { it.searchAttributeByName("resource").data }
            .toList().also { assertTrue("Declared more than once", it.size <= 1) }.singleOrNull()
    }

    @Test
    fun anApkItCannotChangeIsLeftUntouched() {
        val folder = tmp.newFolder("splitApks")
        // No resources at all, unlike the real Grindr.
        val base = TestApks.build(folder, "base.apk")
        val before = base.readBytes()

        assertThrows(IOException::class.java) { AndroidAutoStep.declare(folder) }

        assertArrayEquals(before, base.readBytes())
        assertEquals(listOf("base.apk"), folder.list()!!.sorted())
    }

    /** The real Grindr 26.0.1, when this computer has it. */
    @Test
    fun realGrindr2601GetsTheDeclarationOnce() {
        val bundle = File("..").listFiles().orEmpty()
            .firstOrNull { it.name.startsWith("com.grindrapp.android_26.0.1") && it.extension == "apkm" }
        assumeTrue("26.0.1 bundle not found", bundle != null)
        val folder = tmp.newFolder("splitApks")
        val base = File(folder, "base.apk")
        ZipFile(bundle!!).use { zip ->
            zip.getInputStream(zip.getEntry("base.apk")).use { input -> base.outputStream().use { input.copyTo(it) } }
        }
        val factsBefore = ApkFacts.of(base)
        val entriesBefore = ZipFile(base).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }
        assertEquals(null, declaration(base))

        assertTrue(AndroidAutoStep.declare(folder))

        val id = declaration(base)
        assertNotNull(id)
        ApkModule.loadApkFile(base).use { module ->
            val entry = module.tableBlock.pickOne().getEntry("", "xml", AndroidAutoStep.RESOURCE_NAME)
            assertEquals(id, entry.resourceId)
            assertEquals(AndroidAutoStep.RESOURCE_PATH, entry.resValue.valueAsString)
        }
        val entriesAfter = ZipFile(base).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }
        assertEquals(entriesBefore + AndroidAutoStep.RESOURCE_PATH, entriesAfter)
        val factsAfter = ApkFacts.of(base)
        assertEquals(factsBefore.packageName, factsAfter.packageName)
        assertEquals(factsBefore.versionCode, factsAfter.versionCode)

        val once = base.readBytes()
        assertFalse(AndroidAutoStep.declare(folder))
        assertArrayEquals(once, base.readBytes())
        System.getenv("KEEP_PATCHED_APK")?.let { base.copyTo(File(it), overwrite = true) }
    }
}
