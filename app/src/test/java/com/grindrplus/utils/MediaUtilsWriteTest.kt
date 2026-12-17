package com.grindrplus.utils

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class MediaUtilsWriteTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun completeWriteAppearsUnderFinalName() {
        val target = File(tempFolder.root, "videos/42.mp4")
        MediaUtils.writeFileAtomically(target) { it.write(byteArrayOf(1, 2, 3)) }

        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun failedWriteLeavesNoFinalFileAndNoTemp() {
        val target = File(tempFolder.root, "42.mp4")
        try {
            MediaUtils.writeFileAtomically(target) {
                it.write(byteArrayOf(1, 2))
                throw IOException("connection lost")
            }
            fail("expected the write to fail")
        } catch (_: IOException) {
        }

        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun failedWriteKeepsEarlierCompleteFile() {
        val target = File(tempFolder.root, "42.jpg")
        target.writeBytes(byteArrayOf(9))
        try {
            MediaUtils.writeFileAtomically(target) { throw IOException("no space") }
        } catch (_: IOException) {
        }
        assertArrayEquals(byteArrayOf(9), target.readBytes())
    }

    @Test
    fun replacesExistingFile() {
        val target = File(tempFolder.root, "42.jpg")
        target.writeBytes(byteArrayOf(9))
        MediaUtils.writeFileAtomically(target) { it.write(byteArrayOf(7, 7)) }
        assertEquals(2L, target.length())
        assertTrue(target.exists())
    }
}
