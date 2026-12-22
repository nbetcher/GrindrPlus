package com.grindrplus.manager.utils

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.cert.Certificate

class SigningKeyFilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var files: File
    private lateinit var cache: File
    private lateinit var keys: SigningKeyFiles

    @Before
    fun setUp() {
        files = tmp.newFolder("files")
        cache = tmp.newFolder("cache")
        keys = SigningKeyFiles(files, cache)
    }

    /** The bytes of a good key file, made somewhere else. */
    private fun goodKey(): ByteArray =
        SigningKeyFiles(tmp.newFolder(), tmp.newFolder()).run {
            openOrCreate()
            file.readBytes()
        }

    @Test
    fun makesAKeyOnceAndNeverChangesIt() {
        assertFalse(keys.openOrCreate())
        assertNotNull(keys.open(keys.file))
        val bytes = keys.file.readBytes()

        assertFalse(keys.openOrCreate())

        assertArrayEquals(bytes, keys.file.readBytes())
        assertEquals(listOf("keystore.jks"), files.list()!!.toList())
    }

    @Test
    fun cutOffKeyIsKeptAsideAndReplaced() {
        val cutOff = goodKey().let { it.copyOf(it.size / 2) }
        keys.file.writeBytes(cutOff)
        assertNull(keys.open(keys.file))

        assertTrue(keys.openOrCreate())

        assertNotNull(keys.open(keys.file))
        val aside = files.listFiles()!!.single { it.name.startsWith("keystore.jks.damaged-") }
        assertArrayEquals(cutOff, aside.readBytes())
    }

    @Test
    fun goodOldKeyIsUsedWhenTheMainOneIsDamaged() {
        val old = goodKey()
        File(cache, "keystore.jks").writeBytes(old)
        keys.file.writeBytes(ByteArray(0))

        assertFalse(keys.openOrCreate())

        assertArrayEquals(old, keys.file.readBytes())
        assertFalse(File(cache, "keystore.jks").exists())
        assertTrue(files.list()!!.any { it.startsWith("keystore.jks.damaged-") })
    }

    @Test
    fun oldKeyMovesOnlyWhenItWorks() {
        val old = File(cache, "keystore.jks").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        keys.moveOldKey()
        assertFalse(keys.file.exists())
        assertTrue(old.exists())

        val good = goodKey()
        old.writeBytes(good)
        keys.moveOldKey()
        assertArrayEquals(good, keys.file.readBytes())
        assertFalse(old.exists())
    }

    @Test
    fun intactKeyThatCannotBeUsedStaysInPlace() {
        val key = SigningKeyFiles(tmp.newFolder(), tmp.newFolder()).run {
            openOrCreate()
            open(file)!!
        }
        // The file's own check passes, but getting the key out of it fails, as when a phone lacks its cipher.
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("alias", key.privateKey, "another".toCharArray(), arrayOf<Certificate>(key.publicKey))
            keys.file.outputStream().use { store(it, SigningKeyFiles.PASSWORD.toCharArray()) }
        }
        val bytes = keys.file.readBytes()

        assertThrows(IOException::class.java) { keys.openOrCreate() }

        assertArrayEquals(bytes, keys.file.readBytes())
        assertEquals(listOf("keystore.jks"), files.list()!!.toList())
    }

    @Test
    fun unreadableKeyChangesNothing() {
        // A folder in its place can't be read, like a file on failing storage.
        keys.file.mkdirs()

        assertThrows(IOException::class.java) { keys.openOrCreate() }

        assertEquals(listOf("keystore.jks"), files.list()!!.toList())
        assertTrue(keys.file.isDirectory)
    }
}
