package com.grindrplus.core.db

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * The native calls of Grindr's own bundled SQLite build, looked up by exact name and parameter types on the three
 * holder classes Grindr's class loader gives (their names are fixed by Grindr's native library, and come from the
 * name table). Going through Grindr's loaded library means the mod and Grindr share one SQLite copy and one set of
 * file locks: the mod never becomes a second SQLite copy on Grindr's files.
 *
 * Only the `native...` methods are used, never the short wrappers next to them (their names change every build).
 * A missing or changed method fails the lookup, which turns database access off instead of guessing.
 */
class BundledNatives private constructor(driver: Class<*>, connection: Class<*>, statement: Class<*>) {
    private val long = java.lang.Long.TYPE
    private val int = Integer.TYPE
    private val double = java.lang.Double.TYPE
    private val string = String::class.java
    private val bytes = ByteArray::class.java

    private val openNative = find(driver, "nativeOpen", string, int)
    private val threadSafeModeNative = find(driver, "nativeThreadSafeMode")
    private val prepareNative = find(connection, "nativePrepare", long, string)
    private val closeConnectionNative = find(connection, "nativeClose", long)
    private val stepNative = find(statement, "nativeStep", long)
    private val columnCountNative = find(statement, "nativeGetColumnCount", long)
    private val columnNameNative = find(statement, "nativeGetColumnName", long, int)
    private val columnTypeNative = find(statement, "nativeGetColumnType", long, int)
    private val getLongNative = find(statement, "nativeGetLong", long, int)
    private val getDoubleNative = find(statement, "nativeGetDouble", long, int)
    private val getTextNative = find(statement, "nativeGetText", long, int)
    private val getBlobNative = find(statement, "nativeGetBlob", long, int)
    private val bindTextNative = find(statement, "nativeBindText", long, int, string)
    private val bindLongNative = find(statement, "nativeBindLong", long, int, long)
    private val bindDoubleNative = find(statement, "nativeBindDouble", long, int, double)
    private val bindBlobNative = find(statement, "nativeBindBlob", long, int, bytes)
    private val bindNullNative = find(statement, "nativeBindNull", long, int)
    private val closeStatementNative = find(statement, "nativeClose", long)

    fun threadSafeMode(): Int = (call(threadSafeModeNative) as Number).toInt()

    /** Opens [path] with [flags] (read-only 0x1 or read-write 0x2; never create). */
    fun open(path: String, flags: Int): Long = (call(openNative, path, flags) as Number).toLong()

    fun prepare(db: Long, sql: String): Long = (call(prepareNative, db, sql) as Number).toLong()
    fun closeConnection(db: Long) { call(closeConnectionNative, db) }
    fun step(stmt: Long): Boolean = call(stepNative, stmt) as Boolean
    fun columnCount(stmt: Long): Int = (call(columnCountNative, stmt) as Number).toInt()
    fun columnName(stmt: Long, index: Int): String? = call(columnNameNative, stmt, index) as String?
    fun columnType(stmt: Long, index: Int): Int = (call(columnTypeNative, stmt, index) as Number).toInt()
    fun getLong(stmt: Long, index: Int): Long = (call(getLongNative, stmt, index) as Number).toLong()
    fun getDouble(stmt: Long, index: Int): Double = (call(getDoubleNative, stmt, index) as Number).toDouble()
    fun getText(stmt: Long, index: Int): String? = call(getTextNative, stmt, index) as String?
    fun getBlob(stmt: Long, index: Int): ByteArray? = call(getBlobNative, stmt, index) as ByteArray?
    fun closeStatement(stmt: Long) { call(closeStatementNative, stmt) }

    /** Binds [bind] at 1-based [position]. A null is always bound with the null call, never as text. */
    fun bind(stmt: Long, position: Int, bind: BundledSql.Bind) {
        when (bind) {
            is BundledSql.Bind.Text -> call(bindTextNative, stmt, position, bind.value)
            is BundledSql.Bind.Integer -> call(bindLongNative, stmt, position, bind.value)
            is BundledSql.Bind.Real -> call(bindDoubleNative, stmt, position, bind.value)
            is BundledSql.Bind.Blob -> call(bindBlobNative, stmt, position, bind.value)
            BundledSql.Bind.Null -> call(bindNullNative, stmt, position)
        }
    }

