package com.grindrplus.core.grindr

/** Decides which parts of the mod can run with the names known for this Grindr version. */
object HookGate {
    const val CORE = "core"

    /** True when every key [owner] (a hook name) needs is resolved. */
    fun canRun(table: NameTable, owner: String): Boolean = table.missingFor(owner).isEmpty()

    /** True when every `core` key is resolved; otherwise this Grindr version counts as unsupported. */
    fun coreReady(table: NameTable): Boolean = table.missingFor(CORE).isEmpty()
}
