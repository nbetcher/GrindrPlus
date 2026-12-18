package com.grindrplus.tools.scanner.recipe

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/**
 * How to find the name for [key]. A class recipe tests every class; a method or field recipe tests the members of
 * the class found for [owner]; an arg recipe tests each input of the method found for [method] (or of every
 * constructor of [owner] when [method] is `<init>`). It resolves only when exactly one candidate meets every
 * condition in [where].
 */
data class Recipe(
    val key: String,
    val kind: String,
    val owner: String?,
    val method: String?,
    val where: List<Condition>,
)

/** Reads recipe files: `{ "schema": 1, "recipes": [ { "key", "kind", "owner", "method", "where", "note" } ] }`. */
object Recipes {
    /** Recipe keys starting with this are helper anchors: not in the catalog and never written to a table. */
    const val ANCHOR_PREFIX = "anchor."

    /**
     * `readable` is accepted as another word for `class` (both find one class). The catalog kind `text` is left out on
     * purpose: a text name is only ever set by a person, so a `text` recipe is an error.
     */
    val KINDS = setOf("class", "method", "field", "arg", "readable")

    private val ROOT_FIELDS = setOf("schema", "recipes")

    /** `note` is free text for people reading the file; the scanner ignores it. */
    private val RECIPE_FIELDS = setOf("key", "kind", "owner", "method", "where", "note")

    /**
     * Reads every `*.json` file in [dir] (not sub-folders) and returns all recipes sorted by key.
     * A key in two places, an unknown condition or any other bad content throws [IllegalArgumentException]
     * naming the file and the key.
     */
    fun loadDir(dir: Path): List<Recipe> {
        if (!Files.isDirectory(dir)) throw IllegalArgumentException("Folder not found: $dir")
        val files = Files.newDirectoryStream(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().lowercase().endsWith(".json") }
        }.sortedBy { it.fileName.toString() }
        val fileOf = TreeMap<String, String>()
        val out = ArrayList<Recipe>()
        for (file in files) {
            val name = file.fileName.toString()
            for (r in parse(String(Files.readAllBytes(file), Charsets.UTF_8), name)) {
                val other = fileOf.put(r.key, name)
                if (other != null) throw IllegalArgumentException("Recipe ${r.key} is in both $other and $name")
                out += r
            }
        }
        return out.sortedBy { it.key }
    }

    /** Reads one recipe file's text; [source] names it in messages. */
    fun parse(json: String, source: String): List<Recipe> {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalArgumentException("$source is not valid JSON: ${e.message}")
        }
        for (field in root.keySet().sorted()) {
            if (field !in ROOT_FIELDS) throw IllegalArgumentException("$source has an unknown field \"$field\"")
        }
        if (root.optInt("schema", -1) != 1) throw IllegalArgumentException("$source is not a schema 1 file")
        val list = root.opt("recipes") as? JSONArray
            ?: throw IllegalArgumentException("$source has no \"recipes\" list")
        val seen = HashSet<String>()
        val out = ArrayList<Recipe>()
        for (i in 0 until list.length()) {
            val o = list.opt(i) as? JSONObject
                ?: throw IllegalArgumentException("$source: recipe ${i + 1} is not an object")
            val key = (o.opt("key") as? String)?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("$source: recipe ${i + 1} has no key name")
            val at = "$source: recipe $key"
            if (!seen.add(key)) throw IllegalArgumentException("$at is listed twice")
            out += parseOne(o, key, at)
        }
        return out
    }

    private fun parseOne(o: JSONObject, key: String, at: String): Recipe {
        for (field in o.keySet().sorted()) {
            if (field !in RECIPE_FIELDS) throw IllegalArgumentException("$at has an unknown field \"$field\"")
        }
        val kind = o.opt("kind") as? String ?: throw IllegalArgumentException("$at has no kind")
        if (kind !in KINDS) throw IllegalArgumentException("$at has an unknown kind \"$kind\"")
        val owner = optName(o, "owner", at)
        val method = optName(o, "method", at)
        if (o.has("note") && o.opt("note") !is String) throw IllegalArgumentException("$at: \"note\" must be text")
        val list = o.opt("where") as? JSONArray ?: throw IllegalArgumentException("$at has no \"where\" list")
        val where = (0 until list.length()).map { parseCondition(list.opt(it), at) }

        when (kind) {
            "class", "readable" -> if (owner != null || method != null) {
                throw IllegalArgumentException("$at finds a class, so it can't have an \"owner\" or \"method\"")
            }
            "method", "field" -> {
                if (owner == null) throw IllegalArgumentException("$at needs an \"owner\" (the class key to search in)")
                if (method != null) throw IllegalArgumentException("$at is a $kind recipe, so it can't have a \"method\"")
            }
            "arg" -> {
                if (method == null) throw IllegalArgumentException("$at needs a \"method\" (a method key, or \"$CONSTRUCTOR\")")
                if (method == CONSTRUCTOR && owner == null) {
                    throw IllegalArgumentException("$at needs an \"owner\" to know whose constructor to search")
                }
            }
        }
        for (c in where) {
            val bad = c.notAllowedIn(kind)
            if (bad != null) throw IllegalArgumentException("$at: a $kind recipe can't use \"${bad.jsonName}\"")
        }
        return Recipe(key, kind, owner, method, where)
    }

    private fun optName(o: JSONObject, field: String, at: String): String? {
        if (!o.has(field)) return null
        return (o.opt(field) as? String)?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("$at: \"$field\" must be a key name")
    }
}

/** Every key a recipe reads: its owner, its method (unless `<init>`) and the keys its conditions name. */
internal fun Recipe.refs(): KeyRefs {
    val refs = KeyRefs()
    owner?.let { refs.classes += it }
    method?.takeIf { it != CONSTRUCTOR }?.let { refs.methods += it }
    for (c in where) c.addRefs(refs)
    return refs
}
