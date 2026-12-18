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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Keeps the main grid in distance order without making any page shorter or making Grindr wait.
 *
 * Each page Grindr asks for is shown right away. While the user looks at it, the mod fetches up to 3 pages ahead in
 * the background, one at a time, each after a short human-like wait ([HumanDelay], place [READ_AHEAD_PLACE]), with
 * exactly Grindr's own request (only the page number changes) through Grindr's own network stack. Every page shown
 * gets the closest profiles of everything in hand, so far profiles the server puts in early move down. When Grindr
 * then asks for a page fetched ahead, it gets it at once without a request; if that page is still on its way,
 * Grindr's request waits for it (no second request). See [GridDistanceOrder] for the rule.
 *
 * Where the pages are read depends on the Grindr version:
 * - When Grindr's grid model carries each profile's distance (26.28.0), the grid service call is taken over: the
 *   mod sends Grindr's call itself and resumes Grindr's call with the page to show; a page fetched ahead is
 *   returned at once. Background reads go through Retrofit's own handler with a mod-owned continuation that is not
 *   tied to any of Grindr's calls.
 * - When it doesn't (26.0.1 drops the distance while reading the page), it happens inside the Assignments
 *   interceptor ([interceptGridText]): the page text is read there, and background reads send Grindr's request
 *   (page number changed) through the same OkHttp client on the mod's read-ahead thread. The interceptor knows
 *   them by object identity and leaves them alone.
 * Only one of the two is ever switched on. Any problem leaves the page as the server sent it, with one log line.
 * Log lines never hold the request's address or settings (they hold the location), only page numbers and the
 * kind of problem.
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
        // Pages already fetched are still answered (in distance order), so no profile shows twice or gets lost;
        // no new page is fetched ahead.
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

        /** HumanDelay place of the wait before each background read. */
        const val READ_AHEAD_PLACE = "grid.readAhead"

        /**
         * Base wait before each background read, in ms: about the time a fast flick takes to bring the next page's
         * "load more" point into view. With this install's steady pace and the small per-call change it ends up
         * between about 0.8 and 1.7 seconds.
         */
        const val READ_AHEAD_PACE_MS = 1_200L

        /**
         * 26.28.0: longest a background read may take before the mod gives up on it (it then counts as failed). Not
         * a pace: only a guard so a read that never answers can't hold the read-ahead thread. On 26.0.1 the read
         * blocks the read-ahead thread inside OkHttp, so this can't end it there; OkHttp's own timeouts on Grindr's
         * client do.
         */
        private const val READ_LIMIT_MS = 45_000L

        /**
         * Both versions: longest Grindr's request waits for a page that is on its way before the background read is
         * called off and Grindr's request fetches the page itself. Only a guard; the read normally lands within a
         * second. Kept well under Grindr's own call timeout (about 35 s on 26.0.1), so Grindr's own request still
         * has most of its time left.
         */
        private const val JOIN_LIMIT_MS = 12_000L

        /** 26.0.1: how often a waiting request checks whether Grindr stopped its call meanwhile. */
        private const val JOIN_CHECK_MS = 100L

        /** At most this many grids keep what is needed to fetch their pages ahead (the order keeps at most 4). */
        private const val MAX_READERS = 8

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

        /** Names the Assignments interceptor needs to read the request address and the page text. */
        private val TEXT_KEYS = listOf(
            K.LIB_OKHTTP_CHAIN_PROCEED,
            K.LIB_OKHTTP_REQUEST_URL,
            K.LIB_OKHTTP_RESPONSE_BODY_METHOD,
            K.LIB_OKHTTP_REQUEST_NEW_BUILDER,
            K.LIB_OKHTTP_REQUEST_BUILDER_URL,
            K.LIB_OKHTTP_REQUEST_BUILDER_BUILD,
        )

        /**
         * Extra names the text path needs to fetch pages ahead in the background (all optional: without them the
         * grid is still sorted, but only among the profiles of the page Grindr fetched).
         */
        val TEXT_READ_AHEAD_KEYS = listOf(
            K.LIB_OKHTTP_CHAIN_CALL,
            K.LIB_OKHTTP_CALL,
            K.LIB_OKHTTP_CALL_EXECUTE,
            K.LIB_OKHTTP_CLIENT,
            K.LIB_OKHTTP_CLIENT_NEW_CALL,
        )

        /** Request settings only the map view sends: its pages are not grid pages. */
        private val MAP_SETTINGS = listOf("minLat", "maxLat", "minLon", "maxLon", "minDistanceMeters")

        private val order = GridDistanceOrder<Any?, Any>()

        /** Finishes Grindr's own grid calls on 26.28.0 (light work: read the page, resume Grindr's call). */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** The mod's own read-ahead thread: background reads run here, one at a time, never on Grindr's threads. */
        @Volatile
        private var aheadThread: Thread? = null

        private val aheadScope: CoroutineScope by lazy {
            val executor = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "GrindrPlus grid read-ahead").apply {
                    isDaemon = true
                    aheadThread = this
                }
            }
            CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        }

        /** True while the read-ahead loop runs. */
        private val pumping = AtomicBoolean(false)

        /** Fetches one page ahead for a grid: the page and its answer, or null when it failed. */
        private interface PageReader {
            suspend fun read(page: Int): Pair<GridPage<Any?>, Any>?
        }

        /** How to fetch pages ahead, per grid identity (Grindr's latest request of that grid). */
        private val readers = ConcurrentHashMap<String, PageReader>()

        /** 26.0.1: the read-ahead requests on their way, known by object identity (nothing is added to them). */
        private val readAheadRequests: MutableSet<Any> =
            Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()))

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

        @Volatile
        private var noDetachedNoted = false

        /**
         * True when the Assignments interceptor should hand grid requests to [interceptGridText]: the text path is
         * on, or a grid still has pages fetched ahead (after the switch went off).
         */
        val handlesTextGrid: Boolean get() = textActive || order.hasPending

        /**
         * 26.0.1: true for the mod's own background read (by object identity, or because it runs on the mod's
         * read-ahead thread). The Assignments interceptor then handles it like any other request: no sorting, no
         * reading ahead again.
         */
        fun isReadAhead(request: Any?): Boolean =
            request != null && (Thread.currentThread() === aheadThread || readAheadRequests.contains(request))

        /** 26.0.1: marks [request] as the mod's own background read while it is sent. */
        fun markReadAhead(request: Any) {
            readAheadRequests.add(request)
        }

        fun unmarkReadAhead(request: Any) {
            readAheadRequests.remove(request)
        }

        /** True when [path] (the request's encoded path) is the grid's path. */
        fun isGridPath(path: String): Boolean = path.endsWith("/$GRID_PATH")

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

        // ---------------------------------------------------------------------------------------------------------
        // Background reads (both versions)
        // ---------------------------------------------------------------------------------------------------------

        private fun keepReader(identity: String, reader: PageReader) {
            readers[identity] = reader
            if (readers.size > MAX_READERS) {
                val kept = order.identities()
                readers.keys.removeAll { it !in kept }
            }
        }

        /** Starts the read-ahead loop if it isn't running. Never throws. */
        private fun kickReadAhead() {
            try {
                if (!order.wantsAhead()) return
                if (pumping.compareAndSet(false, true)) {
                    aheadScope.launch { pump() }
                }
            } catch (t: Throwable) {
                pumping.set(false)
                note("Couldn't start fetching grid pages ahead (${what(t)})")
            }
        }

        /** One read at a time, for whichever grid needs one, until none does. */
        private suspend fun pump() {
            try {
                while (true) {
                    val ahead = order.planAhead()
                    if (ahead == null) {
                        pumping.set(false)
                        // A page shown just now may want a read: go on if nobody else started the loop.
                        if (!order.wantsAhead() || !pumping.compareAndSet(false, true)) return
                        continue
                    }
                    runAhead(ahead)
                }
            } catch (t: Throwable) {
                pumping.set(false)
                note("Fetching grid pages ahead stopped (${what(t)})")
            }
        }

        private suspend fun runAhead(ahead: GridDistanceOrder<Any?, Any>.Ahead) {
            val reader = readers[ahead.identity]
            if (reader == null) {
                // This grid can't be read ahead in this Grindr version: stop for this round, quietly, no wait.
                if (order.send(ahead)) order.landed(ahead, null, null)
                return
            }
            HumanDelay.pause(READ_AHEAD_PLACE, READ_AHEAD_PACE_MS)
            // Called off meanwhile (Grindr asked for this page, a newer page 1, switch off): nothing is sent.
            if (!order.send(ahead)) return
            var result: Pair<GridPage<Any?>, Any>? = null
            try {
                try {
                    // The latest request of this grid (it may have changed during the wait; same grid, same settings).
                    val current = readers[ahead.identity] ?: reader
                    result = withTimeoutOrNull(READ_LIMIT_MS) { current.read(ahead.pageNumber) }
                } catch (t: Throwable) {
                    note("Grid page ${ahead.pageNumber} couldn't be fetched ahead (${what(t)})")
                }
                if (result == null && !ahead.isCancelled) {
                    note("Grid page ${ahead.pageNumber} couldn't be fetched ahead; this grid fetches no more pages ahead until it starts over")
                }
            } finally {
                // Always, once sent: a read left "on its way" would block that grid's reads and any request that
                // waits for it.
                order.landed(ahead, result?.first, result?.second)
            }
        }

        // ---------------------------------------------------------------------------------------------------------
        // Service path (26.28.0)
        // ---------------------------------------------------------------------------------------------------------

        /** A continuation of Grindr's continuation type that hands its one answer to [onAnswer]. */
        private fun continuationProxy(
            continuationType: Class<*>,
            context: Any?,
            onAnswer: (Any?) -> Unit,
        ): Pair<Any, AtomicBoolean> {
            val once = AtomicBoolean(false)
            val proxy = Proxy.newProxyInstance(continuationType.classLoader, arrayOf(continuationType)) { self, m, a ->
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
            return proxy to once
        }

        /**
         * An empty context of Grindr's own context type, for background reads: it holds nothing (no job, no
         * dispatcher), so a read is tied to none of Grindr's calls and its answer comes back on the network thread.
         * Its four methods are told apart by their inputs and result: two inputs (fold: nothing to fold), one input
         * of the context type (plus: the other context), one input and the context type as result (minusKey:
         * nothing to remove), any other one input (get: no element). Null when the type doesn't have that shape.
         */
        private fun detachedContext(contextType: Class<*>): Any? {
            if (!contextType.isInterface) return null
            val methods = contextType.declaredMethods.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            val fold = methods.count { it.parameterTypes.size == 2 }
            val plus = methods.count { it.parameterTypes.size == 1 && it.parameterTypes[0] == contextType }
            val minus = methods.count { it.parameterTypes.size == 1 && it.parameterTypes[0] != contextType && it.returnType == contextType }
            val get = methods.count { it.parameterTypes.size == 1 && it.parameterTypes[0] != contextType && it.returnType != contextType }
            if (methods.size != 4 || fold != 1 || plus != 1 || minus != 1 || get != 1) return null
            return Proxy.newProxyInstance(contextType.classLoader, arrayOf(contextType)) { self, m, a ->
                when {
                    m.declaringClass == Any::class.java -> when (m.name) {
                        "equals" -> self === a?.getOrNull(0)
                        "hashCode" -> System.identityHashCode(self)
                        else -> "GrindrPlus grid read-ahead context"
                    }
                    a == null || a.isEmpty() -> null
                    a.size == 2 -> a[0]
                    m.parameterTypes[0] == contextType -> a[0]
                    m.returnType == contextType -> self
                    else -> null
                }
            }
        }

        /** The detached context made last, by context type (the type never changes within one Grindr run). */
        @Volatile
        private var detachedCache: Pair<Class<*>, Any?>? = null

        private fun detachedFor(contextType: Class<*>): Any? {
            detachedCache?.let { if (it.first == contextType) return it.second }
            val made = detachedContext(contextType)
            detachedCache = contextType to made
            return made
        }

        /**
         * What the mod needs to send Grindr's grid service call again for another page, without any of Grindr's
         * calls: the handler, the call's inputs (Grindr's continuation left out) and the continuation type.
         */
        private class ServiceTemplate(
            val handler: InvocationHandler,
            val proxy: Any,
            val method: Method,
            val args: Array<Any?>,
            val queryIndex: Int,
            val query: Map<*, *>,
            val continuationType: Class<*>,
            val detached: Any,
        ) : PageReader {
            override suspend fun read(page: Int): Pair<GridPage<Any?>, Any>? {
                val value = suspendCancellableCoroutine<Any?> { waiting ->
                    val onAnswer: (Any?) -> Unit = { answer -> if (waiting.isActive) waiting.resume(answer) }
                    val newArgs = args.copyOf()
                    newArgs[queryIndex] = withPage(query, page)
                    val (continuation, once) = continuationProxy(continuationType, detached, onAnswer)
                    newArgs[newArgs.size - 1] = continuation
                    val first = handler.invoke(proxy, method, newArgs)
                    if (isSuspended(first)) {
                        suspendMarker = first
                    } else if (once.compareAndSet(false, true)) {
                        onAnswer(first)
                    }
                }
                val read = readServicePage(value, page) ?: return null
                if (value == null || read.items == null) return null
                return read to value
            }
        }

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
            val continuationType: Class<*>,
            private val resumeMethod: Method,
            private val context: Any?,
            val contextType: Class<*>,
            private val intercepted: Method?,
        ) {
            /** True when Grindr's call can be resumed later, so it can wait. */
            val canWait: Boolean get() = intercepted != null

            /** A template for background reads of this grid, or null when this version can't send them detached. */
            fun template(): ServiceTemplate? {
                val detached = detachedFor(contextType) ?: return null
                val copy = args.copyOf()
                copy[copy.size - 1] = null
                return ServiceTemplate(handler, proxy, method, copy, queryIndex, query, continuationType, detached)
            }

            /** Grindr's own call, ready to send: its own settings and context, with a mod continuation. */
            class Prepared(val args: Array<Any?>, val once: AtomicBoolean, val onAnswer: (Any?) -> Unit)

            /**
             * Makes Grindr's own call ready to send (nothing is sent yet). A failure here means the mod can't take
             * the call over; Grindr's call can then still go out as usual.
             */
            fun prepareOwn(onAnswer: (Any?) -> Unit): Prepared {
                val newArgs = args.copyOf()
                val (continuation, once) = continuationProxy(continuationType, context, onAnswer)
                newArgs[newArgs.size - 1] = continuation
                return Prepared(newArgs, once, onAnswer)
            }

            /** Sends a call made ready by [prepareOwn]; its answer goes to its onAnswer once. */
            fun send(prepared: Prepared): Any? {
                val first = handler.invoke(proxy, method, prepared.args)
                if (isSuspended(first)) {
                    suspendMarker = first
                } else if (prepared.once.compareAndSet(false, true)) {
                    prepared.onAnswer(first)
                }
                return first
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
                        contextMethod.invoke(grindrContinuation), contextMethod.returnType,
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
                // Without a way to resume Grindr's call later the mod can't sort Grindr's own page before Grindr
                // sees it: leave the grid as the server sends it.
                if (!cantWaitNoted) {
                    cantWaitNoted = true
                    note("Grid sorting can't wait for pages in this Grindr version; the grid is left as the server sends it")
                }
                return passOn(link)
            }
            val start = try {
                order.start(link.identity, link.pageNumber, sorting = parsedActive, canWait = suspendMarker != null)
            } catch (t: Throwable) {
                note("Couldn't sort a grid page; left as it is (${what(t)})")
                null
            } ?: return passOn(link)
            if (start !is GridDistanceOrder.Start.PassThrough) rememberTemplate(link)
            return when (start) {
                is GridDistanceOrder.Start.PassThrough -> {
                    start.note?.let { note(it) }
                    passOn(link)
                }
                is GridDistanceOrder.Start.Serve -> serveNow(link.identity, start.served)
                is GridDistanceOrder.Start.Own -> serviceOwn(link, start.round)
                is GridDistanceOrder.Start.Join -> serviceJoin(link, start.ahead)
            }
        }

        private fun rememberTemplate(link: ServiceLink) {
            try {
                val template = link.template()
                if (template == null) {
                    if (!noDetachedNoted) {
                        noDetachedNoted = true
                        note("Grid pages can't be fetched ahead in this Grindr version; each page is sorted among the profiles in hand")
                    }
                    return
                }
                keepReader(link.identity, template)
            } catch (t: Throwable) {
                note("Couldn't prepare fetching grid pages ahead (${what(t)})")
            }
        }

        /** A page fetched ahead, given to Grindr at once. Never throws. */
        private fun serveNow(identity: String, served: GridServed<Any?, Any>): Any = try {
            applyServed(served)
        } catch (t: Throwable) {
            note(order.servedFailed(identity, served) + " (${what(t)})")
            served.source
        } finally {
            kickReadAhead()
        }

        /** Sends Grindr's own call for its page, shows it sorted as soon as it comes, then reads ahead. */
        private fun serviceOwn(link: ServiceLink, round: GridDistanceOrder<Any?, Any>.Round): Any? {
            val own = CompletableDeferred<Any?>()
            val prepared = try {
                link.prepareOwn { own.complete(it) }
            } catch (t: Throwable) {
                // Nothing was sent: Grindr's call goes out as usual, its page as the server sends it.
                round.dropped()
                note("Couldn't sort grid page ${round.pageNumber}; left as it is (${what(t)})")
                return passOn(link)
            }
            val first = try {
                link.send(prepared)
            } catch (t: Throwable) {
                round.dropped()
                throw t
            }
            if (!isSuspended(first)) return finishOwn(round, first)
            scope.launch {
                var answer: Any? = null
                try {
                    answer = own.await()
                    answer = finishOwn(round, answer)
                } catch (t: Throwable) {
                    note(round.abandon("Couldn't sort grid page ${round.pageNumber} (${what(t)})"))
                } finally {
                    giveGrindr(link, answer, round.pageNumber)
                }
            }
            return first
        }

        /** The page to give Grindr for its own call's answer [value]. Never throws. */
        private fun finishOwn(round: GridDistanceOrder<Any?, Any>.Round, value: Any?): Any? {
            try {
                val page = readServicePage(value, round.pageNumber)
                if (page == null || value == null) {
                    // A failed call or not a page: Grindr gets it exactly as Retrofit gave it, and may ask again.
                    round.dropped()
                    return value
                }
                val served = round.received(page, value) ?: return value
                return try {
                    applyServed(served)
                } catch (t: Throwable) {
                    note(round.abandon("Couldn't show grid page ${round.pageNumber} in distance order (${what(t)})"))
                    value
                }
            } catch (t: Throwable) {
                note(round.abandon("Couldn't sort grid page ${round.pageNumber} (${what(t)})"))
                return value
            } finally {
                kickReadAhead()
            }
        }

        /**
         * The page Grindr asks for is on its way in the background: Grindr's call waits for it (it is suspended and
         * resumed exactly once, when the page lands or after [JOIN_LIMIT_MS], whichever comes first). Cancelling
         * Grindr's call doesn't stop the background read. The mod can't see that Grindr's call was cancelled while
         * it waits; after the limit the read is called off and Grindr's own call is sent with Grindr's own context,
         * so a cancelled call then gets its cancellation at once and nothing goes out.
         */
        private fun serviceJoin(link: ServiceLink, ahead: GridDistanceOrder<Any?, Any>.Ahead): Any? {
            val marker = suspendMarker ?: return afterJoinNow(link, ahead)
            val once = AtomicBoolean(false)
            val timer = try {
                scope.launch {
                    delay(JOIN_LIMIT_MS)
                    if (once.compareAndSet(false, true)) {
                        note("Grid page ${ahead.pageNumber} took too long to arrive in the background; it is fetched as usual")
                        finishJoin(link, ahead)
                    }
                }
            } catch (t: Throwable) {
                note("Couldn't wait for grid page ${ahead.pageNumber} (${what(t)}); it is fetched now")
                return afterJoinNow(link, ahead)
            }
            // The listener may run while the order holds its lock: it only hands the work on.
            ahead.landing.onDone {
                if (once.compareAndSet(false, true)) {
                    timer.cancel()
                    scope.launch { finishJoin(link, ahead) }
                }
            }
            return marker
        }

        /** Only when the "suspended" marker is unknown (can't happen after page 1): don't wait, fetch it now. */
        private fun afterJoinNow(link: ServiceLink, ahead: GridDistanceOrder<Any?, Any>.Ahead): Any? =
            when (val next = order.joined(ahead)) {
                is GridDistanceOrder.Start.Serve -> serveNow(link.identity, next.served)
                is GridDistanceOrder.Start.Own -> serviceOwn(link, next.round)
                else -> passOn(link)
            }

        private suspend fun finishJoin(link: ServiceLink, ahead: GridDistanceOrder<Any?, Any>.Ahead) {
            var answer: Any? = null
            var resume = true
            try {
                answer = when (val next = order.joined(ahead)) {
                    is GridDistanceOrder.Start.Serve -> serveNow(link.identity, next.served)
                    is GridDistanceOrder.Start.Own -> {
                        val value = try {
                            sendAndWait(link)
                        } catch (t: Throwable) {
                            next.round.dropped()
                            throw t
                        }
                        finishOwn(next.round, value)
                    }
                    is GridDistanceOrder.Start.PassThrough -> {
                        next.note?.let { note(it) }
                        sendAndWait(link)
                    }
                    is GridDistanceOrder.Start.Join -> sendAndWait(link)
                }
            } catch (t: Throwable) {
                note("Couldn't give Grindr grid page ${ahead.pageNumber} from the page fetched ahead (${what(t)}); it is fetched as usual")
                try {
                    // Grindr's own call with Grindr's own continuation: Retrofit then resumes Grindr itself.
                    val first = passOn(link)
                    if (isSuspended(first)) resume = false else answer = first
                } catch (t2: Throwable) {
                    Logger.e("Couldn't fetch grid page ${ahead.pageNumber} for Grindr (${what(t2)})", LogSource.HOOK)
                    answer = null
                }
            } finally {
                if (resume) giveGrindr(link, answer, ahead.pageNumber)
            }
        }

        /**
         * Sends Grindr's own call (its own settings and context, so cancelling Grindr's call cancels it) and waits
         * for its answer.
         */
        private suspend fun sendAndWait(link: ServiceLink): Any? {
            val own = CompletableDeferred<Any?>()
            link.send(link.prepareOwn { own.complete(it) })
            return own.await()
        }

        private fun giveGrindr(link: ServiceLink, answer: Any?, page: Int) {
            try {
                link.resumeGrindr(answer)
            } catch (t: Throwable) {
                Logger.e("Couldn't give Grindr grid page $page (${what(t)})", LogSource.HOOK)
            }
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
         * Called by the Assignments interceptor before Grindr's grid request goes out (never for the mod's own
         * background reads, see [isReadAhead]). Returns the answer to give Grindr, or null when this request isn't
         * handled here (then the interceptor works as usual).
         * [sendOwn] sends Grindr's own request on (it throws what the chain throws). [readPage] sends the same
         * request to another address (the page number changed) through Grindr's client on the calling thread and
         * gives null when it failed; null when this version can't. [grindrCancelled] tells whether Grindr stopped
         * this call. Only a page on its way in the background makes this wait (on Grindr's network thread).
         */
        fun interceptGridText(
            path: String,
            address: String?,
            sendOwn: () -> OwnText,
            readPage: ((String) -> TextAnswer?)?,
            grindrCancelled: () -> Boolean,
        ): Any? {
            if (!handlesTextGrid || !isGridPath(path) || address.isNullOrEmpty()) return null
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
            if (start !is GridDistanceOrder.Start.PassThrough && readPage != null) {
                keepReader(identity, textReader(address, readPage))
            }
            return textStart(identity, start, sendOwn, grindrCancelled, joined = false)
        }

        private fun textReader(address: String, readPage: (String) -> TextAnswer?): PageReader = object : PageReader {
            override suspend fun read(page: Int): Pair<GridPage<Any?>, Any>? {
                val answer = readPage(GridAddress.withPage(address, page)) ?: return null
                val source = textSource(answer, page)
                return if (source.page.items == null) null else source.page to source
            }
        }

        private fun textStart(
            identity: String,
            start: GridDistanceOrder.Start<Any?, Any>,
            sendOwn: () -> OwnText,
            grindrCancelled: () -> Boolean,
            joined: Boolean,
        ): Any? = when (start) {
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
            } finally {
                kickReadAhead()
            }
            is GridDistanceOrder.Start.Own -> try {
                textOwn(start.round, sendOwn)
            } finally {
                kickReadAhead()
            }
            is GridDistanceOrder.Start.Join -> if (joined) null else {
                waitForLanding(start.ahead, grindrCancelled)
                textStart(identity, order.joined(start.ahead), sendOwn, grindrCancelled, joined = true)
            }
        }

        /**
         * Waits on Grindr's network thread for the page on its way. If Grindr stops its call meanwhile, it gets the
         * same failure OkHttp gives a stopped call; the background read goes on.
         */
        private fun waitForLanding(ahead: GridDistanceOrder<Any?, Any>.Ahead, grindrCancelled: () -> Boolean) {
            val until = System.nanoTime() + JOIN_LIMIT_MS * 1_000_000L
            while (!ahead.landing.await(JOIN_CHECK_MS)) {
                if (grindrCancelled()) throw IOException("Canceled")
                if (System.nanoTime() - until > 0) {
                    note("Grid page ${ahead.pageNumber} took too long to arrive in the background; it is fetched as usual")
                    return
                }
            }
        }

        private fun textOwn(round: GridDistanceOrder<Any?, Any>.Round, sendOwn: () -> OwnText): Any {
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
                val served = round.received(source.page, source)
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
