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
 * [pageNumber] is the page that was asked for (null when the request named none, which means the first page);
 * [nextPage] is null on the last page; [items] is null when the page had no readable item list.
 */
data class GridPage<out T>(
    val pageNumber: Int?,
    val nextPage: Int?,
    val shuffled: Boolean,
    val items: List<GridItem<T>>?,
)

/** What to do with a page. [note] is one plain line for the log when something about the page was odd. */
sealed class GridResult<out T> {
    abstract val note: String?

    /** Show the page with these items, in this order. */
    data class Reordered<out T>(val items: List<T>, override val note: String? = null) : GridResult<T>()

    /** Leave the page exactly as the server sent it. */
    data class Unchanged(override val note: String? = null) : GridResult<Nothing>()
}

/**
 * Keeps Grindr's grid in (near-)distance order across pages, one server page at a time, by holding back
 * profiles that are much farther than the grid has reached so far and slotting them in later.
 *
 * Per page, in page order:
 * - Page 1 (or a page with no page number) starts over. A shuffled page starts over and is left as it is; later
 *   pages are then left alone until the next page 1. A page that is not the one expected next is left as it is.
 * - Profile slots are the profile tiles that carry a distance. Everything else, profiles without a distance
 *   included, keeps its place and its order.
 * - Candidates are the held-back profiles plus this page's profiles, closest first (ties keep the server's order).
 *   Up to N of them are shown on this page (N = this page's profile-slot count): the ones within reach of the
 *   distance the grid has reached so far. When fewer than [minReleaseShare] of N are within reach, the closest
 *   candidates are shown anyway (at least one), so a page is never left without profiles and scrolling never
 *   stalls. Unused slots are dropped, so such a page gets shorter; the rest are held back.
 * - On the last page, every held-back profile is added at the end, closest first.
 * - At most [heldCap] profiles are held; past that the farthest held ones are added at the end of the page, so
 *   nothing is ever dropped.
 * - A page with an unexpected shape (an item that couldn't be read, or profiles none of which has a distance) is
 *   left as the server sent it; profiles still held back are added at its end and sorting stops until the next
 *   page 1.
 *
 * "Within reach" means no farther than `reach * reachFactor + reachSlackMeters`, where reach is the farthest
 * distance shown so far in this grid by the normal rule (profiles shown only to keep the page from being empty
 * don't move it). Before anything was shown, everything is within reach.
 *
 * Plain Kotlin with no Android or Xposed types, so it can be unit-tested. Safe to call from several threads.
 */
class GridDistanceOrder<T>(
    private val heldCap: Int = DEFAULT_HELD_CAP,
    private val minReleaseShare: Double = DEFAULT_MIN_RELEASE_SHARE,
    private val reachFactor: Double = DEFAULT_REACH_FACTOR,
    private val reachSlackMeters: Double = DEFAULT_REACH_SLACK_METERS,
) {
    private class Held<T>(val value: T, val distance: Double, val order: Long)

    private val closestFirst = compareBy<Held<T>>({ it.distance }, { it.order })

    private var held: List<Held<T>> = emptyList()
    private var reach: Double? = null
    private var expectedNext: Int? = null
    private var following = false
    private var nextOrder = 0L

    /** How many profiles are held back right now. */
    val heldCount: Int
        @Synchronized get() = held.size

    @Synchronized
    fun onPage(page: GridPage<T>): GridResult<T> {
        val number = page.pageNumber
        if (number == null || number <= 1) {
            startOver()
            following = true
        } else if (!following) {
            return GridResult.Unchanged()
        } else if (number != expectedNext) {
            return GridResult.Unchanged("Grid page $number came when page ${expectedNext ?: "none"} was expected; left as it is")
        }

        if (page.shuffled) {
            startOver()
            return GridResult.Unchanged()
        }

        val items = page.items
        if (items == null) {
            expectedNext = page.nextPage
            if (page.nextPage == null) {
                val lost = held.size
                startOver()
                return GridResult.Unchanged(
                    "Last grid page had no item list; left as it is" +
                        if (lost > 0) " ($lost held-back profiles could not be shown)" else ""
                )
            }
            return GridResult.Unchanged("Grid page had no item list; left as it is")
        }

        val profiles = items.filterIsInstance<GridItem.Profile<*>>()
        val unexpected = when {
            items.any { it is GridItem.Unreadable<*> } -> "a grid item could not be read"
            profiles.isNotEmpty() && profiles.none { usable(it.distanceMeters) } -> "no profile on the grid page has a distance"
            else -> null
        }
        if (unexpected != null) return leaveAsSent(items, unexpected)

        val slots = items.indices.filter { i -> usable((items[i] as? GridItem.Profile<T>)?.distanceMeters) }
        val slotCount = slots.size
        val fromPage = slots.map { i ->
            val p = items[i] as GridItem.Profile<T>
            Held(p.value, p.distanceMeters!!, nextOrder++)
        }
        val candidates = (held + fromPage).sortedWith(closestFirst)

        val currentReach = reach
        val withinReach = if (currentReach == null) {
            candidates.size
        } else {
            val limit = currentReach * reachFactor + reachSlackMeters
            candidates.count { it.distance <= limit } // candidates are closest first, so these are a prefix
        }
        val normal = minOf(slotCount, withinReach)
        val minimum = if (slotCount == 0) 0 else minOf(slotCount, maxOf(1, ceil(slotCount * minReleaseShare).toInt()))
        val shown = maxOf(normal, minimum)

        val released = candidates.take(shown)
        var rest = candidates.drop(shown)
        if (normal > 0) {
            val farthestNormal = released[normal - 1].distance
            reach = maxOf(currentReach ?: 0.0, farthestNormal)
        }

        val out = ArrayList<T>(items.size + rest.size)
        val slotSet = slots.toHashSet()
        var next = 0
        for (i in items.indices) {
            if (i in slotSet) {
                if (next < released.size) out.add(released[next++].value)
            } else {
                out.add(items[i].value)
            }
        }

        if (page.nextPage == null) {
            rest.forEach { out.add(it.value) }
            startOver()
        } else {
            if (rest.size > heldCap) {
                val over = rest.size - heldCap
                rest.takeLast(over).forEach { out.add(it.value) }
                rest = rest.dropLast(over)
            }
            held = rest
            expectedNext = page.nextPage
        }

        val sameAsSent = out.size == items.size && out.indices.all { out[it] === items[it].value }
        return if (sameAsSent) GridResult.Unchanged() else GridResult.Reordered(out)
    }

    /** Forgets everything; the next page is only sorted if it is page 1. */
    @Synchronized
    fun reset() {
        startOver()
    }

    private fun leaveAsSent(items: List<GridItem<T>>, why: String): GridResult<T> {
        val flushed = held.sortedWith(closestFirst)
        startOver()
        val note = "Grid page left as it is: $why"
        if (flushed.isEmpty()) return GridResult.Unchanged(note)
        return GridResult.Reordered(
            items.map { it.value } + flushed.map { it.value },
            "$note (${flushed.size} held-back profiles added at its end)"
        )
    }

    private fun startOver() {
        held = emptyList()
        reach = null
        expectedNext = null
        following = false
    }

    private fun usable(distance: Double?): Boolean = distance != null && distance.isFinite() && distance >= 0.0

    companion object {
        const val DEFAULT_HELD_CAP = 500
        const val DEFAULT_MIN_RELEASE_SHARE = 0.25
        const val DEFAULT_REACH_FACTOR = 2.0
        const val DEFAULT_REACH_SLACK_METERS = 2000.0
    }
}
