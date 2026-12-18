package com.grindrplus.hooks.grid

import kotlin.math.ceil

/** One item of a grid page, as the hook read it from Grindr's page. */
sealed class GridItem<out T> {
    abstract val value: T

    /** A profile tile. [distanceMeters] is null when the profile hides its distance (or it couldn't be read). */
    data class Profile<out T>(override val value: T, val distanceMeters: Double?) : GridItem<T>()

    /** Anything that is not a profile tile (ads, rows, headers, upgrade cards...): never moved. */
    data class Other<out T>(override val value: T) : GridItem<T>()

    /** An item whose kind couldn't be read: the whole page is then left as the server sent it. */
    data class Unreadable<out T>(override val value: T) : GridItem<T>()
}

/**
 * One grid page in the order the server sent it.
 * [pageNumber] is the page that was asked for; [nextPage] is null on the last page; [items] is null when the page
 * had no readable item list.
 */
data class GridPage<out T>(
    val pageNumber: Int?,
    val nextPage: Int?,
    val shuffled: Boolean,
    val items: List<GridItem<T>>?,
)

/** What to show for a page. [note] is one plain line for the log when something about the page was odd. */
sealed class GridResult<out T> {
    abstract val note: String?

    /** Show the page with these items, in this order. */
    data class Reordered<out T>(val items: List<T>, override val note: String? = null) : GridResult<T>()

    /** Show the page exactly as the server sent it. */
    data class Unchanged(override val note: String? = null) : GridResult<Nothing>()
}

/**
 * A page ready to give Grindr: [source] is the server's answer for page [pageNumber] (as the hook keeps it), and
 * [result] says whether its items are shown as sent or in a new order.
 */
data class GridServed<out T, out S>(val pageNumber: Int, val source: S, val result: GridResult<T>)

/**
 * Keeps Grindr's grid in distance order without ever making a page shorter, by reading ahead.
 *
 * Every grid is told apart by its identity: the request's settings with the page number left out (see
 * [GridAddress]). Each grid has its own state; a request of one grid never sees or changes another grid's pages.
 *
 * For each grid page Grindr asks for, the hook calls [start] and follows what it says:
 * - [Start.PassThrough]: send Grindr's request as usual and leave the answer alone.
 * - [Start.Serve]: answer at once with this page (one the mod fetched earlier); nothing is sent.
 * - [Start.Round]: send Grindr's own request, hand the answer to [Round.received]; while [Round.nextAhead] names a
 *   page, wait a moment, fetch it with Grindr's request (only the page number changed) and hand it to
 *   [Round.aheadReceived]; then [Round.finish] gives the page to show.
 *
 * Only a page fetched from the network can wait for read-ahead. A page read ahead earlier is always answered at
 * once.
 *
 * The rule, per page shown (N = the number of its profile tiles that carry a distance):
 * - Every other item (ads, rows, headers, profiles without a distance) keeps its place, and each of the N profile
 *   places gets one profile, so a page always has exactly as many profiles as the server sent for it.
 * - The pool holds the profiles of every fetched page that isn't shown yet. A page shows the N closest of the pool,
 *   closest first; ties keep the server's order. So the pool always holds exactly as many profiles as the pages
 *   fetched but not shown have places: it never runs short, and it is empty once the last page is shown.
 * - Read-ahead (only while Grindr waits for a page from the network): read the next page while all of these hold:
 *   - the pool has fewer "near" profiles than this page has profile places; near means no farther than `reach * reachFactor + reachSlackMeters`, where reach is the farthest near profile
 *     shown so far (on page 1: the closest quarter of page 1's own profiles);
 *   - every page read so far in this round brought at least one profile that would be shown before the page the
 *     server put it on (read-ahead has to pay for itself);
 *   - on page 1, nothing was read yet (page 1 waits for at most one page);
 *   - fewer than [maxAhead] pages are read ahead, the server has more pages, and no read-ahead failed this round.
 *   When a read brings nothing that moves forward, the gap is accepted: this page's profiles all count as near, so
 *   the same gap doesn't cause reading on every later page.
 * - On the last page, anything still in the pool is added at its end (normally nothing).
 * - Page 1 (or a request with no page number) starts that grid over.
 * - A shuffled page, a page with an unexpected shape, a page asked for out of turn, or a problem in the hook makes
 *   that grid pass through from then on: pages already read ahead are given exactly as the server sent them
 *   (none of their profiles was shown, see below), everything else goes to the server as usual.
 * - [drain] (switch off): no more reading ahead; pages already read ahead are still shown in distance order (some
 *   of their profiles may already be on earlier pages), then the grid passes through.
 *
 * Why pass-through is safe: profiles only move to earlier pages from pages read ahead, and only while those pages are
 * then also shown by this rule. A grid stops sorting either on a page the mod didn't sort (then nothing of the pages
 * read ahead was shown yet) or because Grindr rebuilt its list (refresh or jump), where every page shown afterwards
 * is the server's own.
 *
 * Plain Kotlin with no Android or Xposed types, so it can be unit-tested. Safe to call from several threads; a
 * round overtaken by a newer page 1 of its grid, or by a stop, goes stale and changes nothing.
 */
