package com.grindrplus.hooks.albums

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AlbumMediaStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun bytes(n: Int) = ByteArray(n) { 7 }.inputStream()

    @Test fun store_writeThenHas() {
        val store = AlbumMediaStore(tmp.root)
        assertTrue(store.write(1, 10, "full", bytes(100)))
        assertTrue(store.has(1, 10, "full"))
        assertFalse(store.has(1, 10, "thumb"))
        assertEquals(setOf(1L), store.savedAlbumIds())
    }

    @Test fun store_rejectsOversizeAndKeepsNothing() {
        val store = AlbumMediaStore(tmp.root, maxFileBytes = 50)
        assertFalse(store.write(1, 10, "full", bytes(100)))
        assertFalse(store.has(1, 10, "full"))
        assertEquals(emptySet<Long>(), store.savedAlbumIds())
    }

    @Test fun store_albumIdsWithCountsOnlyThatPart() {
        val store = AlbumMediaStore(tmp.root, maxFileBytes = 50)
        store.write(1, 10, "thumb", bytes(10))
        store.write(1, 10, "full", bytes(100)) // oversize: marker only
        store.write(2, 20, "full", bytes(10))
        assertEquals(setOf(2L), store.albumIdsWith("full"))
        assertEquals(setOf(1L), store.albumIdsWith("thumb"))
        assertEquals(setOf(1L, 2L), store.savedAlbumIds())
    }

    @Test fun store_hasFolderUntilPurged() {
        val store = AlbumMediaStore(tmp.root)
        assertFalse(store.hasFolder(1))
        store.write(1, 10, "full", bytes(10))
        assertTrue(store.hasFolder(1))
        store.purge(1)
        assertFalse(store.hasFolder(1))
    }

    @Test fun store_rejectsEmpty() {
        val store = AlbumMediaStore(tmp.root)
        assertFalse(store.write(1, 10, "full", bytes(0)))
        assertFalse(store.has(1, 10, "full"))
    }

    @Test fun store_purgeRemovesAlbum() {
        val store = AlbumMediaStore(tmp.root)
        store.write(1, 10, "full", bytes(10))
        store.write(2, 20, "full", bytes(10))
        store.purge(1)
        assertFalse(store.has(1, 10, "full"))
        assertEquals(setOf(2L), store.savedAlbumIds())
    }

    @Test fun store_oversizeIsRememberedAndNotCountedAsSaved() {
        val store = AlbumMediaStore(tmp.root, maxFileBytes = 50)
        assertFalse(store.isTooLarge(1, 10, "full"))
        assertFalse(store.write(1, 10, "full", bytes(100)))
        assertTrue(store.isTooLarge(1, 10, "full"))
        assertFalse(store.isTooLarge(1, 10, "thumb"))
        assertFalse(store.has(1, 10, "full"))
        assertEquals(emptySet<Long>(), store.savedAlbumIds())

        store.markTooLarge(2, 20, "full")
        assertTrue(store.isTooLarge(2, 20, "full"))
        assertEquals(emptySet<Long>(), store.savedAlbumIds())
    }

    @Test fun store_writeKeepsNothingWhenNoLongerWanted() {
        val store = AlbumMediaStore(tmp.root)
        assertFalse(store.write(1, 10, "full", bytes(100)) { false })
        assertFalse(store.has(1, 10, "full"))

        // Wanted when the download starts, purged before it is kept.
        var wanted = true
        val input = object : java.io.InputStream() {
            private var left = 100
            override fun read(): Int {
                if (left == 0) {
                    wanted = false
                    return -1
                }
                left--
                return 7
            }
        }
        assertFalse(store.write(1, 11, "full", input) { wanted })
        assertFalse(store.has(1, 11, "full"))
        assertEquals(emptySet<Long>(), store.savedAlbumIds())
    }

    @Test fun store_oversizeNotMarkedWhenNoLongerWanted() {
        val store = AlbumMediaStore(tmp.root, maxFileBytes = 50)
        var wanted = true
        val input = object : java.io.InputStream() {
            override fun read(): Int {
                wanted = false
                return 7
            }
        }
        assertFalse(store.write(1, 10, "full", input) { wanted })
        assertFalse(store.isTooLarge(1, 10, "full"))
    }

    @Test fun store_retainOnlyDeletesRemovedItems() {
        val store = AlbumMediaStore(tmp.root, maxFileBytes = 50)
        store.write(1, 10, "full", bytes(10))
        store.write(1, 10, "thumb", bytes(10))
        store.write(1, 11, "full", bytes(10))
        store.write(1, 12, "full", bytes(100)) // oversize: marker only
        store.write(2, 20, "full", bytes(10))

        store.retainOnly(1, setOf(10L))

        assertTrue(store.has(1, 10, "full"))
        assertTrue(store.has(1, 10, "thumb"))
        assertFalse(store.has(1, 11, "full"))
        assertFalse(store.isTooLarge(1, 12, "full"))
        assertTrue(store.has(2, 20, "full"))

        store.retainOnly(1, emptySet())
        assertEquals(setOf(2L), store.savedAlbumIds())
    }

    @Test fun store_trimRemovesOldestFirst() {
        val store = AlbumMediaStore(tmp.root, maxBytes = 250)
        store.write(1, 10, "full", bytes(100))
        store.file(1, 10, "full").setLastModified(1_000_000L)
        store.write(2, 20, "full", bytes(100))
        store.file(2, 20, "full").setLastModified(2_000_000L)
        store.write(3, 30, "full", bytes(100))
        store.file(3, 30, "full").setLastModified(3_000_000L)
        store.trim()
        assertFalse(store.has(1, 10, "full"))
        assertTrue(store.has(2, 20, "full"))
        assertTrue(store.has(3, 30, "full"))
        assertEquals(setOf(2L, 3L), store.savedAlbumIds())
    }
}
