package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.Collections
import java.util.Enumeration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NameTableLoaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun table(versionCode: Long, revision: Int) = NameTable(
        versionName = "x",
        versionCode = versionCode,
        certSha1 = "",
        revision = revision,
        entries = emptyMap(),
        features = emptyMap()
    )

    @Test
    fun choosePrefersHigherRevision() {
        val baked = table(149389, 2)
        val builtIn = table(149389, 1)
        assertSame(baked, NameTableLoader.choose(baked, builtIn, 149389))
    }

    @Test
    fun chooseDropsOtherVersion() {
        val baked = table(1, 5)
        val builtIn = table(2, 1)
        assertSame(builtIn, NameTableLoader.choose(baked, builtIn, 2))
    }

    @Test
    fun tieGoesToBuiltIn() {
        val baked = table(149389, 3)
        val builtIn = table(149389, 3)
        assertSame(builtIn, NameTableLoader.choose(baked, builtIn, 149389))
    }

    @Test
    fun chooseReturnsNullWhenNoneMatch() {
        assertNull(NameTableLoader.choose(table(1, 1), table(2, 1), 3))
        assertNull(NameTableLoader.choose(null, null, 3))
    }

    @Test
    fun builtInFallsBackToModuleApk() {
        val apk = File(temp.root, "module.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("${NameTableLoader.BUILT_IN_DIR}149389.json"))
            zip.write(NameTableTest.EXAMPLE.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }

        val found = NameTableLoader.builtIn(149389, NoResources(), apk)
        assertNotNull(found)
        assertEquals(149389L, found!!.versionCode)
        assertEquals("tk.a", found.entries["albums.service"]!!.value)
    }

    @Test
    fun builtInIsAbsentWithoutResourceOrApk() {
        assertNull(NameTableLoader.builtIn(149389, NoResources(), null))
        assertNull(NameTableLoader.builtIn(149389, NoResources(), File(temp.root, "missing.apk")))
    }

    @Test
    fun invalidBuiltInCountsAsAbsent() {
        val apk = File(temp.root, "bad.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("${NameTableLoader.BUILT_IN_DIR}149389.json"))
            zip.write("{ not json".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        assertNull(NameTableLoader.builtIn(149389, NoResources(), apk))
    }

    /** A class loader that serves no resources at all, like the mod's loader under LSPatch. */
    private class NoResources : ClassLoader(null) {
        override fun getResource(name: String?): URL? = null
        override fun getResourceAsStream(name: String?): InputStream? = null
        override fun getResources(name: String?): Enumeration<URL> = Collections.emptyEnumeration()
    }
}
