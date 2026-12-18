package com.grindrplus.hooks.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridDistanceOrderTest {
    /** A test tile: a name, so the output order is easy to read. */
    private fun p(name: String, meters: Double?) = GridItem.Profile(name, meters)
    private fun other(name: String) = GridItem.Other(name)

    /** Profiles named after their distance, e.g. "p1200" is 1200 m away. */
    private fun near(vararg meters: Int) = meters.map { p("p$it", it.toDouble()) }

    private fun page(number: Int?, next: Int?, items: List<GridItem<String>>?, shuffled: Boolean = false) =
        GridPage(number, next, shuffled, items)

    /** The page as shown: the new order when reordered, else the server's order. */
    private fun shown(result: GridResult<String>, sent: List<GridItem<String>>): List<String> = when (result) {
        is GridResult.Reordered -> result.items
        is GridResult.Unchanged -> sent.map { it.value }
    }

    private fun run(order: GridDistanceOrder<String>, number: Int?, next: Int?, items: List<GridItem<String>>): List<String> =
        shown(order.onPage(page(number, next, items)), items)

    @Test
    fun oddBlockIsHeldBackAndNearProfilesComeFirst() {
        val order = GridDistanceOrder<String>()
        val out = mutableListOf<List<String>>()
        // Two nearby pages, three pages of a far block, then nearby again, then the last page.
        out += run(order, 1, 2, near(100, 200, 300, 400))
        out += run(order, 2, 3, near(500, 600, 700, 800))
        out += run(order, 3, 4, near(20000, 21000, 22000, 23000))
        out += run(order, 4, 5, near(24000, 25000, 26000, 27000))
        out += run(order, 5, 6, near(28000, 29000, 30000, 31000))
        out += run(order, 6, 7, near(900, 1000, 1100, 1200))
        out += run(order, 7, null, near(1300, 1400))

        assertEquals(listOf("p100", "p200", "p300", "p400"), out[0])
        assertEquals(listOf("p500", "p600", "p700", "p800"), out[1])
        // Far pages show only their closest profile each (so the grid keeps moving); the rest are held back.
        assertEquals(listOf("p20000"), out[2])
        assertEquals(listOf("p21000"), out[3])
        assertEquals(listOf("p22000"), out[4])
        // The nearby profiles come right after, ahead of the held-back far ones.
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), out[5])
        // The last page shows its own profiles, then every held-back profile, closest first.
        assertEquals(
            listOf("p1300", "p1400") + (23000..31000 step 1000).map { "p$it" },
            out[6]
        )

        val all = out.flatten()
        val sent = (listOf(100, 200, 300, 400, 500, 600, 700, 800, 900, 1000, 1100, 1200, 1300, 1400) +
            (20000..31000 step 1000)).map { "p$it" }
        assertEquals("nothing lost, nothing shown twice", sent.sorted(), all.sorted())
        assertEquals(0, order.heldCount)
    }

    @Test
    fun pageWithNothingToHoldKeepsItsSizeAndIsSortedByDistance() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200, 300))
        val items = near(900, 500, 700, 600)
        val result = order.onPage(page(2, 3, items))
        val shownItems = shown(result, items)
        assertEquals(items.size, shownItems.size)
        assertEquals(listOf("p500", "p600", "p700", "p900"), shownItems)
        assertEquals(0, order.heldCount)
    }

    @Test
    fun fixedItemsStayInPlace() {
        val order = GridDistanceOrder<String>()
        val items = listOf(other("ad"), p("b", 300.0), p("a", 100.0), other("row"), p("c", 200.0), other("header"))
        assertEquals(
            listOf("ad", "a", "c", "row", "b", "header"),
            run(order, 1, 2, items)
        )
    }

    @Test
    fun profilesWithoutDistanceStayInPlace() {
        val order = GridDistanceOrder<String>()
        val items = listOf(p("far", 900.0), p("hidden", null), p("close", 100.0), p("mid", 500.0))
        assertEquals(listOf("close", "hidden", "mid", "far"), run(order, 1, 2, items))
    }

    @Test
    fun tiesKeepServerOrder() {
        val order = GridDistanceOrder<String>()
        val items = listOf(p("x", 500.0), p("y", 100.0), p("z", 500.0), p("w", 100.0))
        assertEquals(listOf("y", "w", "x", "z"), run(order, 1, 2, items))
    }

    @Test
    fun heldProfileComesBeforeANewOneAtTheSameDistance() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200, 300, 400))
        run(order, 2, 3, listOf(p("heldA", 20000.0), p("heldB", 20000.0), p("shownC", 19000.0), p("heldD", 21000.0)))
        // heldA and heldB were sent before newE at the same distance.
        val last = run(order, 3, null, listOf(p("newE", 20000.0)))
        assertEquals(listOf("heldA", "heldB", "newE", "heldD"), last)
    }

    @Test
    fun pageOneStartsOver() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200, 300, 400))
        run(order, 2, 3, near(20000, 21000, 22000, 23000))
        assertEquals(3, order.heldCount)

        // A new grid (filter or location change): page 1 again. Held profiles of the old grid are forgotten,
        // and the new page 1 is shown whole, closest first.
        val fresh = run(order, 1, 2, listOf(p("b", 50000.0), p("a", 40000.0)))
        assertEquals(listOf("a", "b"), fresh)
        assertEquals(0, order.heldCount)
    }

    @Test
    fun pageWithoutNumberCountsAsPageOne() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200, 300, 400))
        run(order, 2, 3, near(20000, 21000, 22000, 23000))
        run(order, null, 2, near(300, 100))
        assertEquals(0, order.heldCount)
    }

    @Test
    fun shuffledPagePassesThroughAndStopsSortingUntilPageOne() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200, 300, 400))
        run(order, 2, 3, near(20000, 21000, 22000, 23000))

        val shuffledItems = near(900, 100, 500)
        val result = order.onPage(page(1, 2, shuffledItems, shuffled = true))
        assertTrue(result is GridResult.Unchanged)
        assertNull(result.note)
        assertEquals(0, order.heldCount)

        // The next (unshuffled-looking) page of the shuffled grid is left alone too.
        val second = order.onPage(page(2, 3, near(800, 200)))
        assertTrue(second is GridResult.Unchanged)
    }

    @Test
    fun lastPageAddsEveryHeldProfile() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200))
        run(order, 2, 3, near(30000, 20000, 25000, 40000))
        assertEquals(3, order.heldCount)
        val last = run(order, 3, null, listOf(other("footer"), p("p300", 300.0)))
        assertEquals(listOf("footer", "p300", "p25000", "p30000", "p40000"), last)
        assertEquals(0, order.heldCount)

        // After the last page, a stray later page is left alone.
        assertTrue(order.onPage(page(4, null, near(5, 1))) is GridResult.Unchanged)
    }

    @Test
    fun capReleasesTheFarthestInsteadOfDropping() {
        val order = GridDistanceOrder<String>(heldCap = 2)
        run(order, 1, 2, near(100, 200, 300, 400))
        val items = near(20000, 21000, 22000, 23000, 24000, 25000, 26000, 27000)
        val shownItems = run(order, 2, 3, items)
        // 8 slots: the closest 2 are shown (a quarter of 8), 6 would be held, but only 2 may be held:
        // the 4 farthest are added at the end of this page, closest first.
        assertEquals(listOf("p20000", "p21000", "p24000", "p25000", "p26000", "p27000"), shownItems)
        assertEquals(2, order.heldCount)

        val last = run(order, 3, null, emptyList())
        assertEquals(listOf("p22000", "p23000"), last)
        assertEquals(items.map { it.value }.sorted(), (shownItems + last).sorted())
    }

    @Test
    fun pageOutOfOrderPassesThrough() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200))
        val result = order.onPage(page(5, 6, near(900, 100)))
        assertTrue(result is GridResult.Unchanged)
        assertNotNull(result.note)
        // The expected page still works afterwards.
        assertEquals(listOf("p100", "p900"), run(order, 2, 3, near(900, 100)))
    }

    @Test
    fun unexpectedShapePassesThrough() {
        // No item list.
        val noItems = GridDistanceOrder<String>()
        val r1 = noItems.onPage(page(1, 2, null))
        assertTrue(r1 is GridResult.Unchanged)
        assertNotNull(r1.note)

        // An item that couldn't be read: the page is left exactly as sent.
        val unreadable = GridDistanceOrder<String>()
        val items = listOf(p("b", 300.0), GridItem.Unreadable("odd"), p("a", 100.0))
        val r2 = unreadable.onPage(page(1, 2, items))
        assertTrue(r2 is GridResult.Unchanged)
        assertNotNull(r2.note)

        // Profiles but none with a distance (the server stopped sending it): left as sent.
        val noDistance = GridDistanceOrder<String>()
        val r3 = noDistance.onPage(page(1, 2, listOf(p("b", null), p("a", null))))
        assertTrue(r3 is GridResult.Unchanged)
        assertNotNull(r3.note)
    }

    @Test
    fun unexpectedShapeMidGridKeepsHeldProfiles() {
        val order = GridDistanceOrder<String>()
        run(order, 1, 2, near(100, 200, 300, 400))
        run(order, 2, 3, near(20000, 21000, 22000, 23000))
        assertEquals(3, order.heldCount)

        val odd = listOf(p("b", null), other("ad"), p("a", null))
        val result = order.onPage(page(3, 4, odd))
        // The page itself is untouched; the held-back profiles are added after it, so none is lost.
        assertTrue(result is GridResult.Reordered)
        assertNotNull(result.note)
        assertEquals(listOf("b", "ad", "a", "p21000", "p22000", "p23000"), (result as GridResult.Reordered).items)
        assertEquals(0, order.heldCount)
        // Sorting stops until the next page 1.
        assertTrue(order.onPage(page(4, 5, near(900, 100))) is GridResult.Unchanged)
    }

    @Test
    fun pageAlreadyInOrderIsLeftUnchanged() {
        val order = GridDistanceOrder<String>()
        val result = order.onPage(page(1, 2, near(100, 200, 300)))
        assertTrue(result is GridResult.Unchanged)
        assertNull(result.note)
    }
}
