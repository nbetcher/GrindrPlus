package com.grindrplus.core.grindr

/** Thrown when the running Grindr version has no usable name for [key]. */
class MissingGrindrName(val key: String) : IllegalStateException("No Grindr name for $key on this version")

/** The name table for the running Grindr version, installed once at launch before any hook starts. */
object GrindrNames {
    @Volatile
    var table: NameTable? = null
        private set

    fun install(table: NameTable) {
        this.table = table
    }

    /** The Grindr name for [key]. Throws [MissingGrindrName] when there is no table or the key is not resolved. */
    fun name(key: String): String {
        val current = table ?: throw MissingGrindrName(key)
        val entry = current.entries[key]
        if (entry == null || entry.status != NameTable.STATUS_RESOLVED) throw MissingGrindrName(key)
        return entry.value
    }

    /** A parameter position stored as a decimal string. Throws [MissingGrindrName] like [name]. */
    fun arg(key: String): Int = name(key).toIntOrNull() ?: throw MissingGrindrName(key)

    fun has(key: String): Boolean = table?.isResolved(key) == true
}
