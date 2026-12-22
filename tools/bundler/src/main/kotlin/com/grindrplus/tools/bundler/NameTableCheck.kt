package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.BundleRejected
import org.json.JSONException
import org.json.JSONObject

/** The facts of a name table that publishing needs. */
data class TableFacts(val versionCode: Long, val versionName: String, val revision: Int)

/** Checks a name table before it is put into a download. */
object NameTableCheck {
    private const val CORE = "core"
    private const val RESOLVED = "resolved"
    private const val TEXT = "text"
    private const val SIMILARITY = "fingerprint"

    /** Table formats this tool publishes; the same as the mod's `NameTable.SUPPORTED_SCHEMAS`. */
    private val SCHEMAS = setOf(1, 2)

    fun notReady(versionName: String, versionCode: Long) =
        "This Grindr version ($versionName, $versionCode) isn't ready yet: some names the mod needs to start are missing."

    /**
     * Reads the table's version and `revision`, after checking that every `core` name is resolved.
     * The core check matches the mod's own (`HookGate.coreReady`): a name counts only when its entry is marked
     * `resolved` and has a value. Without them the mod stays off on that version, so it must never reach the phone.
     * A table that lists no `core` names at all is refused too, and so is one with a name the scanner found only by
     * similarity: that may be the wrong name.
     *
     * Also checks the table format: 1 or 2 only (the mod's `NameTable.SUPPORTED_SCHEMAS`), and a table with a
     * hand-set text name must be format 2, so GrindrPlus builds made before format 2 refuse it instead of using it.
     */
    fun check(bytes: ByteArray, name: String): TableFacts {
        val facts = try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val schema = json.getInt("schema")
            if (schema !in SCHEMAS) throw BundleRejected("$name has table format $schema; only formats 1 and 2 are known")
            val entries = json.getJSONObject("entries")
            val textName = entries.keySet().any { key ->
                val entry = entries.optJSONObject(key)
                entry != null && entry.optString("kind") == TEXT && entry.optString("status") == RESOLVED &&
                    entry.optString("value").isNotEmpty()
            }
            if (textName && schema < 2) {
                throw BundleRejected("$name has a hand-set text name, so its \"schema\" must be 2 (older GrindrPlus builds can't use it safely)")
            }
            val alike = entries.keySet().sorted().firstOrNull { key ->
                val entry = entries.optJSONObject(key)
                entry != null && entry.optString("status") == RESOLVED && entry.optString("via") == SIMILARITY
            }
            if (alike != null) throw BundleRejected("$name has a name found only by similarity: $alike")
            val grindr = json.getJSONObject("grindr")
            val features = json.getJSONObject("features")
            val coreKeys = if (features.has(CORE)) {
                features.getJSONArray(CORE).let { keys -> (0 until keys.length()).map { keys.getString(it) } }
            } else {
                emptyList()
            }
            if (coreKeys.isEmpty()) throw BundleRejected("$name doesn't list the names the mod needs to start")
            val coreReady = coreKeys.all { key ->
                val entry = entries.optJSONObject(key)
                entry != null && entry.optString("status") == RESOLVED && entry.optString("value").isNotEmpty()
            }
            val versionCode = grindr.getLong("versionCode")
            val versionName = grindr.getString("versionName")
            if (!coreReady) throw BundleRejected(notReady(versionName, versionCode))
            TableFacts(versionCode, versionName, json.getInt("revision"))
        } catch (e: JSONException) {
            throw BundleRejected("$name is not a name table")
        }
        if (facts.versionCode <= 0) throw BundleRejected("$name has no usable Grindr version code")
        if (facts.revision < 1) throw BundleRejected("The table's revision must be 1 or more")
        return facts
    }
}
