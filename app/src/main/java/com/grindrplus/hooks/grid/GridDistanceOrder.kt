package com.grindrplus.hooks.grid

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
 * A one-time signal: set once when a read-ahead ends (it came back, failed, or was called off). Waiting code either
 * blocks on [await] or registers a listener with [onDone]. Listeners run on the thread that sets the signal, maybe
 * while [GridDistanceOrder] holds its lock: they must only hand the work on (start a task), never call back into
 * the order directly.
 */
class Landing {
    private val latch = CountDownLatch(1)
    private val listeners = ArrayList<() -> Unit>()
    private var done = false

    val isDone: Boolean
        get() = synchronized(this) { done }

    fun signal() {
        val toRun: List<() -> Unit>
        synchronized(this) {
            if (done) return
            done = true
            toRun = ArrayList(listeners)
            listeners.clear()
        }
        latch.countDown()
        toRun.forEach { runCatching { it() } }
    }

    fun onDone(listener: () -> Unit) {
        val now = synchronized(this) {
            if (done) true else {
                listeners += listener
                false
            }
        }
        if (now) runCatching { listener() }
    }

    /** Waits up to [ms] for the signal; true when it was set. */
    fun await(ms: Long): Boolean = latch.await(ms, TimeUnit.MILLISECONDS)
}

/**
 * Keeps Grindr's grid in distance order without ever making a page shorter, by fetching pages ahead in the
 * background.
 *
 * Every grid is told apart by its identity: the request's settings with the page number left out (see
 * [GridAddress]). Each grid has its own state; a request of one grid never sees or changes another grid's pages.
 *
 * For each grid page Grindr asks for, the hook calls [start] and follows what it says:
 * - [Start.PassThrough]: send Grindr's request as usual and leave the answer alone.
 * - [Start.Serve]: answer at once with this page (one fetched ahead earlier); nothing is sent.
 * - [Start.Own]: send Grindr's own request now and give the answer to [Round.received], which gives the page to
 *   show at once (or [Round.dropped] when the request failed or the answer isn't a page).
 * - [Start.Join]: a background read of exactly this page is on its way. Wait for its [Ahead.landing], then call
 *   [joined] and follow what that says (it never says Join again). This is the only wait Grindr ever gets.
 *
 * Background reads (the hook runs one at a time, never on Grindr's main thread): [planAhead] names the next page
 * to fetch; the hook waits the pace, calls [send] (false: called off meanwhile, send nothing), fetches the page with
 * Grindr's own request (only the page number changed), and hands the answer to [landed] (null page: it failed).
 * Then it asks [planAhead] again, until it says null. After every page given to Grindr the hook starts this again.
 *
 * The rule, per page shown (N = the number of its profile tiles that carry a distance):
 * - Every other item (ads, rows, headers, profiles without a distance) keeps its place, and each of the N profile
 *   places gets one profile, so a page always has exactly as many profiles as the server sent for it.
 * - The pool holds the profiles of every fetched page that isn't shown yet. A page shows the N closest of the pool,
 *   closest first; ties keep the server's order. So the pool always holds exactly as many profiles as the pages
 *   fetched but not shown have places: it never runs short, and it is empty once the last page is shown.
 * - Page 1 (or a request with no page number) starts that grid over (a new round): nothing is fetched ahead before
 *   it, so it is sorted among its own profiles. It also calls off that grid's background work.
 * - After each page shown, keep up to [maxAhead] pages fetched ahead of it (fewer near the server's last page).
 *   A queued read (still waiting for its pace) of the page Grindr asks for is called off and Grindr's own request
 *   fetches it; a read of that page already on its way is joined. A failed read stops reading ahead for that round
 *   (never retried); Grindr then fetches that page itself.
 * - On the last page, anything still in the pool is added at its end (normally nothing).
 * - A shuffled page, a page with an unexpected shape, a page asked for out of turn, or a problem in the hook makes
 *   that grid pass through from then on: pages already fetched ahead are given exactly as the server sent them
 *   (no second request), everything else goes to the server as usual.
 * - [drain] (switch off): no new reads; pages already fetched (and one already on its way) are still shown in
 *   distance order, then the grid passes through.
 * - A grid with no page asked for [idleMs] goes idle (checked on every call): its background work stops, and the
 *   pages fetched ahead that gave no profile to a page already shown are dropped (Grindr fetches them itself
 *   later). Pages that did give profiles are kept, because dropping them would show those profiles twice and lose
 *   the far profiles held back for them. The next page Grindr asks for ends the idle time and the round goes on.
 * - At most [maxGrids] grids are kept; the least recently used one is dropped first.
 *
 * Why pass-through is safe: profiles only move to earlier pages from pages fetched ahead, and only while those pages
 * are then also shown by this rule. A grid stops sorting either on a page the mod didn't sort (then nothing of the
 * pages fetched ahead was shown yet) or because Grindr rebuilt its list (refresh or jump), where every page shown
 * afterwards is the server's own.
 *
 * Plain Kotlin with no Android or Xposed types, so it can be unit-tested; [clock] gives the time in ms. Safe to call
 * from several threads; a round or read overtaken by a newer page 1 of its grid, or by a stop, changes nothing.
 */
