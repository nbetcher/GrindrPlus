package com.grindrplus.tools.scanner.io

import java.nio.file.Path

data class Pin(val key: String, val value: String, val reason: String, val by: String)

/** Reads `data/<versionCode>/pins.json`. Bad content throws [IllegalArgumentException] with a plain message. */
object Pins {
    /** Returns the pins sorted by key; a null path means no pins. */
    fun load(path: Path?): List<Pin> {
        if (path == null) return emptyList()
        val root = readJson(path)
        requireSchemaOne(root, path)
        val array = root.optJSONArray("pins") ?: throw IllegalArgumentException("${path.fileName} has no \"pins\" list")
        val seen = HashSet<String>()
        val out = mutableListOf<Pin>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: throw IllegalArgumentException("${path.fileName}: pin ${i + 1} is not an object")
            val key = o.optString("key", "")
            if (key.isEmpty()) throw IllegalArgumentException("${path.fileName}: pin ${i + 1} has no key name")
            if (!seen.add(key)) throw IllegalArgumentException("${path.fileName}: key $key is pinned twice")
            out += Pin(key, o.optString("value", ""), o.optString("reason", ""), o.optString("by", ""))
        }
        return out.sortedBy { it.key }
    }
}
