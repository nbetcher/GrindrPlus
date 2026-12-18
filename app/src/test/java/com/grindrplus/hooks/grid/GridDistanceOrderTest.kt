package com.grindrplus.hooks.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GridDistanceOrderTest {
    private fun p(name: String, meters: Double?) = GridItem.Profile(name, meters)
    private fun other(name: String) = GridItem.Other(name)

    /** Profiles named after their distance, e.g. "p1200" is 1200 m away. */
    private fun near(vararg meters: Int) = meters.map { p("p$it", it.toDouble()) }

    /**
     * A pretend server for one grid: pages by number (each page's next is the following entry, null on the last).
     * Counts every answered request so tests can check that nothing is fetched twice.
     */
    private class Server(val pages: Map<Int, Pair<List<GridItem<String>>?, Int?>>, val shuffled: Set<Int> = emptySet()) {
        val requests = mutableListOf<Int>()
        val failOwn = mutableSetOf<Int>()
        val failAhead = mutableSetOf<Int>()

        fun fetch(number: Int, ahead: Boolean = false): GridPage<String>? {
            if (ahead && failAhead.remove(number)) return null
            if (!ahead && failOwn.remove(number)) return null
            requests += number
            val (items, next) = pages.getValue(number)
            return GridPage(number, next, number in shuffled, items)
        }
    }

    /** What Grindr ended up getting for one request. */
    private data class Shown(
        val items: List<String>?,
        val fromNetwork: Boolean,
        val passedThrough: Boolean,
        val failed: Boolean,
        val note: String?,
    )

    /** Pages the server sent, by source name, so an unchanged page can be shown. */
    private val sent = mutableMapOf<String, List<GridItem<String>>>()

    private fun source(server: Server, number: Int) = "${System.identityHashCode(server)}/$number"

    /** Plays the hook for one Grindr request of [number] in grid [grid], the way both version paths do. */
    private fun ask(
        order: GridDistanceOrder<String, String>,
        server: Server,
        number: Int?,
        grid: String = "g",
        sorting: Boolean = true,
    ): Shown {
        return when (val start = order.start(grid, number, sorting)) {
            is GridDistanceOrder.Start.PassThrough -> {
                val page = server.fetch(number ?: 1)
                Shown(page?.items?.map { it.value }, true, true, page == null, start.note)
            }
            is GridDistanceOrder.Start.Serve -> Shown(shownItems(start.served), false, false, false, start.served.result.note)
            is GridDistanceOrder.Start.Round -> {
                val round = start.round
                val page = server.fetch(round.pageNumber)
                if (page == null) {
                    round.dropped()
                    return Shown(null, true, false, true, null)
                }
                val src = source(server, round.pageNumber)
                sent[src] = page.items.orEmpty()
                round.received(page, src)
                while (true) {
                    val next = round.nextAhead() ?: break
                    val ahead = server.fetch(next, ahead = true)
                    val aheadSrc = source(server, next)
                    if (ahead != null) sent[aheadSrc] = ahead.items.orEmpty()
                    round.aheadReceived(next, ahead, ahead?.let { aheadSrc })
                }
                val served = round.finish()
                assertNotNull("a live round gives a page", served)
                Shown(shownItems(served!!), true, false, false, served.result.note)
            }
        }
    }

    private fun shownItems(served: GridServed<String, String>): List<String> = when (val r = served.result) {
        is GridResult.Reordered -> r.items
        is GridResult.Unchanged -> sent.getValue(served.source).map { it.value }
    }

    private fun server(vararg pages: Pair<Int, List<GridItem<String>>?>, shuffled: Set<Int> = emptySet()): Server {
        val numbers = pages.map { it.first }
        val map = pages.mapIndexed { i, (n, items) -> n to (items to numbers.getOrNull(i + 1)) }.toMap()
        return Server(map, shuffled)
    }

    private fun scroll(order: GridDistanceOrder<String, String>, server: Server, pages: IntRange, grid: String = "g") =
        pages.map { ask(order, server, it, grid) }

    /** Two nearby pages, one page of a far block, then nearby again, then the last page. */
    private fun oneOddPageServer() = server(
        1 to near(100, 200, 300, 400),
        2 to near(500, 600, 700, 800),
        3 to near(20000, 21000, 22000, 23000),
        4 to near(900, 1000, 1100, 1200),
        5 to near(1300, 1400, 1500, 1600),
        6 to near(1700, 1800),
    )

    private fun allSent(server: Server) = server.pages.values.flatMap { it.first.orEmpty().map { i -> i.value } }

    @Test
    fun aFarPageIsPushedBehindTheNextNearbyPageAndPagesKeepTheirSize() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        val out = scroll(order, server, 1..6)

        assertEquals(listOf(4, 4, 4, 4, 4, 2), out.map { it.items!!.size })
        assertEquals(listOf("p100", "p200", "p300", "p400"), out[0].items)
        assertEquals(listOf("p500", "p600", "p700", "p800"), out[1].items)
        // Page 3 is where the far block starts: page 4 was read ahead and its nearby profiles fill page 3.
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), out[2].items)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), out[3].items)
        assertEquals(listOf("p1300", "p1400", "p1500", "p1600"), out[4].items)

        val all = out.flatMap { it.items!! }
        assertEquals("nothing shown twice", all.size, all.toSet().size)
        assertEquals("nothing lost", allSent(server).sorted(), all.sorted())
        assertEquals(0, order.poolSize)
    }

    @Test
    fun aPageReadAheadIsServedAtOnceWithoutAnotherRequest() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        val out = scroll(order, server, 1..6)
        assertEquals("every page is requested exactly once, in order", (1..6).toList(), server.requests)
        assertEquals(listOf(true, true, true, false, true, true), out.map { it.fromNetwork })
    }

    @Test
    fun normalPagesReadNothingAhead() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to near(400, 100, 300, 200),
            2 to near(800, 500, 700, 600),
            3 to near(900, 1000),
        )
        val out = scroll(order, server, 1..3)
        assertEquals(listOf(1, 2, 3), server.requests)
        assertEquals(listOf("p100", "p200", "p300", "p400"), out[0].items)
        assertEquals(listOf("p500", "p600", "p700", "p800"), out[1].items)
        assertEquals(listOf("p900", "p1000"), out[2].items)
        assertTrue(out.all { it.fromNetwork })
    }

    @Test
    fun aReadThatMovesNothingForwardStopsReadingAndTheGapIsAccepted() {
        val order = GridDistanceOrder<String, String>()
        // A far block of two full pages: the page after the first one is just as far, so reading it doesn't pay.
        val server = server(
            1 to near(100, 200, 300, 400),
            2 to near(20000, 21000, 22000, 23000),
            3 to near(24000, 25000, 26000, 27000),
            4 to near(28000, 29000, 30000, 31000),
            5 to near(500, 600, 700, 800),
        )
        val out = scroll(order, server, 1..5)
        assertEquals("one read ahead (page 3), then nothing more", listOf(1, 2, 3, 4, 5), server.requests)
        assertEquals(listOf(true, true, false, true, true), out.map { it.fromNetwork })
        // The server's order is kept: nothing would have moved forward.
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), out[1].items)
        assertEquals(listOf("p24000", "p25000", "p26000", "p27000"), out[2].items)
        assertEquals(listOf("p28000", "p29000", "p30000", "p31000"), out[3].items)
    }

    @Test
    fun aThinningAreaWaitsForAtMostOneReadOnPageOneAndNoneLater() {
        val order = GridDistanceOrder<String, String>()
        // A small cluster with a far tail on page 1, then pages that keep getting farther.
        val server = server(
            1 to near(800, 1500, 12000, 15000),
            2 to near(16000, 17000, 18000, 19000),
            3 to near(20000, 22000, 24000, 26000),
            4 to near(28000, 30000, 32000, 34000),
            5 to near(36000, 38000, 40000, 42000),
        )
        ask(order, server, 1)
        assertEquals("page 1 read one page ahead", listOf(1, 2), server.requests)
        val out = scroll(order, server, 2..5)
        assertEquals("no read-ahead after the gap was accepted", listOf(1, 2, 3, 4, 5), server.requests)
        assertEquals(listOf(false, true, true, true), out.map { it.fromNetwork })
    }

    @Test
    fun pageOneReadsAtMostOnePage() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to near(100, 20000, 21000, 22000),
            2 to near(200, 30000, 31000, 32000),
            3 to near(300, 400, 500, 600),
        )
        val page1 = ask(order, server, 1)
        assertEquals(listOf(1, 2), server.requests)
        assertEquals(listOf("p100", "p200", "p20000", "p21000"), page1.items)
        val page2 = ask(order, server, 2)
        assertFalse(page2.fromNetwork)
        assertEquals(listOf("p22000", "p30000", "p31000", "p32000"), page2.items)
    }

    @Test
    fun readAheadStopsOnceThisPageCanBeFilledWithNearbyProfiles() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to near(100, 200, 300, 400),
            2 to near(20000, 500, 510, 520),
            3 to near(530, 540, 550, 560),
            4 to near(570, 580, 590, 600),
            5 to near(610),
        )
        ask(order, server, 1)
        val page2 = ask(order, server, 2)
        assertEquals(listOf(1, 2, 3), server.requests)
        assertEquals(listOf("p500", "p510", "p520", "p530"), page2.items)
        // The far profile waits one page; that page was read ahead, so it is answered at once.
        val page3 = ask(order, server, 3)
        assertEquals(listOf("p540", "p550", "p560", "p20000"), page3.items)
        assertFalse(page3.fromNetwork)
    }

    @Test
    fun readAheadStopsAtThreePagesBeyondTheOneShown() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to near(100, 110, 120, 130, 140),
            2 to near(20000, 20001, 20002, 20003, 300),
            3 to near(20004, 20005, 20006, 20007, 400),
            4 to near(20008, 20009, 20010, 20011, 500),
            5 to near(20012, 20013, 20014, 20015, 600),
            6 to near(700, 800, 900, 1000, 1100),
        )
        ask(order, server, 1)
        val page2 = ask(order, server, 2)
        assertEquals(listOf(1, 2, 3, 4, 5), server.requests)
        assertEquals(listOf(3, 4, 5), order.bufferedPages("g"))
        assertEquals(listOf("p300", "p400", "p500", "p600", "p20000"), page2.items)
    }

    @Test
    fun otherItemsKeepTheirPlaces() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to listOf(other("ad"), p("a", 300.0), p("b", 100.0), p("hidden", null), p("c", 200.0), other("row")),
            2 to near(400),
        )
        val out = ask(order, server, 1)
        assertEquals(listOf("ad", "b", "c", "hidden", "a", "row"), out.items)
    }

    @Test
    fun tiesKeepTheServersOrderAcrossPages() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to listOf(p("a", 100.0), p("far", 30000.0)),
            2 to listOf(p("b", 100.0), p("c", 100.0)),
            3 to near(200),
        )
        val page1 = ask(order, server, 1)
        val page2 = ask(order, server, 2)
        assertEquals(listOf("a", "b"), page1.items)
        assertEquals(listOf("c", "far"), page2.items)
    }

    @Test
    fun pageOneStartsTheGridOver() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        scroll(order, server, 1..3)
        assertEquals(listOf(4), order.bufferedPages("g"))

        val again = ask(order, server, 1)
        assertEquals(listOf("p100", "p200", "p300", "p400"), again.items)
        assertTrue(again.fromNetwork)
        assertTrue(order.bufferedPages("g").isEmpty())
        assertEquals(0, order.poolSize)
        assertTrue(ask(order, server, 2).fromNetwork)
    }

    @Test
    fun aRequestWithNoPageNumberIsPageOne() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        assertEquals(listOf("p100", "p200", "p300", "p400"), ask(order, server, null).items)
        assertTrue(ask(order, server, 2).fromNetwork)
    }

    @Test
    fun aShuffledPageIsLeftAloneAndLaterPagesToo() {
        val order = GridDistanceOrder<String, String>()
        val server = server(1 to near(300, 100, 200), 2 to near(600, 400, 500), shuffled = setOf(1, 2))
        val first = ask(order, server, 1)
        assertEquals(listOf("p300", "p100", "p200"), first.items)
        assertNotNull(first.note)
        val second = ask(order, server, 2)
        assertTrue(second.passedThrough)
        assertEquals(listOf("p600", "p400", "p500"), second.items)
        assertEquals(listOf(1, 2), server.requests)
    }

    @Test
    fun anUnreadablePageReadAheadIsShownAsSentAndSortingStops() {
        val order = GridDistanceOrder<String, String>()
        val server = server(
            1 to near(100, 200),
            2 to near(30000, 300),
            3 to listOf(GridItem.Unreadable("x"), p("p400", 400.0)),
            4 to near(500),
        )
        ask(order, server, 1)
        assertEquals(listOf("p300", "p30000"), ask(order, server, 2).items)
        val page3 = ask(order, server, 3)
        assertFalse("read ahead, not asked again", page3.fromNetwork)
        assertEquals(listOf("x", "p400"), page3.items)
        assertNotNull(page3.note)
        assertTrue(ask(order, server, 4).passedThrough)
        assertEquals(listOf(1, 2, 3, 4), server.requests)
    }

    @Test
    fun aPageWithNoItemListIsLeftAsSent() {
        val order = GridDistanceOrder<String, String>()
        val server = server(1 to near(100), 2 to null, 3 to near(200))
        ask(order, server, 1)
        val page2 = ask(order, server, 2)
        assertNull(page2.items.takeIf { it!!.isNotEmpty() })
        assertNotNull(page2.note)
        assertFalse(page2.note!!.contains("added"))
        assertTrue(ask(order, server, 3).passedThrough)
    }

    @Test
    fun aPageOutOfTurnPassesThroughAndSortingStops() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val skipped = ask(order, server, 3)
        assertTrue(skipped.passedThrough)
        assertNotNull(skipped.note)
        assertTrue(ask(order, server, 4).passedThrough)
    }

    @Test
    fun aRefreshInTheMiddleRebuildsFromTheServersPagesWithoutDuplicates() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        scroll(order, server, 1..3) // page 4 is read ahead; page 3 showed page 4's profiles
        // Grindr 26.0.1 refreshes at the page in view (3), then fills in 2 before it and 4 after it.
        val list = listOf(ask(order, server, 3), ask(order, server, 2), ask(order, server, 4))
        assertTrue(list[0].passedThrough)
        assertTrue(list[1].passedThrough)
        assertFalse("page 4 was read ahead: given as the server sent it, no second request", list[2].fromNetwork)
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), list[2].items)
        val shown = list.flatMap { it.items!! }
        assertEquals("the rebuilt list has every profile once", shown.size, shown.toSet().size)
        assertEquals(1, server.requests.count { it == 4 })
    }

    @Test
    fun theSamePageAskedAgainIsNotReplayed() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        scroll(order, server, 1..3)
        val again = ask(order, server, 3)
        assertTrue(again.passedThrough)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), again.items)
    }

    @Test
    fun aFailedRequestCanBeAskedAgain() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        ask(order, server, 1)
        server.failOwn += 2
        assertTrue(ask(order, server, 2).failed)
        val retry = ask(order, server, 2)
        assertEquals(listOf("p500", "p600", "p700", "p800"), retry.items)
        assertFalse(retry.passedThrough)
    }

    @Test
    fun aFailedReadAheadIsLeftForGrindrToAskFor() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        server.failAhead += 4
        val out = scroll(order, server, 1..6)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), out[2].items)
        assertTrue("page 4 comes from the network after all", out[3].fromNetwork)
        assertEquals((1..6).toList(), server.requests)
        val all = out.flatMap { it.items!! }
        assertEquals(allSent(server).sorted(), all.sorted())
    }

    @Test
    fun aRoundOvertakenByPageOneChangesNothing() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        scroll(order, server, 1..2)
        val round = (order.start("g", 3) as GridDistanceOrder.Start.Round).round
        round.received(server.fetch(3)!!, "own3")
        assertEquals(4, round.nextAhead())

        // The user pulls to refresh while page 3 waits for read-ahead.
        assertEquals(listOf("p100", "p200", "p300", "p400"), ask(order, server, 1).items)

        assertTrue(round.isStale)
        assertNull(round.nextAhead())
        round.aheadReceived(4, server.fetch(4, ahead = true), "x")
        assertNull(round.finish())
        assertEquals("the stale round gives its own page back as it is", "own3", round.source)
        assertTrue(order.bufferedPages("g").isEmpty())
    }

    @Test
    fun anotherGridNeverSeesOrChangesThisGrid() {
        val order = GridDistanceOrder<String, String>()
        val a = oneOddPageServer()
        val b = server(1 to near(5000, 6000, 7000, 8000), 2 to near(9000), 4 to near(9999))
        scroll(order, a, 1..3, grid = "A")
        assertEquals(listOf(4), order.bufferedPages("A"))

        // A page 2 or 4 with other settings, in the middle of grid A: not grid A's, so passed on.
        assertTrue(ask(order, b, 4, grid = "B").passedThrough)
        assertTrue(ask(order, b, 2, grid = "B").passedThrough)
        // Grid B starts and goes on without touching grid A.
        assertEquals(listOf("p5000", "p6000", "p7000", "p8000"), ask(order, b, 1, grid = "B").items)
        assertEquals(listOf(4), order.bufferedPages("A"))

        val page4 = ask(order, a, 4, grid = "A")
        assertFalse(page4.fromNetwork)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), page4.items)
    }

    @Test
    fun switchingOffStillShowsPagesReadAheadThenPassesThrough() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        scroll(order, server, 1..3)
        order.drain()
        assertTrue(order.hasPending)
        val page4 = ask(order, server, 4, sorting = false)
        assertFalse(page4.fromNetwork)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), page4.items)
        assertFalse(order.hasPending)
        assertTrue(ask(order, server, 5, sorting = false).passedThrough)
        assertEquals((1..5).toList(), server.requests)
    }

    @Test
    fun aPageTheHookCouldNotShowMakesTheGridPassThrough() {
        val order = GridDistanceOrder<String, String>()
        val server = oneOddPageServer()
        scroll(order, server, 1..2)
        val start = order.start("g", 3) as GridDistanceOrder.Start.Round
        start.round.received(server.fetch(3)!!, source(server, 3))
        while (true) {
            val next = start.round.nextAhead() ?: break
            start.round.aheadReceived(next, server.fetch(next, ahead = true), source(server, next).also {
                sent[it] = server.pages.getValue(next).first!!
            })
        }
        assertNotNull(start.round.finish())
        assertNotNull(start.round.abandon("test"))
        // Grindr got page 3 as sent; page 4 (read ahead, nothing of it shown) is given as sent too.
        val page4 = ask(order, server, 4)
        assertFalse(page4.fromNetwork)
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), page4.items)
        assertTrue(ask(order, server, 5).passedThrough)
    }

    @Test
    fun manyRandomGridsKeepPageSizesAndShowEveryProfileExactlyOnce() {
        repeat(500) { seed ->
            val random = Random(seed)
            val pageCount = random.nextInt(1, 12)
            var id = 0
            val pages = (1..pageCount).map { n ->
                val odd = random.nextInt(4) == 0
                val items = (0 until random.nextInt(0, 7)).map {
                    val name = "s${seed}i${id++}"
                    when (random.nextInt(10)) {
                        0, 1 -> other(name)
                        2 -> p(name, null)
                        else -> p(name, if (odd) random.nextDouble(15000.0, 40000.0) else random.nextDouble(0.0, 5000.0))
                    }
                }
                n to items
            }
            val server = server(*pages.toTypedArray())
            for (n in 1..pageCount) {
                if (random.nextInt(8) == 0) server.failAhead += n
                if (random.nextInt(10) == 0) server.failOwn += n
            }
            val order = GridDistanceOrder<String, String>(maxAhead = random.nextInt(1, 4))
            val shown = mutableListOf<String>()
            for (n in 1..pageCount) {
                var out = ask(order, server, n)
                if (out.failed) out = ask(order, server, n)
                // A page whose profiles all hide their distance stops sorting: later pages then pass through.
                assertFalse("seed $seed page $n", out.failed)
                val sentItems = server.pages.getValue(n).first!!
                val items = out.items!!
                if (n < pageCount) assertEquals("seed $seed page $n size", sentItems.size, items.size)
                else assertTrue("seed $seed last page", items.size >= sentItems.size)
                // Everything that is not a profile with a distance keeps its place.
                for (i in sentItems.indices) {
                    val item = sentItems[i]
                    if (item !is GridItem.Profile || item.distanceMeters == null) {
                        assertEquals("seed $seed page $n place $i", item.value, items[i])
                    }
                }
                shown += items
            }
            assertEquals("seed $seed: nothing shown twice", shown.size, shown.toSet().size)
            assertEquals("seed $seed: nothing lost", allSent(server).sorted(), shown.sorted())
            assertEquals("seed $seed: each page fetched once", server.requests.size, server.requests.toSet().size)
            assertEquals(0, order.poolSize)
        }
    }

    // --- GridAddress ---

    @Test
    fun addressWithPageChangesOnlyThePageNumber() {
        val a = "https://h.example/v4/cascade?nearbyGeoHash=abc&pageNumber=2&&onlineOnly=false#x"
        assertEquals("https://h.example/v4/cascade?nearbyGeoHash=abc&pageNumber=5&&onlineOnly=false#x", GridAddress.withPage(a, 5))
        assertEquals("https://h.example/v4/cascade?a=1&pageNumber=3", GridAddress.withPage("https://h.example/v4/cascade?a=1", 3))
        assertEquals("https://h.example/v4/cascade?pageNumber=3", GridAddress.withPage("https://h.example/v4/cascade", 3))
        // An encoded page-number name is still found and replaced.
        assertEquals("https://h.example/x?pageNumber=4", GridAddress.withPage("https://h.example/x?page%4Eumber=1", 4))
    }

    @Test
    fun identityLeavesOutOnlyThePageNumber() {
        val one = GridAddress.identityOfAddress("/v4/cascade", "https://h/v4/cascade?g=abc&pageNumber=2&o=false")
        val two = GridAddress.identityOfAddress("/v4/cascade", "https://h/v4/cascade?g=abc&pageNumber=3&o=false")
        val elsewhere = GridAddress.identityOfAddress("/v4/cascade", "https://h/v4/cascade?g=xyz&pageNumber=3&o=false")
        assertEquals(one, two)
        assertTrue(one != elsewhere)
        val s1 = GridAddress.identityOfSettings(linkedMapOf("g" to "abc", "pageNumber" to 2, "o" to false))
        val s2 = GridAddress.identityOfSettings(linkedMapOf("g" to "abc", "pageNumber" to 7, "o" to false))
        assertEquals(s1, s2)
    }

    @Test
    fun settingsAreDecoded() {
        val s = GridAddress.settings("https://h/v4/cascade?a=1%202&pageNumber=3&a=9")!!
        assertEquals("1 2", s["a"])
        assertEquals("3", s["pageNumber"])
        assertNull(GridAddress.settings("https://h/v4/cascade?a=%ZZ"))
    }
}
