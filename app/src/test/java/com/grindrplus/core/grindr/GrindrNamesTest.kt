package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GrindrNamesTest {
    @Test
    fun missingKeyThrows() {
        assertThrows(MissingGrindrName::class.java) { GrindrNames.name("nope") }
    }

    @Test
    fun argParsesIndex() {
        GrindrNames.install(NameTable.parse(NameTableTest.EXAMPLE))
        assertEquals(4, GrindrNames.arg("ctor.distanceUiState.hidePreciseDistance"))
        assertEquals("tk.a", GrindrNames.name("albums.service"))
    }

    @Test
    fun unresolvedKeyThrows() {
        GrindrNames.install(NameTable.parse(NameTableTest.EXAMPLE))
        assertFalse(GrindrNames.has("albums.album.expiresAt"))
        assertTrue(GrindrNames.has("albums.service"))
        val error = assertThrows(MissingGrindrName::class.java) { GrindrNames.name("albums.album.expiresAt") }
        assertEquals("albums.album.expiresAt", error.key)
    }
}