    companion object {
        /** Loads the three holder classes from [loader] without running their start-up code, and finds the natives. */
        fun load(loader: ClassLoader, driverClass: String, connectionClass: String, statementClass: String): BundledNatives =
            BundledNatives(
                Class.forName(driverClass, false, loader),
                Class.forName(connectionClass, false, loader),
                Class.forName(statementClass, false, loader)
            )

        private fun find(type: Class<*>, name: String, vararg params: Class<*>): Method =
            type.getDeclaredMethod(name, *params).apply { isAccessible = true }

        /** Calls a static native, unwrapping the reflection wrapper so callers see SQLite's own error. */
        private fun call(method: Method, vararg args: Any?): Any? =
            try {
                method.invoke(null, *args)
            } catch (e: InvocationTargetException) {
                throw e.targetException ?: e
            }
    }
}

/**
 * One short-lived connection to one of Grindr's database files through [BundledNatives]. Not thread-safe: the
 * caller holds the one process-wide lock from open to close, so the connection is used by one thread only.
 *
 * Every statement is closed in `finally`; [close] zeroes the pointer before closing, and every call checks it, so a
 * closed pointer is never handed to native code (that would crash Grindr).
 */
class BundledConnection private constructor(private val natives: BundledNatives, pointer: Long) {
    private var db: Long = pointer

    /** Column names and rows of a query; values are Long, Double, String, ByteArray or null. */
    class Rows(val columns: Array<String>, val rows: List<Array<Any?>>)

    /** Runs a query and reads every row into memory. */
    fun query(sql: String?, binds: List<BundledSql.Bind>): Rows = withStatement(sql, binds) { stmt ->
        val count = natives.columnCount(stmt)
        val columns = Array(count) { natives.columnName(stmt, it) ?: "column${it + 1}" }
        val rows = ArrayList<Array<Any?>>()
        while (natives.step(stmt)) {
            rows.add(Array(count) { read(stmt, it) })
        }
        Rows(columns, rows)
    }

    /** Runs a statement to the end (no rows wanted). */
    fun execute(sql: String?, binds: List<BundledSql.Bind> = emptyList()) {
        withStatement(sql, binds) { stmt ->
            while (natives.step(stmt)) {
                // read and drop any rows
            }
        }
    }

    /** The first column of the first row of a one-number query such as [BundledSql.CHANGES]. */
    fun longResult(sql: String): Long = withStatement(sql, emptyList()) { stmt ->
        if (natives.step(stmt)) natives.getLong(stmt, 0) else 0L
    }

    /** True when [table] exists in this file. */
    fun hasTable(table: String): Boolean =
        query(BundledSql.TABLE_EXISTS, listOf(BundledSql.Bind.Text(table))).rows.isNotEmpty()

    fun close() {
        val pointer = db
        if (pointer == 0L) return
        db = 0L
        natives.closeConnection(pointer)
    }

    private fun read(stmt: Long, index: Int): Any? = when (BundledSql.ColumnType.of(natives.columnType(stmt, index))) {
        BundledSql.ColumnType.LONG -> natives.getLong(stmt, index)
        BundledSql.ColumnType.DOUBLE -> natives.getDouble(stmt, index)
        BundledSql.ColumnType.TEXT -> natives.getText(stmt, index)
        BundledSql.ColumnType.BLOB -> natives.getBlob(stmt, index)
        BundledSql.ColumnType.NULL -> null
    }

    private inline fun <T> withStatement(sql: String?, binds: List<BundledSql.Bind>, block: (Long) -> T): T {
        val text = BundledSql.requireSql(sql)
        val pointer = db
        check(pointer != 0L) { "Grindr's database connection is already closed" }
        val stmt = natives.prepare(pointer, text)
        check(stmt != 0L) { "Grindr's SQLite couldn't prepare the statement" }
        try {
            binds.forEachIndexed { i, bind -> natives.bind(stmt, i + 1, bind) }
            return block(stmt)
        } finally {
            natives.closeStatement(stmt)
        }
    }

    companion object {
        const val OPEN_READONLY = 0x1
        const val OPEN_READWRITE = 0x2

        /**
         * Opens [path] read-only or read-write (never create; the file must already exist), then sets the same
         * 3000 ms busy wait Grindr uses. Never changes the journal mode, never checkpoints.
         */
        fun open(natives: BundledNatives, path: String, writable: Boolean): BundledConnection {
            val pointer = natives.open(path, if (writable) OPEN_READWRITE else OPEN_READONLY)
            check(pointer != 0L) { "Grindr's SQLite couldn't open the database" }
            val connection = BundledConnection(natives, pointer)
            try {
                connection.execute(BundledSql.BUSY_TIMEOUT)
            } catch (t: Throwable) {
                try {
                    connection.close()
                } catch (_: Throwable) {
                }
                throw t
            }
            return connection
        }
    }
}
