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
        val joined: Boolean = false,
    )

    /** Pages the server sent, by source name, so an unchanged page can be shown. */
    private val sent = mutableMapOf<String, List<GridItem<String>>>()

    private fun source(server: Server, number: Int) = "${System.identityHashCode(server)}/$number"

    private var now = 0L

    private fun newOrder(maxAhead: Int = 3) = GridDistanceOrder<String, String>(maxAhead = maxAhead, clock = { now })

    /** Plays the hook for one Grindr request of [number] in grid [grid], the way both version paths do. */
    private fun ask(
        order: GridDistanceOrder<String, String>,
        server: Server,
        number: Int?,
        grid: String = "g",
        sorting: Boolean = true,
        canWait: Boolean = true,
    ): Shown = resolve(order, server, order.start(grid, number, sorting, canWait), number ?: 1, joined = false)

    private fun resolve(
        order: GridDistanceOrder<String, String>,
        server: Server,
        start: GridDistanceOrder.Start<String, String>,
        number: Int,
        joined: Boolean,
    ): Shown = when (start) {
        is GridDistanceOrder.Start.PassThrough -> {
            val page = server.fetch(number)
            Shown(page?.items?.map { it.value }, true, true, page == null, start.note, joined)
        }
        is GridDistanceOrder.Start.Serve ->
            Shown(shownItems(start.served), false, false, false, start.served.result.note, joined)
        is GridDistanceOrder.Start.Own -> {
            val round = start.round
            val page = server.fetch(round.pageNumber)
            if (page == null) {
                round.dropped()
                Shown(null, true, false, true, null, joined)
            } else {
                val src = source(server, round.pageNumber)
                sent[src] = page.items.orEmpty()
                val served = round.received(page, src)
                assertNotNull("a live round gives a page", served)
                Shown(shownItems(served!!), true, false, false, served.result.note, joined)
            }
        }
        is GridDistanceOrder.Start.Join -> {
            assertFalse("joined never says Join again", joined)
            val ahead = start.ahead
            // Grindr waits; the read on its way lands.
            if (!ahead.landing.isDone) land(order, server, ahead)
            assertTrue(ahead.landing.isDone)
            resolve(order, server, order.joined(ahead), number, joined = true)
        }
    }

    /** The background read [ahead] comes back from [server]. */
    private fun land(order: GridDistanceOrder<String, String>, server: Server, ahead: GridDistanceOrder<String, String>.Ahead) {
        val page = server.fetch(ahead.pageNumber, ahead = true)
        val src = source(server, ahead.pageNumber)
        if (page != null) sent[src] = page.items.orEmpty()
        order.landed(ahead, page, page?.let { src })
    }

    /** Runs up to [max] background reads, one at a time, as the hook's read-ahead loop does. Returns how many. */
    private fun pump(order: GridDistanceOrder<String, String>, serverOf: (String) -> Server, max: Int = Int.MAX_VALUE): Int {
        var n = 0
        while (n < max) {
            val ahead = order.planAhead() ?: break
            assertTrue("a planned read is sent", order.send(ahead))
            land(order, serverOf(ahead.identity), ahead)
            n++
        }
        return n
    }

    private fun pump(order: GridDistanceOrder<String, String>, server: Server, max: Int = Int.MAX_VALUE) =
        pump(order, { server }, max)

    private fun shownItems(served: GridServed<String, String>): List<String> = when (val r = served.result) {
        is GridResult.Reordered -> r.items
        is GridResult.Unchanged -> sent.getValue(served.source).map { it.value }
    }

    private fun server(vararg pages: Pair<Int, List<GridItem<String>>?>, shuffled: Set<Int> = emptySet()): Server {
        val numbers = pages.map { it.first }
        val map = pages.mapIndexed { i, (n, items) -> n to (items to numbers.getOrNull(i + 1)) }.toMap()
        return Server(map, shuffled)
    }

    /** Asks for each page in turn; after each, the background fills up (the user looks at the page a while). */
    private fun scroll(order: GridDistanceOrder<String, String>, server: Server, pages: IntRange, grid: String = "g") =
        pages.map { n -> ask(order, server, n, grid).also { pump(order, server) } }

    /** Two nearby pages, one page of a far block, then nearby again, then the last page. */
    private fun oneOddPageServer() = server(
        1 to near(100, 200, 300, 400),
        2 to near(500, 600, 700, 800),
        3 to near(20000, 21000, 22000, 23000),
        4 to near(900, 1000, 1100, 1200),
        5 to near(1300, 1400, 1500, 1600),
        6 to near(1700, 1800),
    )

    private fun sixNearPages() = server(
        1 to near(100, 200, 300, 400),
        2 to near(500, 600, 700, 800),
        3 to near(900, 1000, 1100, 1200),
        4 to near(1300, 1400, 1500, 1600),
        5 to near(1700, 1800, 1900, 2000),
        6 to near(2100, 2200),
    )

    private fun allSent(server: Server) = server.pages.values.flatMap { it.first.orEmpty().map { i -> i.value } }

    // --- page 1 and reading ahead ---

    @Test
    fun pageOneIsSortedAmongItsOwnProfilesAndNothingIsReadBeforeIt() {
        val order = newOrder()
        val server = server(1 to near(400, 100, 300, 200), 2 to near(50))
        val start = order.start("g", 1) as GridDistanceOrder.Start.Own
        assertNull("nothing is read ahead before page 1 is shown", order.planAhead())
        assertFalse(order.wantsAhead())
        val shown = resolve(order, server, start, 1, joined = false)
        assertEquals(listOf("p100", "p200", "p300", "p400"), shown.items)
        assertEquals(listOf(1), server.requests)
        assertTrue("after page 1 is shown, reading ahead may start", order.wantsAhead())
    }

    @Test
    fun keepsThreePagesAheadOfTheLastPageShown() {
        val order = newOrder()
        val server = sixNearPages()
        ask(order, server, 1)
        assertEquals(3, pump(order, server))
        assertEquals(listOf(1, 2, 3, 4), server.requests)
        assertEquals(listOf(2, 3, 4), order.bufferedPages("g"))
        assertEquals("three ahead: nothing more", 0, pump(order, server))

        assertFalse(ask(order, server, 2).fromNetwork)
        assertEquals(1, pump(order, server))
        assertEquals(listOf(3, 4, 5), order.bufferedPages("g"))
        assertEquals((1..5).toList(), server.requests)
    }

    @Test
    fun fewerPagesAheadNearTheLastPage() {
        val order = newOrder()
        val server = sixNearPages()
        scroll(order, server, 1..4)
        assertEquals("page 6 is the last: only two pages ahead", listOf(5, 6), order.bufferedPages("g"))
        assertNull(order.planAhead())
        assertEquals((1..6).toList(), server.requests)
    }

    @Test
    fun aFarPageIsMovedDownAndPagesKeepTheirSize() {
        val order = newOrder()
        val server = oneOddPageServer()
        val out = scroll(order, server, 1..6)

        assertEquals(listOf(4, 4, 4, 4, 4, 2), out.map { it.items!!.size })
        assertEquals(listOf("p100", "p200", "p300", "p400"), out[0].items)
        assertEquals(listOf("p500", "p600", "p700", "p800"), out[1].items)
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), out[2].items)
        assertEquals(listOf("p1300", "p1400", "p1500", "p1600"), out[3].items)
        assertEquals(listOf("p1700", "p1800", "p20000", "p21000"), out[4].items)
        assertEquals(listOf("p22000", "p23000"), out[5].items)

        val all = out.flatMap { it.items!! }
        assertEquals("nothing shown twice", all.size, all.toSet().size)
        assertEquals("nothing lost", allSent(server).sorted(), all.sorted())
        assertEquals(0, order.poolSize)
    }

    @Test
    fun aPageFetchedAheadIsServedAtOnceWithoutAnotherRequest() {
        val order = newOrder()
        val server = oneOddPageServer()
        val out = scroll(order, server, 1..6)
        assertEquals("every page is requested exactly once, in order", (1..6).toList(), server.requests)
        assertEquals(listOf(true, false, false, false, false, false), out.map { it.fromNetwork })
    }

    // --- joining, calling off ---

    @Test
    fun grindrJoinsAReadOfItsPageOnItsWay() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val ahead = order.planAhead()!!
        assertEquals(2, ahead.pageNumber)
        assertTrue(order.send(ahead))

        val start = order.start("g", 2)
        assertTrue("the read of page 2 is on its way: Grindr waits for it", start is GridDistanceOrder.Start.Join)
        val shown = resolve(order, server, start, 2, joined = false)
        assertTrue(shown.joined)
        assertFalse(shown.fromNetwork)
        assertEquals(listOf("p500", "p600", "p700", "p800"), shown.items)
        assertEquals("page 2 requested once", listOf(1, 2), server.requests)
    }

    @Test
    fun aQueuedReadIsCalledOffAndGrindrFetchesThePageNow() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val ahead = order.planAhead()!!
        assertEquals(2, ahead.pageNumber)

        // Grindr asks for page 2 while the read still waits for its pace: no waiting for it.
        val start = order.start("g", 2)
        assertTrue(start is GridDistanceOrder.Start.Own)
        assertTrue(ahead.isCancelled)
        assertTrue(ahead.landing.isDone)
        assertFalse("a called-off read is never sent", order.send(ahead))
        assertNull(order.aheadPage("g"))

        val shown = resolve(order, server, start, 2, joined = false)
        assertTrue(shown.fromNetwork)
        assertEquals(listOf("p500", "p600", "p700", "p800"), shown.items)
        assertEquals(listOf(1, 2), server.requests)
        // Reading ahead goes on after the page Grindr fetched itself.
        assertEquals(3, pump(order, server))
        assertEquals(listOf(3, 4, 5), order.bufferedPages("g"))
    }

    @Test
    fun whenGrindrCantWaitAReadOnItsWayIsThrownAway() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val ahead = order.planAhead()!!
        assertTrue(order.send(ahead))

        val start = order.start("g", 2, canWait = false)
        assertTrue(start is GridDistanceOrder.Start.Own)
        assertTrue(ahead.isCancelled)
        land(order, server, ahead)
        assertTrue("the late answer is not kept", order.bufferedPages("g").isEmpty())
        val shown = resolve(order, server, start, 2, joined = false)
        assertEquals(listOf("p500", "p600", "p700", "p800"), shown.items)
        val all = listOf("p100", "p200", "p300", "p400") + shown.items!!
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    fun aJoinAfterTheRoundEndedPassesThroughAndLeavesTheNewRoundAlone() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val ahead = order.planAhead()!!
        assertTrue(order.send(ahead))
        val start = order.start("g", 2) as GridDistanceOrder.Start.Join

        // Pull to refresh while Grindr's page 2 waits: a new round.
        assertEquals(listOf("p100", "p200", "p300", "p400"), ask(order, server, 1).items)
        assertTrue("the old read was called off", start.ahead.isCancelled)
        assertTrue(start.ahead.landing.isDone)
        land(order, server, ahead)
        assertTrue("the old read's answer is not kept", order.bufferedPages("g").isEmpty())
        assertTrue(order.joined(start.ahead) is GridDistanceOrder.Start.PassThrough)

        // The new round goes on normally.
        pump(order, server)
        assertEquals(listOf(2, 3, 4), order.bufferedPages("g"))
        assertFalse(ask(order, server, 2).fromNetwork)
    }

    @Test
    fun aFailedReadStopsReadingAheadForThatRound() {
        val order = newOrder()
        val server = oneOddPageServer()
        server.failAhead += 3
        ask(order, server, 1)
        assertEquals("page 2 read, page 3 failed, then nothing more", 2, pump(order, server))
        assertEquals(listOf(2), order.bufferedPages("g"))
        assertNull(order.planAhead())

        assertFalse(ask(order, server, 2).fromNetwork)
        assertEquals(0, pump(order, server))
        val page3 = ask(order, server, 3)
        assertTrue("Grindr fetches the failed page itself", page3.fromNetwork)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), page3.items)
        assertEquals(0, pump(order, server))
        assertTrue(ask(order, server, 4).fromNetwork)
        assertEquals(listOf(1, 2, 3, 4), server.requests)

        // A new round reads ahead again.
        ask(order, server, 1)
        assertEquals(3, pump(order, server))
    }

    // --- idle ---

    @Test
    fun anIdleGridStopsAndDropsThePagesNothingWasShownFrom() {
        now = 0
        val order = newOrder()
        val server = sixNearPages()
        ask(order, server, 1)
        pump(order, server)
        assertEquals(listOf(2, 3, 4), order.bufferedPages("g"))

        now = GridDistanceOrder.DEFAULT_IDLE_MS - 1
        assertTrue(order.hasPending)
        now = GridDistanceOrder.DEFAULT_IDLE_MS
        // Nothing of pages 2-4 was shown yet: all three are dropped and nothing is read ahead while idle.
        assertFalse(order.hasPending)
        assertTrue(order.bufferedPages("g").isEmpty())
        assertEquals(0, order.poolSize)
        assertNull(order.planAhead())
        assertFalse(order.wantsAhead())

        // The user comes back: Grindr fetches page 2 itself, it is still sorted, and reading ahead goes on.
        val page2 = ask(order, server, 2)
        assertTrue(page2.fromNetwork)
        assertFalse(page2.passedThrough)
        assertEquals(listOf("p500", "p600", "p700", "p800"), page2.items)
        assertEquals(3, pump(order, server))
        assertEquals(listOf(3, 4, 5), order.bufferedPages("g"))
    }

    @Test
    fun anIdleGridKeepsThePagesThatGaveProfilesSoNothingIsLostOrShownTwice() {
        now = 0
        val order = newOrder()
        val server = oneOddPageServer()
        val before = scroll(order, server, 1..3)
        // Page 3 was shown with page 4's profiles; page 3's far profiles are held for later pages.
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), before[2].items)
        assertEquals(listOf(4, 5, 6), order.bufferedPages("g"))

        now = GridDistanceOrder.DEFAULT_IDLE_MS
        assertTrue("page 4 is still kept", order.hasPending)
        assertEquals("pages 5 and 6 gave nothing yet and are dropped; page 4 is kept", listOf(4), order.bufferedPages("g"))
        assertEquals("the pool holds exactly page 4's places", 4, order.poolSize)
        assertNull(order.planAhead())

        val after = scroll(order, server, 4..6)
        assertFalse("page 4 is served from what was kept", after[0].fromNetwork)
        val all = (before + after).flatMap { it.items!! }
        assertEquals(listOf(4, 4, 4, 4, 4, 2), (before + after).map { it.items!!.size })
        assertEquals("nothing shown twice", all.size, all.toSet().size)
        assertEquals("nothing lost", allSent(server).sorted(), all.sorted())
        assertEquals(0, order.poolSize)
    }

    @Test
    fun askingForAPageKeepsTheGridAwake() {
        now = 0
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        pump(order, server)
        now = 100_000
        assertFalse(ask(order, server, 2).fromNetwork)
        now = 200_000
        assertTrue(order.hasPending)
        now = 100_000 + GridDistanceOrder.DEFAULT_IDLE_MS
        // Pages 3 and 4 gave nothing to page 2 (it was filled with its own profiles): dropped.
        assertFalse(order.hasPending)
    }

    @Test
    fun aReadOnItsWayWhenTheGridGoesIdleIsThrownAway() {
        now = 0
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val ahead = order.planAhead()!!
        assertTrue(order.send(ahead))
        now = GridDistanceOrder.DEFAULT_IDLE_MS
        assertFalse(order.wantsAhead())
        assertTrue(ahead.isCancelled)
        land(order, server, ahead)
        assertEquals(0, order.poolSize)
        assertTrue(order.bufferedPages("g").isEmpty())
        val page2 = ask(order, server, 2)
        assertTrue(page2.fromNetwork)
        assertFalse(page2.passedThrough)
    }

    // --- Landing ---

    @Test
    fun aLandingRunsEachListenerOnceEvenWhenAddedLate() {
        val landing = Landing()
        var early = 0
        var late = 0
        landing.onDone { early++ }
        assertFalse(landing.isDone)
        assertFalse(landing.await(0))
        landing.signal()
        landing.signal()
        assertTrue(landing.isDone)
        assertTrue(landing.await(0))
        landing.onDone { late++ }
        landing.signal()
        assertEquals(1, early)
        assertEquals("a listener added after the signal runs at once, once", 1, late)
    }

    @Test
    fun aFailingListenerDoesNotStopTheOthers() {
        val landing = Landing()
        var ran = 0
        landing.onDone { throw IllegalStateException("x") }
        landing.onDone { ran++ }
        landing.signal()
        assertEquals(1, ran)
    }

    // --- page rule ---

    @Test
    fun otherItemsKeepTheirPlaces() {
        val order = newOrder()
        val server = server(
            1 to listOf(other("ad"), p("a", 300.0), p("b", 100.0), p("hidden", null), p("c", 200.0), other("row")),
            2 to near(400),
        )
        val out = ask(order, server, 1)
        assertEquals(listOf("ad", "b", "c", "hidden", "a", "row"), out.items)
    }

    @Test
    fun tiesKeepTheServersOrderAcrossPages() {
        val order = newOrder()
        val server = server(
            1 to listOf(p("a", 50.0)),
            2 to listOf(p("x", 100.0), p("y", 300.0)),
            3 to listOf(p("z", 100.0), p("w", 400.0)),
            4 to near(500),
        )
        ask(order, server, 1)
        pump(order, server)
        assertEquals(listOf("x", "z"), ask(order, server, 2).items)
    }

    @Test
    fun pageOneStartsTheGridOver() {
        val order = newOrder()
        val server = oneOddPageServer()
        scroll(order, server, 1..3)
        assertEquals(listOf(4, 5, 6), order.bufferedPages("g"))

        val again = ask(order, server, 1)
        assertEquals(listOf("p100", "p200", "p300", "p400"), again.items)
        assertTrue(again.fromNetwork)
        assertTrue(order.bufferedPages("g").isEmpty())
        assertEquals(0, order.poolSize)
        assertTrue(ask(order, server, 2).fromNetwork)
    }

    @Test
    fun aRequestWithNoPageNumberIsPageOne() {
        val order = newOrder()
        val server = oneOddPageServer()
        assertEquals(listOf("p100", "p200", "p300", "p400"), ask(order, server, null).items)
        assertTrue(ask(order, server, 2).fromNetwork)
    }

    @Test
    fun aShuffledPageIsLeftAloneAndLaterPagesToo() {
        val order = newOrder()
        val server = server(1 to near(300, 100, 200), 2 to near(600, 400, 500), shuffled = setOf(1, 2))
        val first = ask(order, server, 1)
        assertEquals(listOf("p300", "p100", "p200"), first.items)
        assertNotNull(first.note)
        assertEquals("nothing is read ahead after a shuffled page", 0, pump(order, server))
        val second = ask(order, server, 2)
        assertTrue(second.passedThrough)
        assertEquals(listOf("p600", "p400", "p500"), second.items)
        assertEquals(listOf(1, 2), server.requests)
    }

    @Test
    fun anUnreadablePageFetchedAheadIsShownAsSentAndSortingStops() {
        val order = newOrder()
        val server = server(
            1 to near(100, 200),
            2 to near(30000, 300),
            3 to listOf(GridItem.Unreadable("x"), p("p400", 400.0)),
            4 to near(500),
        )
        ask(order, server, 1)
        assertEquals("reading ahead stops at the unreadable page", 2, pump(order, server))
        assertEquals(listOf("p300", "p30000"), ask(order, server, 2).items)
        val page3 = ask(order, server, 3)
        assertFalse("fetched ahead, not asked again", page3.fromNetwork)
        assertEquals(listOf("x", "p400"), page3.items)
        assertNotNull(page3.note)
        assertTrue(ask(order, server, 4).passedThrough)
        assertEquals(listOf(1, 2, 3, 4), server.requests)
    }

    @Test
    fun aPageWithNoItemListIsLeftAsSent() {
        val order = newOrder()
        val server = server(1 to near(100), 2 to null, 3 to near(200))
        ask(order, server, 1)
        pump(order, server)
        val page2 = ask(order, server, 2)
        assertNull(page2.items.takeIf { it!!.isNotEmpty() })
        assertNotNull(page2.note)
        assertFalse(page2.note!!.contains("added"))
        assertTrue(ask(order, server, 3).passedThrough)
    }

    // --- pass-through ---

    @Test
    fun aPageOutOfTurnPassesThroughAndSortingStops() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val skipped = ask(order, server, 3)
        assertTrue(skipped.passedThrough)
        assertNotNull(skipped.note)
        assertEquals(0, pump(order, server))
        assertTrue(ask(order, server, 4).passedThrough)
    }

    @Test
    fun aReadThatLandsAfterThePageCameOutOfTurnIsGivenAsSentWithoutASecondRequest() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val ahead = order.planAhead()!!
        assertTrue(order.send(ahead))
        assertTrue(ask(order, server, 3).passedThrough)
        assertFalse("a read on its way is kept for when its page is asked", ahead.isCancelled)
        land(order, server, ahead)
        assertEquals(listOf(2), order.bufferedPages("g"))
        val page2 = ask(order, server, 2)
        assertFalse(page2.fromNetwork)
        assertEquals(listOf("p500", "p600", "p700", "p800"), page2.items)
        assertEquals(listOf(1, 3, 2), server.requests)
        assertEquals(0, order.poolSize)
    }

    @Test
    fun aRefreshInTheMiddleRebuildsFromTheServersPagesWithoutDuplicates() {
        val order = newOrder()
        val server = oneOddPageServer()
        scroll(order, server, 1..3) // pages 4, 5, 6 are fetched ahead; earlier pages showed some of their profiles
        // Grindr 26.0.1 refreshes at the page in view (3), then fills in 2 before it and 4 after it.
        val list = listOf(ask(order, server, 3), ask(order, server, 2), ask(order, server, 4))
        assertTrue(list[0].passedThrough)
        assertTrue(list[1].passedThrough)
        assertFalse("page 4 was fetched ahead: given as the server sent it, no second request", list[2].fromNetwork)
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), list[2].items)
        val shown = list.flatMap { it.items!! }
        assertEquals("the rebuilt list has every profile once", shown.size, shown.toSet().size)
        assertEquals(1, server.requests.count { it == 4 })
    }

    @Test
    fun theSamePageAskedAgainIsNotReplayed() {
        val order = newOrder()
        val server = oneOddPageServer()
        scroll(order, server, 1..3)
        val again = ask(order, server, 3)
        assertTrue(again.passedThrough)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), again.items)
    }

    @Test
    fun aFailedRequestCanBeAskedAgain() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        server.failOwn += 2
        assertTrue(ask(order, server, 2).failed)
        val retry = ask(order, server, 2)
        assertEquals(listOf("p500", "p600", "p700", "p800"), retry.items)
        assertFalse(retry.passedThrough)
    }

    @Test
    fun aRoundOvertakenByPageOneChangesNothing() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        ask(order, server, 2)
        val round = (order.start("g", 3) as GridDistanceOrder.Start.Own).round

        // The user pulls to refresh while page 3 is on its way.
        assertEquals(listOf("p100", "p200", "p300", "p400"), ask(order, server, 1).items)

        assertTrue(round.isStale)
        assertNull("the stale round gives its own page back as it is", round.received(server.fetch(3)!!, "own3"))
        assertTrue(order.bufferedPages("g").isEmpty())
        assertEquals(0, order.poolSize)
    }

    @Test
    fun anotherGridNeverSeesOrChangesThisGrid() {
        val order = newOrder()
        val a = oneOddPageServer()
        val b = server(1 to near(5000, 6000, 7000, 8000), 2 to near(9000), 4 to near(9999))
        scroll(order, a, 1..3, grid = "A")
        assertEquals(listOf(4, 5, 6), order.bufferedPages("A"))

        // A page 2 or 4 with other settings, in the middle of grid A: not grid A's, so passed on.
        assertTrue(ask(order, b, 4, grid = "B").passedThrough)
        assertTrue(ask(order, b, 2, grid = "B").passedThrough)
        // Grid B starts without touching grid A.
        assertEquals(listOf("p5000", "p6000", "p7000", "p8000"), ask(order, b, 1, grid = "B").items)
        assertEquals(listOf(4, 5, 6), order.bufferedPages("A"))

        val page4 = ask(order, a, 4, grid = "A")
        assertFalse(page4.fromNetwork)
        assertEquals(listOf("p1300", "p1400", "p1500", "p1600"), page4.items)
    }

    @Test
    fun theMostRecentlyUsedGridIsReadAheadFirst() {
        val order = newOrder()
        val a = oneOddPageServer()
        val b = sixNearPages()
        ask(order, a, 1, grid = "A")
        ask(order, b, 1, grid = "B")
        val first = order.planAhead()!!
        assertEquals("B", first.identity)
        val second = order.planAhead()!!
        assertEquals("A", second.identity)
        assertNull("one read per grid at a time", order.planAhead())
    }

    @Test
    fun atMostFourGridsAreKept() {
        val order = newOrder()
        val servers = (1..5).associate { "G$it" to oneOddPageServer() }
        ask(order, servers.getValue("G1"), 1, grid = "G1")
        val ahead = order.planAhead()!!
        for (i in 2..5) ask(order, servers.getValue("G$i"), 1, grid = "G$i")
        assertTrue("the oldest grid was dropped and its read called off", ahead.isCancelled)
        assertEquals(setOf("G2", "G3", "G4", "G5"), order.identities())
        assertTrue(ask(order, servers.getValue("G1"), 2, grid = "G1").passedThrough)
    }

    // --- switch off, hook problems ---

    @Test
    fun switchingOffStillShowsPagesFetchedAheadThenPassesThrough() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        pump(order, server, max = 2)
        val onItsWay = order.planAhead()!!
        assertEquals(4, onItsWay.pageNumber)
        assertTrue(order.send(onItsWay))

        order.drain()
        assertTrue(order.hasPending)
        assertNull("nothing new is read ahead", order.planAhead())
        val page2 = ask(order, server, 2, sorting = false)
        assertFalse(page2.fromNetwork)
        assertEquals(listOf("p500", "p600", "p700", "p800"), page2.items)
        // The read already on its way still counts.
        land(order, server, onItsWay)
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), ask(order, server, 3, sorting = false).items)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), ask(order, server, 4, sorting = false).items)
        assertFalse(order.hasPending)
        assertTrue(ask(order, server, 5, sorting = false).passedThrough)
        assertEquals((1..5).toList(), server.requests)
        assertEquals(0, order.poolSize)
    }

    @Test
    fun switchingOffCallsOffAQueuedRead() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val queued = order.planAhead()!!
        order.drain()
        assertTrue(queued.isCancelled)
        assertFalse(order.send(queued))
        assertTrue(ask(order, server, 2, sorting = false).passedThrough)
    }

    @Test
    fun aPageTheHookCouldNotShowMakesTheGridPassThrough() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        pump(order, server)
        val start = order.start("g", 2) as GridDistanceOrder.Start.Serve
        assertNotNull(order.servedFailed("g", start.served))
        // Grindr got page 2 as sent; pages 3 and 4 (fetched ahead, nothing of them shown) are given as sent too.
        val page3 = ask(order, server, 3)
        assertFalse(page3.fromNetwork)
        assertEquals(listOf("p20000", "p21000", "p22000", "p23000"), page3.items)
        assertEquals(listOf("p900", "p1000", "p1100", "p1200"), ask(order, server, 4).items)
        assertTrue(ask(order, server, 5).passedThrough)
        assertEquals((1..5).toList(), server.requests)
    }

    @Test
    fun abandonAfterAnOwnPageMakesTheGridPassThrough() {
        val order = newOrder()
        val server = oneOddPageServer()
        ask(order, server, 1)
        val round = (order.start("g", 2) as GridDistanceOrder.Start.Own).round
        assertNotNull(round.received(server.fetch(2)!!, source(server, 2).also { sent[it] = server.pages.getValue(2).first!! }))
        assertTrue(round.abandon("test").contains("left as the server sends it"))
        assertEquals(0, pump(order, server))
        assertTrue(ask(order, server, 3).passedThrough)
    }

    // --- invariants ---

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
            // A second grid (other settings) that Grindr opens now and then in between.
            val otherServer = sixNearPages()
            val serverOf = { identity: String -> if (identity == "o") otherServer else server }
            // Sometimes the switch goes off part way through.
            val switchOffAt = if (random.nextInt(4) == 0) random.nextInt(2, pageCount + 2) else Int.MAX_VALUE
            var idled = false

            val order = newOrder(maxAhead = random.nextInt(1, 4))
            val shown = mutableListOf<String>()
            for (n in 1..pageCount) {
                // Background work before Grindr asks: some reads done, maybe one waiting for its pace or on its way.
                pump(order, serverOf, max = random.nextInt(0, 4))
                if (random.nextInt(6) == 0) ask(order, otherServer, 1, grid = "o")
                if (random.nextInt(10) == 0) {
                    // The user leaves the grid for a while.
                    now += GridDistanceOrder.DEFAULT_IDLE_MS
                    idled = true
                }
                var pending: GridDistanceOrder<String, String>.Ahead? = null
                var pendingSent = false
                when (random.nextInt(3)) {
                    0 -> pending = order.planAhead()
                    1 -> pending = order.planAhead()?.also { pendingSent = order.send(it) }
                }

                val sorting = n < switchOffAt
                if (!sorting && random.nextBoolean()) order.drain()
                val canWait = random.nextInt(4) != 0
                var out = ask(order, server, n, sorting = sorting, canWait = canWait)
                if (out.failed) out = ask(order, server, n, sorting = sorting, canWait = canWait)
                // A page whose profiles all hide their distance stops sorting: later pages then pass through.
                assertFalse("seed $seed page $n", out.failed)

                // The read that was waiting or on its way, if it wasn't for this page: it finishes now.
                pending?.let { a ->
                    if (pendingSent) {
                        if (!a.landing.isDone) land(order, serverOf(a.identity), a)
                    } else if (order.send(a)) {
                        land(order, serverOf(a.identity), a)
                    }
                }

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
            if (!idled) {
                // Going idle drops pages fetched ahead that gave nothing yet; Grindr then fetches them again.
                assertEquals("seed $seed: each page fetched once", server.requests.size, server.requests.toSet().size)
            }
            assertEquals("seed $seed: pages fetched ahead are all shown", 0, order.poolSize("g"))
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