class GridDistanceOrder<T, S>(
    private val maxAhead: Int = DEFAULT_MAX_AHEAD,
    private val maxGrids: Int = DEFAULT_MAX_GRIDS,
    private val idleMs: Long = DEFAULT_IDLE_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    sealed class Start<T, S> {
        class PassThrough<T, S>(val note: String?) : Start<T, S>()
        class Serve<T, S>(val served: GridServed<T, S>) : Start<T, S>()
        class Own<T, S>(val round: GridDistanceOrder<T, S>.Round) : Start<T, S>()
        class Join<T, S>(val ahead: GridDistanceOrder<T, S>.Ahead) : Start<T, S>()
    }

    internal enum class Mode { SORTING, DRAINING, PASSING }

    internal enum class AheadState { QUEUED, SENT, DONE, CANCELLED }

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
        var own: Round? = null
        var ahead: Ahead? = null
        var aheadStopped = false
        val buffer = ArrayDeque<Fetched<T, S>>()
        var aheadNext: Int? = null
        val pool = ArrayList<Held<T>>()
        var nextOrder = 0L
        var lastAsked = 0L
        var idle = false
    }

    private val closestFirst = compareBy<Held<T>>({ it.distance }, { it.order })

    /** Grids by identity, least recently used first. */
    private val grids = LinkedHashMap<String, Grid>(8, 0.75f, true)

    /** Profiles fetched but not shown yet, in all grids. */
    val poolSize: Int
        @Synchronized get() = grids.values.sumOf { it.pool.size }

    /** Profiles fetched but not shown yet, in [identity]'s grid. */
    @Synchronized
    fun poolSize(identity: String): Int = grids.entries.firstOrNull { it.key == identity }?.value?.pool?.size ?: 0

    /** Page numbers fetched ahead and not shown yet, in [identity]'s grid, in order. */
    @Synchronized
    fun bufferedPages(identity: String): List<Int> =
        grids.entries.firstOrNull { it.key == identity }?.value?.buffer?.map { it.number }.orEmpty()

    /** The page of [identity]'s grid that a background read is planned for or on its way, or null. */
    @Synchronized
    fun aheadPage(identity: String): Int? =
        grids.entries.firstOrNull { it.key == identity }?.value?.ahead?.pageNumber

    /** Identities of the grids kept now. */
    @Synchronized
    fun identities(): Set<String> = HashSet(grids.keys)

    /**
     * True while some grid still has pages fetched ahead, or a read on its way: the hook then keeps answering them,
     * even when the switch is off.
     */
    val hasPending: Boolean
        @Synchronized get() {
            sweepIdle()
            return grids.values.any { g -> g.buffer.isNotEmpty() || g.ahead?.state == AheadState.SENT }
        }

    /**
     * Grindr asks for page [pageNumber] of the grid [identity]. With [sorting] false (the switch is off) only pages
     * already fetched are answered; nothing new is sorted. With [canWait] false the hook can't hold Grindr's
     * request, so a read of this page on its way is called off and Grindr's own request fetches it instead.
     */
    @Synchronized
    fun start(identity: String, pageNumber: Int?, sorting: Boolean = true, canWait: Boolean = true): Start<T, S> {
        sweepIdle()
        val number = pageNumber ?: 1
        if (number <= 1) {
            val old = grids.remove(identity)
            old?.let { endGrid(it) }
            if (!sorting) return Start.PassThrough(null)
            val grid = Grid()
            grid.generation = (old?.generation ?: 0L) + 1
            grid.lastAsked = clock()
            grids[identity] = grid
            while (grids.size > maxGrids) {
                val eldest = grids.entries.first()
                grids.remove(eldest.key)
                endGrid(eldest.value)
            }
            return own(grid, 1)
        }
        val grid = grids[identity] ?: return Start.PassThrough(null)
        grid.lastAsked = clock()
        grid.idle = false
        if (!sorting && grid.mode == Mode.SORTING) toDraining(grid)
        return ask(grid, number, canWait)
    }

    /**
     * Grindr's request joined [ahead] and its [Ahead.landing] was signalled: what to do now. Never Join. When the
     * round ended meanwhile (a newer page 1, the grid dropped), Grindr's request passes through and nothing
     * changes.
     */
    @Synchronized
    fun joined(ahead: Ahead): Start<T, S> {
        sweepIdle()
        val grid = ahead.grid
        if (!isKept(grid)) return Start.PassThrough(null)
        grid.lastAsked = clock()
        grid.idle = false
        if (grid.ahead === ahead) cancelAhead(grid)
        return ask(grid, ahead.pageNumber, canWait = false)
    }

    /** Switch off: every grid stops reading ahead but still shows its pages fetched ahead in distance order. */
    @Synchronized
    fun drain() {
        for (grid in grids.values) if (grid.mode == Mode.SORTING) toDraining(grid)
    }

    /** Forgets everything. Only for a fresh start: pages fetched ahead are dropped (Grindr then fetches them itself). */
    @Synchronized
    fun reset() {
        for (grid in grids.values) endGrid(grid)
        grids.clear()
    }

    /**
     * The hook couldn't give Grindr the page [served] it got from [start] (it gave the server's page instead):
     * [identity]'s grid passes through from now on.
     */
    @Synchronized
    fun servedFailed(identity: String, served: GridServed<T, S>): String {
        grids.entries.firstOrNull { it.key == identity }?.value?.let { toPassing(it) }
        return "Couldn't show grid page ${served.pageNumber} in distance order; this grid is left as the server sends it until it starts over"
    }

    // -----------------------------------------------------------------------------------------------------------
    // Background reads
    // -----------------------------------------------------------------------------------------------------------

    /** One background read of [pageNumber] for the grid [identity]: planned, then sent, then landed. */
    inner class Ahead internal constructor(
        val identity: String,
        val pageNumber: Int,
        internal val grid: Grid,
    ) {
        internal var state = AheadState.QUEUED

        /** Set once this read ends: it came back, failed, or was called off. */
        val landing = Landing()

        /** True once this read was called off: an answer that still comes is thrown away. */
        val isCancelled: Boolean
            get() = synchronized(this@GridDistanceOrder) { state == AheadState.CANCELLED }
    }

    /** True when some grid wants a background read now (does not plan it). */
    @Synchronized
    fun wantsAhead(): Boolean {
        sweepIdle()
        return grids.values.any { wants(it) }
    }

    /**
     * The next background read, or null when no grid needs one. The most recently used grid goes first. The read
     * stays planned until [send], [landed] or a stop; the hook runs one read at a time.
     */
    @Synchronized
    fun planAhead(): Ahead? {
        sweepIdle()
        var pick: Map.Entry<String, Grid>? = null
        for (entry in grids.entries) if (wants(entry.value)) pick = entry
        val entry = pick ?: return null
        val grid = entry.value
        val ahead = Ahead(entry.key, grid.aheadNext!!, grid)
        grid.ahead = ahead
        return ahead
    }

    /** Right before sending [ahead]: true when it is still wanted (it is then on its way); false: send nothing. */
    @Synchronized
    fun send(ahead: Ahead): Boolean {
        sweepIdle()
        if (ahead.grid.ahead !== ahead || !isKept(ahead.grid) || ahead.state != AheadState.QUEUED) return false
        if (ahead.grid.mode != Mode.SORTING) {
            cancelAhead(ahead.grid)
            return false
        }
        ahead.state = AheadState.SENT
        return true
    }

    /**
     * The answer of [ahead] came back: [page] null means the read failed (nothing is kept and that round reads
     * nothing more ahead). An answer to a read that was called off is thrown away.
     */
    fun landed(ahead: Ahead, page: GridPage<T>?, source: S?) {
        try {
            synchronized(this) { land(ahead, page, source) }
        } finally {
            ahead.landing.signal()
        }
    }

    private fun land(ahead: Ahead, page: GridPage<T>?, source: S?) {
        val grid = ahead.grid
        if (grid.ahead !== ahead || ahead.state != AheadState.SENT || !isKept(grid)) return
        grid.ahead = null
        ahead.state = AheadState.DONE
        if (page == null || source == null || ahead.pageNumber != grid.aheadNext) {
            grid.aheadStopped = true
            if (grid.mode == Mode.DRAINING && grid.buffer.isEmpty()) toPassing(grid)
            return
        }
        val fetched = fetched(ahead.pageNumber, page, source)
        grid.buffer.addLast(fetched)
        // A grid that passes through keeps the page as the server sent it, for when Grindr asks for it.
        if (grid.mode != Mode.PASSING) admit(grid, fetched)
    }

    private fun wants(grid: Grid): Boolean =
        grid.mode == Mode.SORTING && !grid.idle && grid.own == null && grid.ahead == null && !grid.aheadStopped &&
            grid.aheadNext != null && grid.buffer.size < maxAhead

    // -----------------------------------------------------------------------------------------------------------
    // Grindr's own requests
    // -----------------------------------------------------------------------------------------------------------

    /** One page Grindr asked for that its own request fetches from the network, from [start] to [received]. */
    inner class Round internal constructor(
        val pageNumber: Int,
        private val grid: Grid,
        private val gen: Long,
    ) {
        private var done = false

        /** True once a newer page 1 of this grid, or a stop, overtook this round: it then changes nothing. */
        val isStale: Boolean
            get() = synchronized(this@GridDistanceOrder) { !isLive() }

        /**
         * Grindr's own page came back from the server: the page to show now, or null when this round went stale
         * (then give Grindr [source] as it is).
         */
        fun received(page: GridPage<T>, source: S): GridServed<T, S>? = synchronized(this@GridDistanceOrder) {
            if (!isLive()) return@synchronized null
            done = true
            grid.own = null
            val fetched = fetched(pageNumber, page, source)
            admit(grid, fetched)
            serve(grid, fetched)
        }

        /**
         * Grindr didn't get this page (its request failed, or the answer wasn't a page). Nothing changes, so Grindr
         * can ask for the same page again.
         */
        fun dropped() = synchronized(this@GridDistanceOrder) {
            if (isLive()) {
                grid.own = null
                done = true
            }
        }

        /**
         * Something went wrong in the hook and Grindr gets this page as the server sent it (before or after
         * [received]): this grid passes through from now on. Pages fetched ahead are then given as the server sent
         * them.
         */
        fun abandon(why: String): String = synchronized(this@GridDistanceOrder) {
            if (gen == grid.generation && isKept(grid)) {
                if (!done) {
                    grid.own = null
                    done = true
                }
                toPassing(grid)
                "$why; this grid is left as the server sends it until it starts over"
            } else {
                why
            }
        }

        private fun isLive(): Boolean = !done && gen == grid.generation && grid.own === this && isKept(grid)
    }

    // -----------------------------------------------------------------------------------------------------------
    // Inside
    // -----------------------------------------------------------------------------------------------------------

    private fun ask(grid: Grid, number: Int, canWait: Boolean): Start<T, S> {
        when (grid.mode) {
            Mode.PASSING -> return asSentOrPass(grid, number, null)
            Mode.DRAINING -> {
                if (grid.own == null && number == grid.expected) {
                    val head = grid.buffer.firstOrNull()
                    if (head != null && head.number == number) {
                        grid.buffer.removeFirst()
                        val served = serve(grid, head)
                        finishDrainingIfDone(grid)
                        return Start.Serve(served)
                    }
                    val ahead = grid.ahead
                    if (head == null && ahead != null && ahead.state == AheadState.SENT && ahead.pageNumber == number) {
                        if (canWait) return Start.Join(ahead)
                        cancelAhead(grid)
                        toPassing(grid)
                        return Start.PassThrough(null)
                    }
                }
                toPassing(grid)
                return asSentOrPass(grid, number, "Grid page $number came out of turn while finishing the pages fetched ahead")
            }
            Mode.SORTING -> Unit
        }

        if (grid.own != null || number != grid.expected) {
            toPassing(grid)
            return asSentOrPass(grid, number, "Grid page $number came when page ${grid.expected ?: "none"} was expected (Grindr rebuilt its list?); this grid is left as the server sends it until it starts over")
        }
        val head = grid.buffer.firstOrNull()
        if (head != null) {
            if (head.number != number) {
                toPassing(grid)
                return asSentOrPass(grid, number, "Grid page $number was asked for, but page ${head.number} was fetched ahead; this grid is left as the server sends it until it starts over")
            }
            // A page fetched ahead: answered at once, never waits.
            grid.buffer.removeFirst()
            return Start.Serve(serve(grid, head))
        }
        val ahead = grid.ahead
        if (ahead != null) {
            if (ahead.pageNumber == number && ahead.state == AheadState.SENT && canWait) return Start.Join(ahead)
            // Only queued (or the hook can't wait): call it off; Grindr's own request fetches the page now. An
            // answer already on its way is thrown away when it lands.
            cancelAhead(grid)
        }
        return own(grid, number)
    }

    private fun own(grid: Grid, number: Int): Start<T, S> {
        val round = Round(number, grid, grid.generation)
        grid.own = round
        return Start.Own(round)
    }

    /** In a grid that passes through: a page fetched ahead is given as the server sent it, anything else goes out. */
    private fun asSentOrPass(grid: Grid, number: Int, note: String?): Start<T, S> {
        val fetched = grid.buffer.firstOrNull { it.number == number }
        if (fetched != null) {
            grid.buffer.remove(fetched)
            grid.pool.removeAll { it.page == number }
        }
        if (grid.buffer.isEmpty() && grid.mode == Mode.PASSING && grid.own == null && grid.ahead == null) grid.pool.clear()
        if (fetched == null) return Start.PassThrough(note)
        return Start.Serve(GridServed(number, fetched.source, GridResult.Unchanged(note)))
    }

    private fun isKept(grid: Grid): Boolean = grids.values.any { it === grid }

    private fun cancelAhead(grid: Grid) {
        val ahead = grid.ahead ?: return
        grid.ahead = null
        ahead.state = AheadState.CANCELLED
        ahead.landing.signal()
    }

    /** A read still waiting for its pace is called off; one already on its way is kept (its page may be asked). */
    private fun cancelQueued(grid: Grid) {
        if (grid.ahead?.state == AheadState.QUEUED) cancelAhead(grid)
    }

    private fun toDraining(grid: Grid) {
        cancelQueued(grid)
        if (grid.buffer.isEmpty() && grid.ahead == null) toPassing(grid) else grid.mode = Mode.DRAINING
    }

    private fun finishDrainingIfDone(grid: Grid) {
        if (grid.mode == Mode.DRAINING && grid.buffer.isEmpty() && grid.ahead == null) toPassing(grid)
    }

    private fun toPassing(grid: Grid) {
        grid.mode = Mode.PASSING
        grid.generation++
        grid.own = null
        cancelQueued(grid)
    }

    /** A grid that is dropped: its round ends, its read is called off, its pages and pool are forgotten. */
    private fun endGrid(grid: Grid) {
        grid.generation++
        grid.own = null
        cancelAhead(grid)
        grid.buffer.clear()
        grid.pool.clear()
    }

    private fun sweepIdle() {
        if (grids.isEmpty()) return
        val now = clock()
        for (grid in grids.values) {
            if (!grid.idle && now - grid.lastAsked >= idleMs) goIdle(grid)
        }
    }

    /**
     * No page asked for a while: stop the background work and drop the pages fetched ahead that are safe to drop.
     * A page is safe to drop when it is at the end of the fetched pages and every one of its profiles is still in
     * the pool (none was shown on an earlier page). Dropping such pages keeps the pool exactly as large as the
     * places of the pages kept, so nothing is lost or shown twice; Grindr then fetches them itself.
     */
    private fun goIdle(grid: Grid) {
        grid.idle = true
        // A grid that passes through keeps a read on its way: its page is then given as sent, with no second request.
        if (grid.mode == Mode.PASSING) return
        cancelAhead(grid)
        while (true) {
            val last = grid.buffer.lastOrNull() ?: break
            val inPool = grid.pool.count { it.page == last.number }
            if (inPool != last.slots.size) break
            grid.buffer.removeLast()
            grid.pool.removeAll { it.page == last.number }
            grid.aheadNext = last.number
        }
        finishDrainingIfDone(grid)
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

    private fun serve(grid: Grid, cur: Fetched<T, S>): GridServed<T, S> {
        val items = cur.page.items
        if (!cur.usable || items == null) {
            // Reading ahead stops at such a page, so nothing of a later page is in the pool here; pages before it are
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

        val sorted = grid.pool.sortedWith(closestFirst)
        if (sorted.size < cur.slots.size) {
            // Can't happen (the pool always covers the pages not shown yet); never make a page shorter.
            toPassing(grid)
            return GridServed(cur.number, cur.source, GridResult.Unchanged("Grid page ${cur.number}: too few profiles in hand; left as it is"))
        }
        val released = sorted.take(cur.slots.size)
        val releasedSet = released.toHashSet()
        grid.pool.removeAll { it in releasedSet }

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
        const val DEFAULT_MAX_GRIDS = 4

        /** A grid with no page asked for this long goes idle: its background work stops (2 minutes). */
        const val DEFAULT_IDLE_MS = 120_000L
    }
}
