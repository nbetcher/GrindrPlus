package com.grindrplus.hooks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Store-tab removal: 26.0.1 (roles getter present) removes position 4 whatever its label, exactly as before;
 * where the getter is gone (26.28.0) only a tab labelled "Store" is removed.
 */
class StoreTabTest {

    @Test
    fun `old path removes position 4 whatever the label`() {
        assertTrue(StoreTab.shouldRemove(true, 4, "Store"))
        assertTrue(StoreTab.shouldRemove(true, 4, "Tienda"))
        assertTrue(StoreTab.shouldRemove(true, 4, null))
    }

    @Test
    fun `old path never removes another position, even one labelled Store`() {
        assertFalse(StoreTab.shouldRemove(true, 3, "Store"))
        assertFalse(StoreTab.shouldRemove(true, -1, "Store"))
    }

    @Test
    fun `new path removes by label at any position`() {
        assertTrue(StoreTab.shouldRemove(false, 2, "Store"))
        assertTrue(StoreTab.shouldRemove(false, 5, " store "))
    }

    @Test
    fun `new path keeps tabs without the Store label, including position 4`() {
        assertFalse(StoreTab.shouldRemove(false, 4, "Inbox"))
        assertFalse(StoreTab.shouldRemove(false, 4, null))
    }
}
