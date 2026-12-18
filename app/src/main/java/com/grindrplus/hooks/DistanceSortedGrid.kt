package com.grindrplus.hooks

import com.grindrplus.core.Config
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.hooks.grid.GridAddress
import com.grindrplus.hooks.grid.GridDistanceOrder
import com.grindrplus.hooks.grid.GridItem
import com.grindrplus.hooks.grid.GridPage
import com.grindrplus.hooks.grid.GridResult
import com.grindrplus.hooks.grid.GridServed
import com.grindrplus.utils.Hook
import com.grindrplus.utils.RetrofitUtils
import com.grindrplus.utils.RetrofitUtils.getSuccessValue
import com.grindrplus.utils.RetrofitUtils.isGET
import com.grindrplus.utils.RetrofitUtils.isSuccess
import de.robv.android.xposed.XposedHelpers.getBooleanField
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Keeps the main grid in distance order without making any page shorter. When a page Grindr fetches would have to
 * show far profiles (the "odd block" the server puts in early), the mod reads the next pages ahead with exactly
 * Grindr's own request (only the page number changes), fills the page with the nearby profiles it found, and keeps
 * the far ones for later pages. When Grindr then asks for a page that was read ahead, it gets it from the mod at
 * once, without a second request. See [GridDistanceOrder] for the rule and when read-ahead stops.
 *
 * Read-ahead requests go one at a time, each after a short human-like wait ([HumanDelay], place
 * [READ_AHEAD_PLACE]), never in parallel, only while Grindr waits for a page from the network, and within
 * [READ_AHEAD_BUDGET_MS] of Grindr's request.
 *
 * Where the pages are read depends on the Grindr version:
 * - When Grindr's grid model carries each profile's distance (26.28.0), the grid service call is taken over: the
 *   mod sends the service call itself (Grindr's request, its own continuation), reads ahead the same way, and
 *   resumes Grindr's call with the page to show; a page read ahead is returned at once.
 * - When it doesn't (26.0.1 drops the distance while reading the page), it happens inside the Assignments
 *   interceptor's network step ([interceptGridText]): the page text is read there, read-ahead requests go down the
 *   same chain, and a page read ahead is answered from the mod.
 * Only one of the two is ever switched on. Any problem leaves the page as the server sent it, with one log line.
 * Log lines never hold the request's address or settings (they hold the location), only page numbers.
 */
class DistanceSortedGrid : Hook(
    NAME,
    "Shows the grid closest first. Far profiles that arrive early are shown later."
) {
    override fun init() {
        if (PARSED_KEYS.all { GrindrNames.has(it) }) {
            if (!serviceHooked) {
                serviceHooked = true
                hookGridService()
            }
            parsedActive = true
            textActive = false
            Logger.i("Sorting the grid by distance from the grid service", LogSource.HOOK, NAME)
            return
        }
        parsedActive = false
        if (TEXT_KEYS.all { GrindrNames.has(it) }) {
            textActive = true
            if (!Config.isHookEnabled(ASSIGNMENTS_INTERCEPTOR)) {
                Logger.i("Sorting the grid by distance needs \"$ASSIGNMENTS_INTERCEPTOR\" switched on in this Grindr version", LogSource.HOOK, NAME)
            } else {
                Logger.i("Sorting the grid by distance from the page text", LogSource.HOOK, NAME)
            }
            return
        }
        textActive = false
        Logger.i("Sort grid by distance is off: this Grindr version's grid names weren't found", LogSource.HOOK, NAME)
    }

    override fun cleanup() {
        parsedActive = false
        textActive = false
        // Pages already read ahead are still answered (in distance order), so no profile shows twice or gets lost.
        order.drain()
    }

    private fun hookGridService() {
        val serviceClass = findClass(GrindrNames.name(K.CASCADE_SERVICE))
        RetrofitUtils.hookService(serviceClass) { originalHandler, proxy, method, args ->
            val link = try {
                if ((parsedActive || order.hasPending) && method.isGET(GRID_PATH)) {
                    ServiceLink.of(originalHandler, proxy, method, args)
                } else {
                    null
                }
            } catch (t: Throwable) {
                note("Couldn't read a grid request; left as it is (${t.javaClass.simpleName})")
                null
            }
            if (link == null) originalHandler.invoke(proxy, method, args) else onServiceCall(link)
        }
    }

    /**
     * One grid answer as the text path holds it: the page text (after the Assignments interceptor's own grid
     * changes) and a way to make the answer Grindr gets with other text (the body was already read).
     */
    class TextAnswer(val text: String, val withText: (String) -> Any)

    /** What Grindr's own grid request brought back. */
    sealed class OwnText {
        class Page(val answer: TextAnswer) : OwnText()

        /** Not a page (an error, or no body): given to Grindr as it is. */
        class Other(val response: Any) : OwnText()
    }

    companion object {
        const val NAME = "Sort grid by distance"
        private const val ASSIGNMENTS_INTERCEPTOR = "Assignments interceptor"
        private const val GRID_PATH = "v4/cascade"
        private const val PAGE_SETTING = GridAddress.PAGE_SETTING

        /** HumanDelay place of the wait before each read-ahead request. */
        const val READ_AHEAD_PLACE = "grid.readAhead"

        /**
         * Base wait before each read-ahead request, in ms: about the time a fast flick takes to bring the next
         * page's "load more" point into view. With this install's steady pace and the small per-call change it ends
         * up between about 0.8 and 1.7 seconds.
         */
        const val READ_AHEAD_PACE_MS = 1_200L

        /** No read-ahead request starts later than this after Grindr's own request (Grindr's call has a timeout). */
        const val READ_AHEAD_BUDGET_MS = 15_000L

        /** The wait before a read-ahead is taken in steps this long, so a newer page 1 or a stop ends it early. */
        private const val WAIT_STEP_MS = 100L

        /** Names the service path needs; the distance is the one 26.0.1's grid model doesn't have. */
        private val PARSED_KEYS = listOf(
            K.CASCADE_SERVICE,
            K.CASCADE_RESPONSE,
            K.CASCADE_RESPONSE_ITEMS,
            K.CASCADE_RESPONSE_NEXT_PAGE,
            K.CASCADE_RESPONSE_SHUFFLED,
            K.CASCADE_PROFILE_ITEM,
            K.CASCADE_PROFILE_ITEM_DATA,
            K.CASCADE_PROFILE_DATA_DISTANCE_METERS,
        )

        /** Names the Assignments interceptor needs to read the request address and send read-ahead requests. */
        private val TEXT_KEYS = listOf(
            K.LIB_OKHTTP_CHAIN_PROCEED,
            K.LIB_OKHTTP_REQUEST_URL,
            K.LIB_OKHTTP_RESPONSE_BODY_METHOD,
            K.LIB_OKHTTP_REQUEST_NEW_BUILDER,
            K.LIB_OKHTTP_REQUEST_BUILDER_URL,
            K.LIB_OKHTTP_REQUEST_BUILDER_BUILD,
        )

        /** Request settings only the map view sends: its pages are not grid pages. */
        private val MAP_SETTINGS = listOf("minLat", "maxLat", "minLon", "maxLon", "minDistanceMeters")

        private val order = GridDistanceOrder<Any?, Any>()

        /** Runs the 26.28.0 read-ahead while Grindr's grid call waits. */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var parsedActive = false

        @Volatile
        private var textActive = false

        @Volatile
        private var serviceHooked = false

        /** Grindr's "call suspended" marker, kept from the first service call that suspended. */
        @Volatile
        private var suspendMarker: Any? = null

        @Volatile
        private var cantWaitNoted = false

        /**
         * True when the Assignments interceptor should hand grid requests to [interceptGridText]: the text path is
         * on, or a grid still has pages read ahead (after the switch went off).
         */
        val handlesTextGrid: Boolean get() = textActive || order.hasPending

        private fun note(line: String) = Logger.i(line, LogSource.HOOK, NAME)

        private fun isSuspended(value: Any?): Boolean = value?.toString() == "COROUTINE_SUSPENDED"

        private fun what(t: Throwable): String = t.javaClass.simpleName

        /** The page asked for, or null when the request is not a grid page (map view) or can't be read. */
        private class Request(val pageNumber: Int?)

        private fun readRequest(setting: (String) -> Any?): Request? {
            if (MAP_SETTINGS.any { setting(it) != null }) return null
            val raw = setting(PAGE_SETTING) ?: return Request(null)
            val number = raw.toString().trim().toIntOrNull()
            if (number == null) {
                note("Grid request had a page number that couldn't be read; page left as it is")
                return null
            }
            return Request(number)
        }

        /** Waits before a read-ahead; false when the round went stale meanwhile (then nothing is sent). */
        private suspend fun waitBeforeReadAhead(round: GridDistanceOrder<Any?, Any>.Round): Boolean {
            var left = HumanDelay.jitter(READ_AHEAD_PLACE, READ_AHEAD_PACE_MS)
            while (left > 0) {
                if (round.isStale) return false
                val step = minOf(left, WAIT_STEP_MS)
                delay(step)
                left -= step
            }
            return !round.isStale
        }

        // ---------------------------------------------------------------------------------------------------------
        // Service path (26.28.0)
        // ---------------------------------------------------------------------------------------------------------

        /**
         * One grid service call from Grindr, and what the mod needs to send the same call itself and to resume
         * Grindr's call later. The continuation type is the service method's last parameter; its two methods are
         * told apart by their inputs (none: the context; one: resume), so no Kotlin library names are needed for
         * them. Resuming goes through Grindr's continuation's `intercepted()` (a Kotlin library member, kept in
         * 26.28.0's code), exactly as Retrofit itself resumes a call, so Grindr's code continues on its own thread.
         */
        private class ServiceLink(
            val handler: InvocationHandler,
            val proxy: Any,
            val method: Method,
            val args: Array<Any?>,
            val queryIndex: Int,
            val query: Map<*, *>,
            val identity: String,
            val pageNumber: Int?,
            private val grindrContinuation: Any,
            private val continuationType: Class<*>,
            private val resumeMethod: Method,
            private val context: Any?,
            private val intercepted: Method?,
        ) {
            /** True when Grindr's call can be resumed later, so it can wait for read-ahead. */
            val canWait: Boolean get() = intercepted != null

            /** The call's inputs for [page] (null: exactly Grindr's own settings) with a mod continuation. */
            fun prepare(page: Int?, onAnswer: (Any?) -> Unit): Pair<Array<Any?>, AtomicBoolean> {
                val newArgs = args.copyOf()
                if (page != null) newArgs[queryIndex] = withPage(query, page)
                val once = AtomicBoolean(false)
                newArgs[newArgs.size - 1] = Proxy.newProxyInstance(
                    continuationType.classLoader,
                    arrayOf(continuationType)
                ) { self, m, a ->
                    when {
                        m.declaringClass == Any::class.java -> when (m.name) {
                            "equals" -> self === a?.getOrNull(0)
                            "hashCode" -> System.identityHashCode(self)
                            else -> "GrindrPlus grid call"
                        }
                        a.isNullOrEmpty() -> context
                        else -> {
                            if (once.compareAndSet(false, true)) onAnswer(a[0])
                            null
                        }
                    }
                }
                return newArgs to once
            }

            /** Sends a call prepared by [prepare]; [onAnswer] gets its answer exactly once. Returns what it returned. */
            fun send(prepared: Pair<Array<Any?>, AtomicBoolean>, onAnswer: (Any?) -> Unit): Any? {
                val first = handler.invoke(proxy, method, prepared.first)
                if (isSuspended(first)) {
                    suspendMarker = first
                } else if (prepared.second.compareAndSet(false, true)) {
                    onAnswer(first)
                }
                return first
            }

            /** Sends the grid call for [page] and waits for its answer; null when it couldn't be sent. */
            suspend fun fetch(page: Int): Any? = suspendCancellableCoroutine { waiting ->
                val onAnswer: (Any?) -> Unit = { answer -> if (waiting.isActive) waiting.resume(answer) }
                try {
                    send(prepare(page, onAnswer), onAnswer)
                } catch (t: Throwable) {
                    note("A grid read-ahead request couldn't be sent (${what(t)})")
                    if (waiting.isActive) waiting.resume(null)
                }
            }

            /** Resumes Grindr's waiting call with [answer], on Grindr's own thread if at all possible. */
            fun resumeGrindr(answer: Any?) {
                val target = try {
                    intercepted?.invoke(grindrContinuation) ?: grindrContinuation
                } catch (t: Throwable) {
                    Logger.e("Couldn't reach Grindr's grid call thread (${what(t)}); resuming it directly", LogSource.HOOK)
                    grindrContinuation
                }
                try {
                    resumeMethod.invoke(target, answer)
                } catch (t: Throwable) {
                    if (target === grindrContinuation) throw t
                    Logger.e("Couldn't resume Grindr's grid call (${what(t)}); resuming it directly", LogSource.HOOK)
                    resumeMethod.invoke(grindrContinuation, answer)
                }
            }

            companion object {
                fun of(handler: InvocationHandler, proxy: Any, method: Method, args: Array<Any?>): ServiceLink? {
                    val queryIndex = args.indexOfFirst { it is Map<*, *> }
                    if (queryIndex < 0) {
                        note("Grid request had no settings to read; page left as it is")
                        return null
                    }
                    val query = args[queryIndex] as Map<*, *>
                    val request = readRequest { query[it] } ?: return null
                    val continuationType = method.parameterTypes.lastOrNull()?.takeIf { it.isInterface } ?: return null
                    val grindrContinuation = args.lastOrNull()?.takeIf { continuationType.isInstance(it) } ?: return null
                    val methods = continuationType.methods.filter { it.declaringClass == continuationType }
                    val contextMethod = methods.singleOrNull { it.parameterTypes.isEmpty() } ?: return null
                    val resumeMethod = methods.singleOrNull { it.parameterTypes.size == 1 } ?: return null
                    return ServiceLink(
                        handler, proxy, method, args, queryIndex, query,
                        GridAddress.identityOfSettings(query), request.pageNumber,
                        grindrContinuation, continuationType, resumeMethod,
                        contextMethod.invoke(grindrContinuation),
                        findIntercepted(grindrContinuation.javaClass, continuationType),
                    )
                }

                private fun findIntercepted(start: Class<*>, continuationType: Class<*>): Method? {
                    var c: Class<*>? = start
                    while (c != null && c != Any::class.java) {
                        val m = c.declaredMethods.firstOrNull {
                            it.name == "intercepted" && it.parameterTypes.isEmpty() &&
                                continuationType.isAssignableFrom(it.returnType)
                        }
                        if (m != null) return m.apply { isAccessible = true }
                        c = c.superclass
                    }
                    return null
                }
            }
        }

        private fun withPage(query: Map<*, *>, page: Int): Map<Any?, Any?> {
            val copy = LinkedHashMap<Any?, Any?>(query)
            copy[PAGE_SETTING] = if (query[PAGE_SETTING] is String) page.toString() else page
            return copy
        }

        private fun passOn(link: ServiceLink): Any? = link.handler.invoke(link.proxy, link.method, link.args)

        private fun onServiceCall(link: ServiceLink): Any? {
            if (!link.canWait) {
                // Without a way to resume Grindr's call later the mod can't read ahead, and sorting without it
                // would make pages shorter: leave the grid as the server sends it.
                if (!cantWaitNoted) {
                    cantWaitNoted = true
                    note("Grid sorting can't wait for pages in this Grindr version; the grid is left as the server sends it")
                }
                return passOn(link)
            }
            val start = try {
                order.start(link.identity, link.pageNumber, sorting = parsedActive)
            } catch (t: Throwable) {
                note("Couldn't sort a grid page; left as it is (${what(t)})")
                null
            }
            return when (start) {
                null -> passOn(link)
                is GridDistanceOrder.Start.PassThrough -> {
                    start.note?.let { note(it) }
                    passOn(link)
                }
                is GridDistanceOrder.Start.Serve -> try {
                    applyServed(start.served)
                } catch (t: Throwable) {
                    note(order.servedFailed(link.identity, start.served) + " (${what(t)})")
                    start.served.source
                }
                is GridDistanceOrder.Start.Round -> serviceRound(link, start.round)
            }
        }

        private fun serviceRound(link: ServiceLink, round: GridDistanceOrder<Any?, Any>.Round): Any? {
            val startedAt = System.currentTimeMillis()
            val own = CompletableDeferred<Any?>()
            val onAnswer: (Any?) -> Unit = { own.complete(it) }
            val prepared = try {
                link.prepare(null, onAnswer)
            } catch (t: Throwable) {
                // Nothing was sent yet: Grindr's call goes out as usual.
                note("Couldn't take over a grid request; left as it is (${what(t)})")
                round.dropped()
                return passOn(link)
            }
            val first = try {
                link.send(prepared, onAnswer)
            } catch (t: Throwable) {
                round.dropped()
                throw t
            }
            if (isSuspended(first)) {
                scope.launch { finishLater(link, round, own, startedAt) }
                return first
            }
            // The answer came at once. Wait for read-ahead only if Grindr's "suspended" marker is known.
            val marker = suspendMarker ?: return ownPageNow(round, first)
            scope.launch { finishLater(link, round, own, startedAt) }
            return marker
        }

        /** The own answer came back at once and Grindr can't wait: show it sorted with what is in hand. */
        private fun ownPageNow(round: GridDistanceOrder<Any?, Any>.Round, answer: Any?): Any? = try {
            val page = readServicePage(answer, round.pageNumber)
            if (page == null || answer == null) {
                round.dropped()
                answer
            } else {
                round.received(page, answer)
                round.finish()?.let { applyServed(it) } ?: answer
            }
        } catch (t: Throwable) {
            note(round.abandon("Couldn't sort grid page ${round.pageNumber} (${what(t)})"))
            answer
        }

        /**
         * Runs while Grindr's call waits: takes Grindr's own page, reads ahead as the stop rule says, then resumes
         * Grindr's call exactly once with the page to show.
         */
        private suspend fun finishLater(
            link: ServiceLink,
            round: GridDistanceOrder<Any?, Any>.Round,
            own: CompletableDeferred<Any?>,
            startedAt: Long,
        ) {
            var answer: Any? = null
            try {
                val value = own.await()
                answer = value
                val page = readServicePage(value, round.pageNumber)
                if (page == null || value == null) {
                    // A failed call or not a page: Grindr gets it exactly as Retrofit gave it, and may ask again.
                    round.dropped()
                    return
                }
                round.received(page, value)
                while (true) {
                    val next = round.nextAhead() ?: break
                    if (System.currentTimeMillis() - startedAt > READ_AHEAD_BUDGET_MS) break
                    if (!waitBeforeReadAhead(round)) break
                    val ahead = link.fetch(next)
                    val cancelled = cancellationIn(ahead)
                    if (cancelled != null) {
                        // Grindr's call was cancelled: it gets the same cancellation, as it would without the mod.
                        round.dropped()
                        answer = cancelled
                        return
                    }
                    val aheadPage = readServicePage(ahead, next)
                    if (aheadPage == null) note("Grid page $next couldn't be read ahead; it is left for Grindr to ask for")
                    round.aheadReceived(next, aheadPage, if (aheadPage != null) ahead else null)
                }
                val served = round.finish()
                if (served != null) {
                    answer = try {
                        applyServed(served)
                    } catch (t: Throwable) {
                        note(round.abandon("Couldn't show grid page ${round.pageNumber} in distance order (${what(t)})"))
                        value
                    }
                }
            } catch (t: Throwable) {
                note(round.abandon("Couldn't sort grid page ${round.pageNumber} (${what(t)})"))
            } finally {
                try {
                    link.resumeGrindr(answer)
                } catch (t: Throwable) {
                    Logger.e("Couldn't give Grindr grid page ${round.pageNumber} (${what(t)})", LogSource.HOOK)
                }
            }
        }

        /**
         * The answer itself when it is a failed call result holding a cancellation (Kotlin's failure result keeps
         * the exception in its only field), else null.
         */
        private fun cancellationIn(value: Any?): Any? {
            if (value == null || value.isSuccess()) return null
            var c: Class<*>? = value.javaClass
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) {
                    if (!Throwable::class.java.isAssignableFrom(f.type)) continue
                    val held = try {
                        f.isAccessible = true
                        f.get(value)
                    } catch (_: Throwable) {
                        null
                    }
                    if (held is CancellationException) return value
                }
                c = c.superclass
            }
            return null
        }

        /** The page in a service answer, or null when the answer isn't a successful one. */
        private fun readServicePage(value: Any?, number: Int?): GridPage<Any?>? {
            if (value == null || !value.isSuccess()) return null
            val response = value.getSuccessValue()
            if (response.javaClass.name != GrindrNames.name(K.CASCADE_RESPONSE)) {
                return GridPage(number, null, false, null)
            }
            val items = getObjectField(response, GrindrNames.name(K.CASCADE_RESPONSE_ITEMS)) as? List<*>
            val nextPage = getObjectField(response, GrindrNames.name(K.CASCADE_RESPONSE_NEXT_PAGE)) as? Int
            val shuffled = getBooleanField(response, GrindrNames.name(K.CASCADE_RESPONSE_SHUFFLED))
            val profileClass = GrindrNames.name(K.CASCADE_PROFILE_ITEM)
            val dataField = GrindrNames.name(K.CASCADE_PROFILE_ITEM_DATA)
            val distanceField = GrindrNames.name(K.CASCADE_PROFILE_DATA_DISTANCE_METERS)
            return GridPage(number, nextPage, shuffled, items?.map { readParsedItem(it, profileClass, dataField, distanceField) })
        }

        private fun readParsedItem(item: Any?, profileClass: String, dataField: String, distanceField: String): GridItem<Any?> {
            if (item == null) return GridItem.Unreadable(null)
            if (item.javaClass.name != profileClass) return GridItem.Other(item)
            return try {
                val data = getObjectField(item, dataField) ?: return GridItem.Profile(item, null)
                GridItem.Profile(item, (getObjectField(data, distanceField) as? Number)?.toDouble())
            } catch (t: Throwable) {
                GridItem.Unreadable(item)
            }
        }

        /** The service answer to give Grindr for a served page: its item list put in the new order. */
        private fun applyServed(served: GridServed<Any?, Any>): Any {
            val result = served.result
            if (result is GridResult.Reordered) {
                val response = served.source.getSuccessValue()
                setObjectField(response, GrindrNames.name(K.CASCADE_RESPONSE_ITEMS), ArrayList(result.items))
            }
            result.note?.let { note(it) }
            return served.source
        }

        // ---------------------------------------------------------------------------------------------------------
        // Text path (26.0.1), called by the Assignments interceptor
        // ---------------------------------------------------------------------------------------------------------

        private class TextSource(val answer: TextAnswer, val root: JSONObject?, val page: GridPage<Any?>)

        /**
         * Called by the Assignments interceptor before Grindr's grid request goes out. Returns the answer to give
         * Grindr, or null when this request isn't handled here (then the interceptor works as usual).
         * [sendOwn] sends Grindr's own request on (it throws what the chain throws); [sendPage] sends the same
         * request to another address (the page number changed) and gives null when it failed. Waits between
         * read-ahead requests on the calling (network) thread.
         */
        fun interceptGridText(
            path: String,
            address: String?,
            sendOwn: () -> OwnText,
            sendPage: (String) -> TextAnswer?,
        ): Any? {
            if (!handlesTextGrid || !path.endsWith("/$GRID_PATH") || address.isNullOrEmpty()) return null
            val identity: String
            val start = try {
                val settings = GridAddress.settings(address)
                if (settings == null) {
                    note("Couldn't read a grid request's settings; left as it is")
                    return null
                }
                val request = readRequest { settings[it] } ?: return null
                identity = GridAddress.identityOfAddress(path, address)
                order.start(identity, request.pageNumber, sorting = textActive)
            } catch (t: Throwable) {
                note("Couldn't read a grid request; left as it is (${what(t)})")
                return null
            }
            return when (start) {
                is GridDistanceOrder.Start.PassThrough -> {
                    start.note?.let { note(it) }
                    null
                }
                is GridDistanceOrder.Start.Serve -> try {
                    renderText(start.served)
                } catch (t: Throwable) {
                    note(order.servedFailed(identity, start.served) + " (${what(t)})")
                    val answer = (start.served.source as TextSource).answer
                    answer.withText(answer.text)
                }
                is GridDistanceOrder.Start.Round -> textRound(start.round, address, sendOwn, sendPage)
            }
        }

        private fun textRound(
            round: GridDistanceOrder<Any?, Any>.Round,
            address: String,
            sendOwn: () -> OwnText,
            sendPage: (String) -> TextAnswer?,
        ): Any {
            val startedAt = System.currentTimeMillis()
            val own = try {
                sendOwn()
            } catch (t: Throwable) {
                round.dropped()
                throw t
            }
            val ownAnswer = when (own) {
                is OwnText.Other -> {
                    round.dropped()
                    return own.response
                }
                is OwnText.Page -> own.answer
            }
            try {
                val source = textSource(ownAnswer, round.pageNumber)
                round.received(source.page, source)
                while (true) {
                    val next = round.nextAhead() ?: break
                    if (System.currentTimeMillis() - startedAt > READ_AHEAD_BUDGET_MS) break
                    if (!runBlocking { waitBeforeReadAhead(round) }) break
                    val ahead = sendPage(GridAddress.withPage(address, next))?.let { textSource(it, next) }
                    if (ahead == null) note("Grid page $next couldn't be read ahead; it is left for Grindr to ask for")
                    round.aheadReceived(next, ahead?.page, ahead)
                }
                val served = round.finish()
                if (served != null) {
                    return try {
                        renderText(served)
                    } catch (t: Throwable) {
                        note(round.abandon("Couldn't show grid page ${round.pageNumber} in distance order (${what(t)})"))
                        ownAnswer.withText(ownAnswer.text)
                    }
                }
            } catch (t: Throwable) {
                note(round.abandon("Couldn't sort grid page ${round.pageNumber} (${what(t)})"))
            }
            // Stale (a newer page 1 of this grid came) or failed: Grindr's own page, as the server sent it.
            return ownAnswer.withText(ownAnswer.text)
        }

        private fun textSource(answer: TextAnswer, number: Int?): TextSource {
            val root = try {
                JSONObject(answer.text)
            } catch (_: Throwable) {
                null
            }
            val array = root?.optJSONArray("items")
            val nextPage = if (root == null || !root.has("nextPage") || root.isNull("nextPage")) null else root.optInt("nextPage")
            val shuffled = root?.optBoolean("shuffled", false) ?: false
            val items = array?.let { a -> (0 until a.length()).map { readTextItem(a.opt(it)) } }
            return TextSource(answer, root, GridPage(number, nextPage, shuffled, items))
        }

        private fun renderText(served: GridServed<Any?, Any>): Any {
            val source = served.source as TextSource
            val result = served.result
            val root = source.root
            val response = if (result !is GridResult.Reordered || root == null) {
                source.answer.withText(source.answer.text)
            } else {
                val reordered = JSONArray()
                result.items.forEach { reordered.put(it) }
                root.put("items", reordered)
                source.answer.withText(root.toString())
            }
            result.note?.let { note(it) }
            return response
        }

        private fun readTextItem(item: Any?): GridItem<Any?> {
            val obj = item as? JSONObject ?: return GridItem.Unreadable(item)
            val type = obj.optString("type", "")
            if (type.isEmpty()) return GridItem.Unreadable(obj)
            if (type != "full_profile_v1") return GridItem.Other(obj)
            val data = obj.optJSONObject("data") ?: return GridItem.Profile(obj, null)
            val distance = if (data.isNull("distanceMeters")) null else (data.opt("distanceMeters") as? Number)?.toDouble()
            return GridItem.Profile(obj, distance)
        }
    }
}
