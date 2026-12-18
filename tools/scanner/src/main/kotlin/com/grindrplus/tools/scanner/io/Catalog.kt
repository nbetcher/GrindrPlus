package com.grindrplus.tools.scanner.io

import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.Path

/**
 * One catalog key. [optional] marks a name that may be missing from a version (for example one that no longer exists):
 * it still gets a table entry, but it is left out of the table's `features`, so it never switches a feature off.
 */
data class CatalogKey(
    val key: String,
    val kind: String,
    val owners: List<String>,
    val hint: String,
    val optional: Boolean = false,
)

/**
 * One "either" group of `catalog/keys.json`: for each of [owners], any one of [keys] is enough. [keys] are in
 * preference order; the first is the name older Grindr versions use.
 */
data class EitherGroup(val owners: List<String>, val keys: List<String>)

/** Reads `catalog/keys.json`. Bad content throws [IllegalArgumentException] with a plain message. */
object Catalog {
    /** `text` is a hand-set text value (no recipe), checked against the app's code when it is pinned. */
    val KINDS = setOf("class", "method", "field", "arg", "readable", "text")

    /** Catalog hints starting with this mark keys only a person can set (from pins). */
    const val PIN_ONLY_PREFIX = "pin-only: "

    /** Returns the keys sorted by name. */
    fun load(path: Path): List<CatalogKey> {
        val root = readJson(path)
        requireSchemaOne(root, path)
        val array = root.optJSONArray("keys") ?: throw IllegalArgumentException("${path.fileName} has no \"keys\" list")
        val seen = HashSet<String>()
        val out = mutableListOf<CatalogKey>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: throw IllegalArgumentException("${path.fileName}: entry ${i + 1} is not an object")
            val key = o.optString("key", "")
            if (key.isEmpty()) throw IllegalArgumentException("${path.fileName}: entry ${i + 1} has no key name")
            val kind = o.optString("kind", "")
            if (kind !in KINDS) throw IllegalArgumentException("${path.fileName}: key $key has an unknown kind \"$kind\"")
            if (!seen.add(key)) throw IllegalArgumentException("${path.fileName}: key $key is listed twice")
            val hint = o.optString("hint", "")
            if (kind == "text" && !hint.startsWith(PIN_ONLY_PREFIX)) {
                throw IllegalArgumentException(
                    "${path.fileName}: key $key is a text name, which only a person can set, so its hint must start with \"$PIN_ONLY_PREFIX\"",
                )
            }
            val optional = when (val v = o.opt("optional")) {
                null -> false
                is Boolean -> v
                else -> throw IllegalArgumentException("${path.fileName}: key $key has an \"optional\" value that is not true or false")
            }
            out += CatalogKey(key, kind, stringList(o.optJSONArray("owners"), key, path), hint, optional)
        }
        return out.sortedBy { it.key }
    }

    /**
     * Reads the optional `either` list of the catalog at [path], checked against [keys] (from [load]). No list means
     * no groups. Each group needs exactly `keys` and `owners`; 2 or more different catalog keys, none optional; 1 or
     * more owners, each an owner of every key in the group; and a key may be in only one group per owner. A broken
     * group throws [IllegalArgumentException] naming it.
     */
    fun loadEither(path: Path, keys: List<CatalogKey>): List<EitherGroup> {
        val root = readJson(path)
        requireSchemaOne(root, path)
        if (!root.has("either")) return emptyList()
        val array = root.opt("either") as? JSONArray
            ?: throw IllegalArgumentException("${path.fileName}: \"either\" must be a list")
        val byKey = keys.associateBy { it.key }
        val groupOf = HashMap<Pair<String, String>, Int>() // (owner, key) -> group number
        val out = ArrayList<EitherGroup>()
        for (i in 0 until array.length()) {
            val at = "${path.fileName}: \"either\" group ${i + 1}"
            val o = array.opt(i) as? JSONObject ?: throw IllegalArgumentException("$at is not an object")
            for (field in o.keySet().sorted()) {
                if (field != "keys" && field != "owners") throw IllegalArgumentException("$at has an unknown field \"$field\"")
            }
            val members = textList(o.opt("keys"), "$at: \"keys\"")
            val owners = textList(o.opt("owners"), "$at: \"owners\"")
            val named = "$at (${members.joinToString(", ")})"
            if (members.size < 2) throw IllegalArgumentException("$named needs 2 or more keys")
            if (members.toSet().size != members.size) throw IllegalArgumentException("$named lists a key twice")
            if (owners.isEmpty()) throw IllegalArgumentException("$named needs 1 or more owners")
            if (owners.toSet().size != owners.size) throw IllegalArgumentException("$named lists an owner twice")
            for (k in members) {
                val c = byKey[k] ?: throw IllegalArgumentException("$named names $k, which is not in the catalog")
                if (c.optional) throw IllegalArgumentException("$named names $k, which is optional; an either key can't be optional")
                for (owner in owners) {
                    if (owner !in c.owners) throw IllegalArgumentException("$named is for $owner, but $k is not owned by $owner")
                }
            }
            for (owner in owners) for (k in members) {
                val other = groupOf.put(owner to k, i + 1)
                if (other != null) throw IllegalArgumentException("$named: for $owner, $k is already in group $other")
            }
            out += EitherGroup(owners, members)
        }
        return out
    }

    private fun textList(v: Any?, what: String): List<String> {
        val array = v as? JSONArray ?: throw IllegalArgumentException("$what must be a list")
        return (0 until array.length()).map {
            (array.opt(it) as? String)?.takeIf { s -> s.isNotEmpty() } ?: throw IllegalArgumentException("$what holds an item that is not text")
        }
    }

    private fun stringList(array: JSONArray?, key: String, path: Path): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).map {
            array.opt(it) as? String ?: throw IllegalArgumentException("${path.fileName}: key $key has an owner that is not text")
        }
    }
}

internal fun readJson(path: Path): JSONObject {
    if (!Files.isRegularFile(path)) throw IllegalArgumentException("File not found: $path")
    return try {
        JSONObject(String(Files.readAllBytes(path), Charsets.UTF_8))
    } catch (e: org.json.JSONException) {
        throw IllegalArgumentException("${path.fileName} is not valid JSON: ${e.message}")
    }
}

internal fun requireSchemaOne(root: JSONObject, path: Path) {
    if (root.optInt("schema", -1) != 1) throw IllegalArgumentException("${path.fileName} is not a schema 1 file")
}
