package com.grindrplus.hooks

import com.grindrplus.core.Config
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.hooks.grid.GridDistanceOrder
import com.grindrplus.hooks.grid.GridItem
import com.grindrplus.hooks.grid.GridPage
import com.grindrplus.hooks.grid.GridResult
import com.grindrplus.utils.Hook
import com.grindrplus.utils.RetrofitUtils
import com.grindrplus.utils.RetrofitUtils.getSuccessValue
import com.grindrplus.utils.RetrofitUtils.isGET
import com.grindrplus.utils.RetrofitUtils.isSuccess
import com.grindrplus.utils.withSuspendResult
import de.robv.android.xposed.XposedHelpers.getBooleanField
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * Keeps the main grid in distance order: profiles much farther than what the grid has reached are held back and
 * shown later (see [GridDistanceOrder] for the rule). Each grid page from Grindr's server passes here once, in page
 * order, before the grid shows or saves it.
 *
 * Where the pages are read depends on the Grindr version:
 * - When Grindr's grid model carries each profile's distance (26.28.0), the grid service's answer is read and its
 *   item list is put back in the new order, before Grindr saves the page.
 * - When it doesn't (26.0.1 drops the distance while reading the page), the page text is reordered inside the
 *   Assignments interceptor's network step, which calls [onCascadeText] before Grindr reads the page.
 * Only one of the two is ever switched on. Any problem leaves the page as the server sent it, with one log line.
 */
