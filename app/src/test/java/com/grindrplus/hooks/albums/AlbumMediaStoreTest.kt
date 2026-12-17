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
