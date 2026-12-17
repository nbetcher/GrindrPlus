package com.grindrplus.tools.scanner.io

import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.Path

data class CatalogKey(val key: String, val kind: String, val owners: List<String>, val hint: String)

/** Reads `catalog/keys.json`. Bad content throws [IllegalArgumentException] with a plain message. */
object Catalog {
    val KINDS = setOf("class", "method", "field", "arg", "readable")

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
            out += CatalogKey(key, kind, stringList(o.optJSONArray("owners"), key, path), o.optString("hint", ""))
        }
        return out.sortedBy { it.key }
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
