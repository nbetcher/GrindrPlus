package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

class GrindrNamesTest {
    @After
    fun reset() {
        GrindrNames.resetForTest()
    }

    @Test
    fun missingKeyThrows() {
        GrindrNames.install(NameTable.parse(NameTableTest.EXAMPLE))
        assertThrows(MissingGrindrName::class.java) { GrindrNames.name("nope") }
    }

    @Test
    fun noTableThrowsAndHasNothing() {
        GrindrNames.resetForTest()
        assertNull(GrindrNames.table)
        assertThrows(MissingGrindrName::class.java) { GrindrNames.name("albums.service") }
        assertThrows(MissingGrindrName::class.java) { GrindrNames.arg("ctor.distanceUiState.hidePreciseDistance") }
        assertFalse(GrindrNames.has("albums.service"))
    }

    @Test
    fun argParsesIndex() {
        GrindrNames.install(NameTable.parse(NameTableTest.EXAMPLE))
        assertEquals(4, GrindrNames.arg("ctor.distanceUiState.hidePreciseDistance"))
        assertEquals("tk.a", GrindrNames.name("albums.service"))
    }

    @Test
    fun firstResolvedFollowsOrder() {
        GrindrNames.install(NameTable.parse(NameTableTest.EXAMPLE))
        val first = "albums.service"
        val second = "ctor.distanceUiState.hidePreciseDistance"
        val unresolved = "albums.album.expiresAt"

        // both resolved: the first one given wins, in either order
        assertEquals(first, GrindrNames.firstResolved(first, second))
        assertEquals(second, GrindrNames.firstResolved(second, first))
        // first not resolved: the next one
        assertEquals(first, GrindrNames.firstResolved(unresolved, first))
        assertEquals(second, GrindrNames.firstResolved("not.in.table", unresolved, second))
        // none resolved
        assertNull(GrindrNames.firstResolved(unresolved, "not.in.table"))
        assertNull(GrindrNames.firstResolved())

        GrindrNames.resetForTest()
        assertNull(GrindrNames.firstResolved(first, second))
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