class GridDistanceOrder<T, S>(
    private val maxAhead: Int = DEFAULT_MAX_AHEAD,
    private val reachFactor: Double = DEFAULT_REACH_FACTOR,
    private val reachSlackMeters: Double = DEFAULT_REACH_SLACK_METERS,
    private val startShare: Double = DEFAULT_START_SHARE,
    private val maxGrids: Int = DEFAULT_MAX_GRIDS,
) {
    sealed class Start<T, S> {
        class PassThrough<T, S>(val note: String?) : Start<T, S>()
        class Serve<T, S>(val served: GridServed<T, S>) : Start<T, S>()
        class Round<T, S>(val round: GridDistanceOrder<T, S>.Round) : Start<T, S>()
    }

    internal enum class Mode { SORTING, DRAINING, PASSING }

    internal class Held<T>(val value: T, val distance: Double, val order: Long, val page: Int)

    /** A fetched page waiting to be shown. [usable] false: shown as sent (see [why]). */
    internal class Fetched<T, S>(
        val number: Int,
        val page: GridPage<T>,
        val source: S,
        val usable: Boolean,
        val why: String?,
        val slots: List<Int>,
    )

    /** One grid's state. */
    internal inner class Grid {
        var generation = 0L
        var mode = Mode.SORTING
        var expected: Int? = null
        var active: Round? = null
        val buffer = ArrayDeque<Fetched<T, S>>()
        var aheadNext: Int? = null
        val pool = ArrayList<Held<T>>()
        var reach: Double? = null
        var nextOrder = 0L
    }

    private val closestFirst = compareBy<Held<T>>({ it.distance }, { it.order })

    /** Grids by identity, least recently used first. */
    private val grids = LinkedHashMap<String, Grid>(8, 0.75f, true)

    /** Profiles fetched but not shown yet, in all grids. */
    val poolSize: Int
        @Synchronized get() = grids.values.sumOf { it.pool.size }

    /** Page numbers read ahead and not shown yet, in [identity]'s grid, in order. */
    @Synchronized
    fun bufferedPages(identity: String): List<Int> = grids[identity]?.buffer?.map { it.number }.orEmpty()

    /** True while some grid still has pages read ahead: the hook then keeps answering them, even when off. */
    val hasPending: Boolean
        @Synchronized get() = grids.values.any { it.buffer.isNotEmpty() }

    /**
     * Grindr asks for page [pageNumber] of the grid [identity]. With [sorting] false (the switch is off) only pages
     * already read ahead are answered; nothing new is sorted.
     */
    @Synchronized
    fun start(identity: String, pageNumber: Int?, sorting: Boolean = true): Start<T, S> {
        val number = pageNumber ?: 1
        if (number <= 1) {
            if (!sorting) {
                grids.remove(identity)
                return Start.PassThrough(null)
            }
            val grid = Grid()
            grids.remove(identity)?.let { grid.generation = it.generation + 1 }
            grids[identity] = grid
            while (grids.size > maxGrids) {
                val eldest = grids.keys.first()
                grids.remove(eldest)
            }
            return newRound(grid, 1)
        }
        val grid = grids[identity] ?: return Start.PassThrough(null)
        if (!sorting && grid.mode == Mode.SORTING) toDraining(grid)

        when (grid.mode) {
            Mode.PASSING -> return asSentOrPass(identity, grid, number, null)
            Mode.DRAINING -> {
                val head = grid.buffer.firstOrNull()
                if (head == null || head.number != number || number != grid.expected) {
                    return asSentOrPass(identity, grid, number, "Grid page $number came out of turn while finishing the pages read ahead")
                }
                grid.buffer.removeFirst()
                val served = serve(grid, head, gapAccepted = false)
                if (grid.buffer.isEmpty()) toPassing(grid)
                return Start.Serve(served)
            }
            Mode.SORTING -> Unit
        }

        if (grid.active != null || number != grid.expected) {
            toPassing(grid)
            return asSentOrPass(identity, grid, number, "Grid page $number came when page ${grid.expected ?: "none"} was expected (Grindr rebuilt its list?); this grid is left as the server sends it until it starts over")
        }
        val head = grid.buffer.firstOrNull()
        if (head == null) return newRound(grid, number)
        if (head.number != number) {
            toPassing(grid)
            return asSentOrPass(identity, grid, number, "Grid page $number was asked for, but page ${head.number} was read ahead; this grid is left as the server sends it until it starts over")
        }
        // A page read ahead: answered at once, never waits.
        grid.buffer.removeFirst()
        return Start.Serve(serve(grid, head, gapAccepted = false))
    }

    /** Switch off: every grid stops reading ahead but still shows its pages read ahead in distance order. */
    @Synchronized
    fun drain() {
        for (grid in grids.values) if (grid.mode == Mode.SORTING) toDraining(grid)
    }

    /** Forgets everything. Only for a fresh start: pages read ahead are dropped (Grindr then fetches them itself). */
    @Synchronized
    fun reset() {
        for (grid in grids.values) grid.generation++
        grids.clear()
    }

    /**
     * The hook couldn't give Grindr the page [served] it got from [start] (it gave the server's page instead):
     * [identity]'s grid passes through from now on.
     */
    @Synchronized
    fun servedFailed(identity: String, served: GridServed<T, S>): String {
        grids[identity]?.let { toPassing(it) }
        return "Couldn't show grid page ${served.pageNumber} in distance order; this grid is left as the server sends it until it starts over"
    }

    /** One page Grindr asked for and the mod fetches from the network, from [start] to [finish]. */
    inner class Round internal constructor(
        val pageNumber: Int,
        private val grid: Grid,
        private val gen: Long,
    ) {
        internal var current: Fetched<T, S>? = null
        private var aheadFailed = false
        private var reads = 0
        private var fruitless = false
        private var done = false

        /** True once a newer page 1 of this grid, or a stop, overtook this round: it then changes nothing. */
        val isStale: Boolean
            get() = synchronized(this@GridDistanceOrder) { !isLive() }

        /** The server's answer for this page, once received (give it to Grindr as it is if [finish] is null). */
        val source: S?
            get() = synchronized(this@GridDistanceOrder) { current?.source }

        /** Grindr's own page came back from the server. */
        fun received(page: GridPage<T>, source: S) = synchronized(this@GridDistanceOrder) {
            if (isLive() && current == null) {
                val fetched = fetched(pageNumber, page, source)
                current = fetched
                admit(grid, fetched)
            }
        }

        /**
         * Grindr didn't get this page (its request failed, or the answer wasn't a page). Nothing changes, so Grindr
         * can ask for the same page again; a page already in hand is kept and given then without a new request.
         */
        fun dropped() = synchronized(this@GridDistanceOrder) {
            if (isLive()) {
                current?.let { grid.buffer.addFirst(it) }
                grid.active = null
                done = true
            }
        }

        /**
         * Something went wrong in the hook and Grindr gets this page as the server sent it (before or after
         * [finish]): this grid passes through from now on. Pages read ahead are then given as the server sent them.
         */
        fun abandon(why: String): String = synchronized(this@GridDistanceOrder) {
            if (gen == grid.generation && grids.values.any { it === grid }) {
                if (!done) {
                    current?.let { cur -> grid.pool.removeAll { it.page == cur.number } }
                    grid.active = null
                    done = true
                }
                toPassing(grid)
                "$why; this grid is left as the server sends it until it starts over"
            } else {
                why
            }
        }

        /** The page to read ahead now, or null when the stop rule says stop. */
        fun nextAhead(): Int? = synchronized(this@GridDistanceOrder) {
            val cur = current
            if (!isLive() || cur == null || !cur.usable || aheadFailed || fruitless) return@synchronized null
            if (grid.mode != Mode.SORTING) return@synchronized null
            if (pageNumber <= 1 && reads >= 1) return@synchronized null
            if (grid.buffer.size >= maxAhead) return@synchronized null
            val next = grid.aheadNext ?: return@synchronized null
            val limit = nearLimit(grid, cur)
            val near = grid.pool.count { it.distance <= limit }
            if (near >= cur.slots.size) null else next
        }

        /** A page read ahead came back: [page] null means the request failed (nothing is kept). */
        fun aheadReceived(number: Int, page: GridPage<T>?, source: S?) = synchronized(this@GridDistanceOrder) {
            val cur = current
            if (!isLive() || cur == null) return@synchronized
            reads++
            if (page == null || source == null || number != grid.aheadNext) {
                aheadFailed = true
                return@synchronized
            }
            val fetched = fetched(number, page, source)
            val placesBefore = placesBeforeNext(grid, cur)
            grid.buffer.addLast(fetched)
            admit(grid, fetched)
            if (!fetched.usable) return@synchronized
            // Pays for itself only if one of its profiles would be shown before the server's page for it.
            val movesForward = grid.pool.sortedWith(closestFirst).take(placesBefore).any { it.page == number }
            if (!movesForward) fruitless = true
        }

        /** The page to show, or null when this round went stale (give Grindr [source] as it is then). */
        fun finish(): GridServed<T, S>? = synchronized(this@GridDistanceOrder) {
            val cur = current
            if (!isLive() || cur == null) return@synchronized null
            done = true
            grid.active = null
            serve(grid, cur, gapAccepted = fruitless)
        }

        private fun isLive(): Boolean =
            !done && gen == grid.generation && grid.active === this && grids.values.any { it === grid }
    }

    private fun newRound(grid: Grid, number: Int): Start<T, S> {
        val round = Round(number, grid, grid.generation)
        grid.active = round
        return Start.Round(round)
    }

    /** In a grid that passes through: a page read ahead is given as the server sent it, anything else goes out. */
    private fun asSentOrPass(identity: String, grid: Grid, number: Int, note: String?): Start<T, S> {
        val fetched = grid.buffer.firstOrNull { it.number == number }
        if (fetched != null) {
            grid.buffer.remove(fetched)
            grid.pool.removeAll { it.page == number }
        }
        if (grid.buffer.isEmpty() && grid.mode == Mode.PASSING && grid.active == null) grid.pool.clear()
        if (fetched == null) return Start.PassThrough(note)
        return Start.Serve(GridServed(number, fetched.source, GridResult.Unchanged(note)))
    }

    private fun toDraining(grid: Grid) {
        grid.mode = if (grid.buffer.isEmpty()) Mode.PASSING else Mode.DRAINING
    }

    private fun toPassing(grid: Grid) {
        grid.mode = Mode.PASSING
        grid.generation++
        grid.active = null
    }

    private fun fetched(number: Int, page: GridPage<T>, source: S): Fetched<T, S> {
        val items = page.items
        val profiles = items?.filterIsInstance<GridItem.Profile<T>>().orEmpty()
        val why = when {
            page.shuffled -> "the page is shuffled"
            items == null -> "the page had no item list"
            items.any { it is GridItem.Unreadable<*> } -> "a grid item could not be read"
            profiles.isNotEmpty() && profiles.none { usable(it.distanceMeters) } -> "no profile on the page has a distance"
            else -> null
        }
        val slots = if (why != null || items == null) emptyList() else
            items.indices.filter { i -> usable((items[i] as? GridItem.Profile<T>)?.distanceMeters) }
        return Fetched(number, page, source, why == null, why, slots)
    }

    /** Puts a usable fetched page's profiles in the pool and moves the read-ahead point past it. */
    private fun admit(grid: Grid, fetched: Fetched<T, S>) {
        grid.aheadNext = if (fetched.usable) fetched.page.nextPage else null
        if (!fetched.usable) return
        val items = fetched.page.items ?: return
        for (i in fetched.slots) {
            val p = items[i] as GridItem.Profile<T>
            grid.pool += Held(p.value, p.distanceMeters!!, grid.nextOrder++, fetched.number)
        }
    }

    /** Profile places of the page being shown and of the pages read ahead (all shown before the next page read). */
    private fun placesBeforeNext(grid: Grid, cur: Fetched<T, S>): Int =
        cur.slots.size + grid.buffer.sumOf { it.slots.size }

    private fun nearLimit(grid: Grid, cur: Fetched<T, S>): Double {
        val base = grid.reach ?: run {
            val items = cur.page.items.orEmpty()
            val own = cur.slots.map { (items[it] as GridItem.Profile<T>).distanceMeters!! }.sorted()
            if (own.isEmpty()) return Double.MAX_VALUE
            val k = maxOf(1, ceil(own.size * startShare).toInt())
            own[k - 1]
        }
        return base * reachFactor + reachSlackMeters
    }

    private fun serve(grid: Grid, cur: Fetched<T, S>, gapAccepted: Boolean): GridServed<T, S> {
        val items = cur.page.items
        if (!cur.usable || items == null) {
            // Read-ahead stops at such a page, so nothing of a later page is in the pool here; pages before it are
            // all shown, so the pool is empty unless something went wrong.
            val left = grid.pool.sortedWith(closestFirst)
            grid.pool.clear()
            toPassing(grid)
            val base = "Grid page ${cur.number} left as it is: ${cur.why}; this grid is left as the server sends it until it starts over"
            if (left.isEmpty()) return GridServed(cur.number, cur.source, GridResult.Unchanged(base))
            if (items == null) {
                return GridServed(cur.number, cur.source, GridResult.Unchanged("$base (${left.size} profiles could not be shown)"))
            }
            return GridServed(
                cur.number, cur.source,
                GridResult.Reordered(items.map { it.value } + left.map { it.value }, "$base (${left.size} held-back profiles added at its end)")
            )
        }

        val limit = nearLimit(grid, cur)
        val sorted = grid.pool.sortedWith(closestFirst)
        if (sorted.size < cur.slots.size) {
            // Can't happen (the pool always covers the pages not shown yet); never make a page shorter.
            toPassing(grid)
            return GridServed(cur.number, cur.source, GridResult.Unchanged("Grid page ${cur.number}: too few profiles in hand; left as it is"))
        }
        val released = sorted.take(cur.slots.size)
        val releasedSet = released.toHashSet()
        grid.pool.removeAll { it in releasedSet }

        val counted = if (gapAccepted) released else released.filter { it.distance <= limit }
        counted.maxOfOrNull { it.distance }?.let { grid.reach = maxOf(grid.reach ?: 0.0, it) }

        val out = ArrayList<T>(items.size)
        val slotSet = cur.slots.toHashSet()
        var next = 0
        for (i in items.indices) {
            out.add(if (i in slotSet) released[next++].value else items[i].value)
        }

        if (cur.page.nextPage == null) {
            grid.pool.sortedWith(closestFirst).forEach { out.add(it.value) }
            grid.pool.clear()
            toPassing(grid)
        } else {
            grid.expected = cur.page.nextPage
        }

        val sameAsSent = out.size == items.size && out.indices.all { out[it] === items[it].value }
        return GridServed(cur.number, cur.source, if (sameAsSent) GridResult.Unchanged() else GridResult.Reordered(out))
    }

    private fun usable(distance: Double?): Boolean = distance != null && distance.isFinite() && distance >= 0.0

    companion object {
        const val DEFAULT_MAX_AHEAD = 3
        const val DEFAULT_REACH_FACTOR = 2.0
        const val DEFAULT_REACH_SLACK_METERS = 2000.0
        const val DEFAULT_START_SHARE = 0.25
        const val DEFAULT_MAX_GRIDS = 4
    }
}
