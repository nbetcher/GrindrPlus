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
        /** The table format every build reads. */
        const val SCHEMA = 1

        /**
         * The format of a table that needs this round's new code: a hand-set text name, or an "either" group
         * answered by a later member (the newer Grindr name). Builds made before that code refuse it, because
         * their [parse] accepts only [SCHEMA].
         */
        const val SCHEMA_2 = 2

        /** Every table format this build reads. */
        val SUPPORTED_SCHEMAS: Set<Int> = setOf(SCHEMA, SCHEMA_2)

        const val STATUS_RESOLVED = "resolved"
        const val KIND_TEXT = "text"

        /** A short, safe description of [t] for logs: its class and the start of its message. */
        internal fun describe(t: Throwable): String =
            "${t.javaClass.simpleName}: ${t.message.orEmpty().take(120)}"

        /**
         * The format a table needs: [SCHEMA_2] when it has a resolved entry of kind `text`, or when an "either"
         * group (each a list of keys, older Grindr name first) is answered by a member other than its first;
         * otherwise [SCHEMA]. "Answered" uses the mod's own rule ([isResolved]): the first resolved member.
         */
        fun neededSchema(entries: Map<String, NameEntry>, eitherGroups: List<List<String>>): Int {
            fun resolved(key: String) = entries[key]?.let { it.status == STATUS_RESOLVED && it.value.isNotEmpty() } == true
            val textName = entries.values.any { it.kind == KIND_TEXT && it.status == STATUS_RESOLVED && it.value.isNotEmpty() }
            val laterMember = eitherGroups.any { group ->
                val found = group.firstOrNull { resolved(it) }
                found != null && found != group.first()
            }
            return if (textName || laterMember) SCHEMA_2 else SCHEMA
        }

        /** True when [json] reads as a table whose format is newer than any this build knows. */
        fun isNewerThanSupported(json: String): Boolean = try {
            val schema = JSONObject(json).optInt("schema", -1)
            schema > (SUPPORTED_SCHEMAS.maxOrNull() ?: SCHEMA)
        } catch (e: JSONException) {
            false
        }

        /** Reads a name table. Throws [IllegalArgumentException] for an unknown schema or a missing field. */
        fun parse(json: String): NameTable = parse(json, SUPPORTED_SCHEMAS)

        /**
         * [parse] limited to the formats in [supported]. Tests use `setOf(SCHEMA)` to stand for a build made
         * before schema 2 existed (that build's check was `schema == 1`).
         */
        internal fun parse(json: String, supported: Set<Int>): NameTable {
            try {
                val root = JSONObject(json)
                val schema = root.getInt("schema")
                require(schema in supported) { "Unsupported name table schema $schema" }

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