class DistanceSortedGrid : Hook(
    NAME,
    "Shows the grid closest first. Far profiles that arrive early are shown later."
) {
    override fun init() {
        order.reset()
        if (PARSED_KEYS.all { GrindrNames.has(it) }) {
            if (!serviceHooked) {
                serviceHooked = true
                hookGridService()
            }
            parsedActive = true
            textActive = false
            Logger.i("Sorting the grid by distance from the grid service's answer", LogSource.HOOK, NAME)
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
        order.reset()
    }

    private fun hookGridService() {
        val serviceClass = findClass(GrindrNames.name(K.CASCADE_SERVICE))
        RetrofitUtils.hookService(serviceClass) { originalHandler, proxy, method, args ->
            val result = originalHandler.invoke(proxy, method, args)
            try {
                if (parsedActive && result != null && method.isGET(GRID_PATH)) {
                    val query = args.firstOrNull { it is Map<*, *> } as? Map<*, *>
                    val request = if (query == null) {
                        note("Grid request had no settings to read; page left as it is")
                        null
                    } else {
                        readRequest { query[it] }
                    }
                    if (request != null) {
                        withSuspendResult(args, result) { _, value -> sortParsedPage(value, request) }
                    }
                }
            } catch (t: Throwable) {
                note("Couldn't watch a grid page; left as it is (${t.message ?: t.javaClass.simpleName})")
            }
            result
        }
    }

    companion object {
        const val NAME = "Sort grid by distance"
        private const val ASSIGNMENTS_INTERCEPTOR = "Assignments interceptor"
        private const val GRID_PATH = "v4/cascade"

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

        /** Names the Assignments interceptor needs to read the request address that [onCascadeText] gets. */
        private val TEXT_KEYS = listOf(
            K.LIB_OKHTTP_CHAIN_PROCEED,
            K.LIB_OKHTTP_REQUEST_URL,
            K.LIB_OKHTTP_RESPONSE_BODY_METHOD,
        )

        /** Request settings only the map view sends: its pages are not grid pages. */
        private val MAP_SETTINGS = listOf("minLat", "maxLat", "minLon", "maxLon", "minDistanceMeters")

        private val order = GridDistanceOrder<Any?>()

        @Volatile
        private var parsedActive = false

        @Volatile
        private var textActive = false

        @Volatile
        private var serviceHooked = false

        private fun note(line: String) = Logger.i(line, LogSource.HOOK, NAME)

        /** The page asked for, or null when the request is not a grid page (map view) or can't be read. */
        private class Request(val pageNumber: Int?)

        private fun readRequest(setting: (String) -> Any?): Request? {
            if (MAP_SETTINGS.any { setting(it) != null }) return null
            val raw = setting("pageNumber") ?: return Request(null)
            val number = raw.toString().trim().toIntOrNull()
            if (number == null) {
                note("Grid request had a page number that couldn't be read; page left as it is")
                return null
            }
            return Request(number)
        }

        private fun sortParsedPage(value: Any, request: Request): Any {
            try {
                if (!parsedActive || !value.isSuccess()) return value
                val response = value.getSuccessValue()
                if (response.javaClass.name != GrindrNames.name(K.CASCADE_RESPONSE)) {
                    note("Grid answer was not a grid page; left as it is")
                    return value
                }
                val itemsField = GrindrNames.name(K.CASCADE_RESPONSE_ITEMS)
                val items = getObjectField(response, itemsField) as? List<*>
                val nextPage = getObjectField(response, GrindrNames.name(K.CASCADE_RESPONSE_NEXT_PAGE)) as? Int
                val shuffled = getBooleanField(response, GrindrNames.name(K.CASCADE_RESPONSE_SHUFFLED))

                val profileClass = GrindrNames.name(K.CASCADE_PROFILE_ITEM)
                val dataField = GrindrNames.name(K.CASCADE_PROFILE_ITEM_DATA)
                val distanceField = GrindrNames.name(K.CASCADE_PROFILE_DATA_DISTANCE_METERS)
                val gridItems = items?.map { item -> readParsedItem(item, profileClass, dataField, distanceField) }

                val result = order.onPage(GridPage(request.pageNumber, nextPage, shuffled, gridItems))
                result.note?.let { note(it) }
                if (result is GridResult.Reordered) {
                    setObjectField(response, itemsField, ArrayList(result.items))
                }
            } catch (t: Throwable) {
                note("Couldn't sort a grid page; left as it is (${t.message ?: t.javaClass.simpleName})")
            }
            return value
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

        /**
         * 26.0.1 path, called by the Assignments interceptor with a grid page's text (after its own changes) and the
         * request address. Gives back the page text in the new order, or [text] unchanged. Never throws.
         */
        fun onCascadeText(text: String, path: String, address: String?): String {
            if (!textActive || !path.endsWith("/$GRID_PATH")) return text
            return try {
                val settings = querySettings(address)
                val request = if (settings == null) {
                    note("Grid request address couldn't be read; page left as it is")
                    null
                } else {
                    readRequest { settings[it] }
                }
                if (request == null) text else sortPageText(text, request)
            } catch (t: Throwable) {
                note("Couldn't sort a grid page; left as it is (${t.message ?: t.javaClass.simpleName})")
                text
            }
        }

        private fun querySettings(address: String?): Map<String, String>? {
            if (address.isNullOrEmpty()) return null
            val query = URI(address).rawQuery ?: return emptyMap()
            val out = HashMap<String, String>()
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                val at = part.indexOf('=')
                val name = URLDecoder.decode(if (at < 0) part else part.substring(0, at), "UTF-8")
                val value = if (at < 0) "" else URLDecoder.decode(part.substring(at + 1), "UTF-8")
                out.putIfAbsent(name, value)
            }
            return out
        }

        private fun sortPageText(text: String, request: Request): String {
            val root = JSONObject(text)
            val array = root.optJSONArray("items")
            val nextPage = if (!root.has("nextPage") || root.isNull("nextPage")) null else root.optInt("nextPage")
            val shuffled = root.optBoolean("shuffled", false)
            val gridItems = array?.let { a -> (0 until a.length()).map { readTextItem(a.opt(it)) } }

            val result = order.onPage(GridPage(request.pageNumber, nextPage, shuffled, gridItems))
            result.note?.let { note(it) }
            if (result !is GridResult.Reordered) return text
            val reordered = JSONArray()
            result.items.forEach { reordered.put(it) }
            root.put("items", reordered)
            return root.toString()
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
