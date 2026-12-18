package com.grindrplus.core.db

/**
 * Builds the SQL text and the ordered values for the mod's writes on Grindr's bundled SQLite build, where there is
 * no ready-made insert/update/delete call to use. Pure Kotlin (no Android or Xposed types), so it is unit-testable.
 *
 * Values are bound by position (`?`), never pasted into the SQL text. A `null` always becomes [Bind.Null], so no
 * `null` text ever reaches a native call that expects a String (that crashes Grindr inside its native code).
 */
object BundledSql {
    /** One value to bind, already sorted into the native call that binds it. */
    sealed class Bind {
        data class Text(val value: String) : Bind()
        data class Integer(val value: Long) : Bind()
        data class Real(val value: Double) : Bind()

        class Blob(val value: ByteArray) : Bind() {
            override fun equals(other: Any?): Boolean = other is Blob && value.contentEquals(other.value)
            override fun hashCode(): Int = value.contentHashCode()
            override fun toString(): String = "Blob(${value.size} bytes)"
        }

        object Null : Bind() {
            override fun toString(): String = "Null"
        }
    }

    /** SQL text plus the values for its `?` marks, in order (the first value is bind position 1). */
    data class Statement(val sql: String, val binds: List<Bind>)

    /** What a column holds in a result row, from SQLite's type code. */
    enum class ColumnType(val code: Int) {
        LONG(1),
        DOUBLE(2),
        TEXT(3),
        BLOB(4),
        NULL(5);

        companion object {
            /** The type for SQLite's [code]; an unknown code is an error, never a guess. */
            fun of(code: Int): ColumnType =
                entries.firstOrNull { it.code == code }
                    ?: throw IllegalArgumentException("Unknown SQLite column type $code")
        }
    }

    /** Last row id after an insert, read on the same connection. */
    const val LAST_INSERT_ROWID = "SELECT last_insert_rowid()"

    /** Rows changed by the last update or delete, read on the same connection. */
    const val CHANGES = "SELECT changes()"

    /** Same wait Grindr itself sets on its connections. */
    const val BUSY_TIMEOUT = "PRAGMA busy_timeout=3000"

    /** Checks a table exists before a file is trusted; bind the table name as the only value. */
    const val TABLE_EXISTS = "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?"

    /** A table or column name in double quotes, with any double quote inside doubled. */
    fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""

    /** The bind for [value]: text, whole numbers (and true/false as 1/0), real numbers, bytes, or null. */
    fun bindOf(value: Any?): Bind = when (value) {
        null -> Bind.Null
        is String -> Bind.Text(value)
        is Boolean -> Bind.Integer(if (value) 1L else 0L)
        is Long -> Bind.Integer(value)
        is Int -> Bind.Integer(value.toLong())
        is Short -> Bind.Integer(value.toLong())
        is Byte -> Bind.Integer(value.toLong())
        is Double -> Bind.Real(value)
        is Float -> Bind.Real(value.toDouble())
        is ByteArray -> Bind.Blob(value)
        else -> throw IllegalArgumentException("Can't store a ${value.javaClass.simpleName} in Grindr's database")
    }

    /** Where-clause values: text, except a missing one, which binds as null. */
    fun bindsOf(args: Array<out String?>?): List<Bind> = args.orEmpty().map { bindOf(it) }

    /** Refuses a missing SQL text before it can reach a native call. */
    fun requireSql(sql: String?): String =
        requireNotNull(sql) { "No SQL to run" }.also {
            require(it.isNotBlank()) { "No SQL to run" }
        }

    /** `INSERT INTO "t" ("a","b") VALUES (?,?)` with the values in column order. */
    fun insert(table: String, values: List<Pair<String, Any?>>): Statement {
        if (values.isEmpty()) return Statement("INSERT INTO ${quote(table)} DEFAULT VALUES", emptyList())
        val columns = values.joinToString(",") { quote(it.first) }
        val marks = values.joinToString(",") { "?" }
        return Statement("INSERT INTO ${quote(table)} ($columns) VALUES ($marks)", values.map { bindOf(it.second) })
    }

    /** `UPDATE "t" SET "a" = ?, "b" = ? WHERE ...`: the new values first, then the where-clause values. */
    fun update(table: String, values: List<Pair<String, Any?>>, whereClause: String?, whereArgs: Array<out String?>?): Statement {
        require(values.isNotEmpty()) { "Nothing to update in $table" }
        val sets = values.joinToString(", ") { "${quote(it.first)} = ?" }
        val sql = "UPDATE ${quote(table)} SET $sets" + where(whereClause)
        return Statement(sql, values.map { bindOf(it.second) } + bindsOf(whereArgs))
    }

    /** `DELETE FROM "t"` plus the where clause when there is one. */
    fun delete(table: String, whereClause: String?, whereArgs: Array<out String?>?): Statement =
        Statement("DELETE FROM ${quote(table)}" + where(whereClause), bindsOf(whereArgs))

    private fun where(whereClause: String?): String =
        if (whereClause.isNullOrBlank()) "" else " WHERE $whereClause"
}
