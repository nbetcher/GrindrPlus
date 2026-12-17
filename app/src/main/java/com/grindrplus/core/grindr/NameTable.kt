package com.grindrplus.core.grindr

import org.json.JSONException
import org.json.JSONObject

/** One Grindr name in a [NameTable]. Only entries with [status] `resolved` carry a [value]. */
data class NameEntry(
    val kind: String,
    val value: String,
    val status: String,
    val via: String,
    val note: String = ""
)

/**
 * The Grindr names for one Grindr version: every key the mod uses, mapped to the obfuscated
 * name it has in that version, plus which keys each feature (hook name, or `core`) needs.
 */
class NameTable(
    val versionName: String,
    val versionCode: Long,
    val certSha1: String,
    val revision: Int,
    val entries: Map<String, NameEntry>,
    val features: Map<String, List<String>>
) {
    /** Resolved means marked `resolved` and carrying a name; anything else counts as unknown. */
    fun isResolved(key: String): Boolean =
        entries[key]?.let { it.status == STATUS_RESOLVED && it.value.isNotEmpty() } == true

    /** The [owner]'s keys that are not resolved, sorted. An owner absent from [features] has none. */
    fun missingFor(owner: String): List<String> =
        features[owner].orEmpty().filterNot { isResolved(it) }.distinct().sorted()

    companion object {
        const val SCHEMA = 1
        const val STATUS_RESOLVED = "resolved"

        /** A short, safe description of [t] for logs: its class and the start of its message. */
        internal fun describe(t: Throwable): String =
            "${t.javaClass.simpleName}: ${t.message.orEmpty().take(120)}"

        /** Reads a name table. Throws [IllegalArgumentException] for another schema or a missing field. */
        fun parse(json: String): NameTable {
            try {
                val root = JSONObject(json)
                val schema = root.getInt("schema")
                require(schema == SCHEMA) { "Unsupported name table schema $schema" }

                val grindr = root.getJSONObject("grindr")
                val entriesJson = root.getJSONObject("entries")
                val entries = LinkedHashMap<String, NameEntry>()
                for (key in entriesJson.keys()) {
                    val e = entriesJson.getJSONObject(key)
                    entries[key] = NameEntry(
                        kind = e.getString("kind"),
                        value = e.getString("value"),
                        status = e.getString("status"),
                        via = e.getString("via"),
                        note = e.optString("note", "")
                    )
                }

                val featuresJson = root.getJSONObject("features")
                val features = LinkedHashMap<String, List<String>>()
                for (owner in featuresJson.keys()) {
                    val keys = featuresJson.getJSONArray(owner)
                    features[owner] = (0 until keys.length()).map { keys.getString(it) }
                }

                return NameTable(
                    versionName = grindr.getString("versionName"),
                    versionCode = grindr.getLong("versionCode"),
                    certSha1 = grindr.getString("certSha1"),
                    revision = root.getInt("revision"),
                    entries = entries,
                    features = features
                )
            } catch (e: JSONException) {
                // Never pass the message on: org.json puts the table text into it.
                throw IllegalArgumentException("Invalid name table (${e.javaClass.simpleName})")
            }
        }
    }
}
