package com.grindrplus.tools.common

/**
 * Writes JSON the same way every time: keys sorted, 2-space indent, `\n` line ends,
 * trailing newline. Accepts Map<String, *>, List<*>, String, Number, Boolean and null.
 */
object CanonicalJson {
    fun write(value: Any?): String = StringBuilder().also { append(it, value, 0); it.append('\n') }.toString()

    private fun append(sb: StringBuilder, value: Any?, indent: Int) {
        when (value) {
            null -> sb.append("null")
            is String -> appendString(sb, value)
            is Boolean -> sb.append(value)
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Number -> {
                val d = value.toDouble()
                require(d.isFinite()) { "JSON can't hold $value" }
                sb.append(if (d == Math.floor(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString())
            }
            is Map<*, *> -> {
                if (value.isEmpty()) { sb.append("{}"); return }
                val keys = value.keys.map { it as? String ?: error("JSON keys must be strings") }.sorted()
                sb.append("{\n")
                keys.forEachIndexed { i, key ->
                    pad(sb, indent + 1); appendString(sb, key); sb.append(": ")
                    append(sb, value[key], indent + 1)
                    sb.append(if (i < keys.size - 1) ",\n" else "\n")
                }
                pad(sb, indent); sb.append('}')
            }
            is List<*> -> {
                if (value.isEmpty()) { sb.append("[]"); return }
                sb.append("[\n")
                value.forEachIndexed { i, item ->
                    pad(sb, indent + 1); append(sb, item, indent + 1)
                    sb.append(if (i < value.size - 1) ",\n" else "\n")
                }
                pad(sb, indent); sb.append(']')
            }
            else -> error("JSON can't hold ${value::class.java.name}")
        }
    }

    private fun pad(sb: StringBuilder, indent: Int) { repeat(indent) { sb.append("  ") } }

    private fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }
}
