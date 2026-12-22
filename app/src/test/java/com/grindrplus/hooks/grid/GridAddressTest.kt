package com.grindrplus.hooks.grid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridAddressTest {
    @Test
    fun bothGridsAreGridPaths() {
        assertTrue(GridAddress.isGridPath("/v4/cascade"))
        assertTrue(GridAddress.isGridPath("/v3/cascade"))
    }

    @Test
    fun otherPathsAreNot() {
        assertFalse(GridAddress.isGridPath("/v3/cascade/map"))
        assertFalse(GridAddress.isGridPath("/v5/cascade"))
        assertFalse(GridAddress.isGridPath("/v3/me"))
    }

    @Test
    fun shuffledRequestIsSeen() {
        fun asks(address: String) = GridAddress.settings(address)!!.let { settings -> GridAddress.asksForShuffle { settings[it] } }
        assertTrue(asks("https://example.com/v3/cascade?shuffle=true&pageNumber=1"))
        assertFalse(asks("https://example.com/v3/cascade?shuffle=false&pageNumber=1"))
        assertFalse(asks("https://example.com/v3/cascade?pageNumber=1"))
    }
}
