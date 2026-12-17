package com.grindrplus.core

import android.content.ContentValues
import android.database.Cursor
import com.grindrplus.GrindrPlus
import java.io.File
import java.io.RandomAccessFile
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import android.database.sqlite.SQLiteDatabase as FrameworkDatabase

/**
 * Reads and writes Grindr's own user database.
 *
 * Grindr opens that file with its own bundled copy of SQLite (requery). Opening it with a
 * second copy of SQLite in the same process (the Android framework's) corrupts it: each copy
 * keeps its own lock bookkeeping, and closing one can delete the `-wal` file under the other.
 * So this opens the file through Grindr's own SQLite library when it has one, never creates
 * it, opens read-only for queries, and never touches the journal mode.
 *
 * Rows come back as column name to value: integers as [Long], reals as [Double], text as
 * [String], blobs as [ByteArray] and SQL NULL as `null`.
 */
object DatabaseHelper {
    private const val REQUERY_DATABASE = "io.requery.android.database.sqlite.SQLiteDatabase"
    private const val BUNDLED_DRIVER = "androidx.sqlite.driver.bundled.BundledSQLiteDriver"

    /** One open database handle, whichever SQLite library it came from. */
    private interface Handle {
        fun query(sql: String, args: Array<String>?): Cursor
        fun insert(table: String, values: ContentValues): Long
        fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?): Int
        fun delete(table: String, whereClause: String?, whereArgs: Array<String>?): Int
        fun execSQL(sql: String)
        fun close()
    }

    fun query(query: String, args: Array<String>? = null): List<Map<String, Any?>> {
        return withDatabase(writable = false) { database ->
            val cursor = database.query(query, args)
            try {
                val results = mutableListOf<Map<String, Any?>>()
                val columns = cursor.columnNames
                while (cursor.moveToNext()) {
                    val row = LinkedHashMap<String, Any?>(columns.size)
                    columns.forEachIndexed { index, column ->
                        row[column] = when (cursor.getType(index)) {
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                            Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                            Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(index)
                            else -> null
                        }
                    }
                    results.add(row)
                }
                results
            } finally {
                cursor.close()
            }
        }
    }

    fun insert(table: String, values: ContentValues): Long =
        withDatabase(writable = true) { it.insert(table, values) }

    fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?): Int =
        withDatabase(writable = true) { it.update(table, values, whereClause, whereArgs) }

    fun delete(table: String, whereClause: String?, whereArgs: Array<String>?): Int =
        withDatabase(writable = true) { it.delete(table, whereClause, whereArgs) }

    fun execute(sql: String) {
        withDatabase(writable = true) { it.execSQL(sql) }
    }

    private inline fun <T> withDatabase(writable: Boolean, block: (Handle) -> T): T {
        val database = open(writable)
        try {
            return block(database)
        } finally {
            try {
                database.close()
            } catch (t: Throwable) {
                Logger.w("Failed to close Grindr's database: ${t.message}")
            }
        }
    }

    private fun open(writable: Boolean): Handle {
        val file = findDatabaseFile()
        val wal = writable && isWalFile(file)
        val classLoader = GrindrPlus.classLoader

        val requery = loadClass(REQUERY_DATABASE, classLoader)
        if (requery != null) {
            Logger.d("Using database: ${file.name} (Grindr's SQLite, ${if (writable) "read-write" else "read-only"})")
            return RequeryHandle.open(requery, classLoader, file, writable, wal)
        }

        if (loadClass(BUNDLED_DRIVER, classLoader) != null) {
            throw IllegalStateException(
                "This Grindr version uses its own SQLite build that the mod can't open safely; " +
                    "database access is turned off"
            )
        }

        Logger.d("Using database: ${file.name} (system SQLite, ${if (writable) "read-write" else "read-only"})")
        return FrameworkHandle.open(file, writable, wal)
    }

    /** The most recently changed `grindr_user*.db` file. Never creates one. */
    private fun findDatabaseFile(): File {
        val context = GrindrPlus.context
        val databases = context.databaseList()
        val candidates = databases
            .filter { it.startsWith("grindr_user") && it.endsWith(".db") }
            .map { context.getDatabasePath(it) }
            .filter { it.isFile }

        return candidates.maxByOrNull { lastChange(it) }
            ?: throw IllegalStateException("No Grindr user database found!").also {
                Logger.apply {
                    e(it.message!!)
                    writeRaw("Available databases:\n" +
                            "${databases.joinToString("\n") { "  $it" }}\n")
                }
            }
    }

    /** Writes land in the `-wal` file first, so count its time too. */
    private fun lastChange(file: File): Long =
        maxOf(file.lastModified(), File(file.path + "-wal").lastModified())

    /** Bytes 18 and 19 of an SQLite file header are both 2 when the file is in WAL mode. */
    private fun isWalFile(file: File): Boolean {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 20) return false
                raf.seek(18)
                val write = raf.read()
                val read = raf.read()
                isWalHeader(write, read)
            }
        } catch (t: Throwable) {
            Logger.w("Couldn't read database header: ${t.message}")
            false
        }
    }

    internal fun isWalHeader(writeVersion: Int, readVersion: Int): Boolean =
        writeVersion == 2 && readVersion == 2

    private fun loadClass(name: String, classLoader: ClassLoader): Class<*>? =
        try {
            Class.forName(name, false, classLoader)
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: LinkageError) {
            null
        }

    /** Calls [method], unwrapping the reflection wrapper so callers see the real error. */
    private fun invoke(method: Method, target: Any?, vararg args: Any?): Any? =
        try {
            method.invoke(target, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }

    /**
     * Finds a public method called [name] that accepts [args] (a `null` arg matches any
     * object parameter). Tries the classes' own overloads in declaration order.
     */
    private fun findMethod(type: Class<*>, name: String, args: Array<out Any?>): Method? =
        type.methods.firstOrNull { method ->
            method.name == name &&
                !Modifier.isStatic(method.modifiers) &&
                method.parameterTypes.size == args.size &&
                method.parameterTypes.indices.all { i -> accepts(method.parameterTypes[i], args[i]) }
        }

    private fun accepts(type: Class<*>, value: Any?): Boolean = when {
        value == null -> !type.isPrimitive
        type == Int::class.javaPrimitiveType -> value is Int
        type == Long::class.javaPrimitiveType -> value is Long
        type == Boolean::class.javaPrimitiveType -> value is Boolean
        type.isPrimitive -> false
        else -> type.isInstance(value)
    }

    /** Grindr's own bundled SQLite (requery), used by reflection through Grindr's class loader. */
    private class RequeryHandle(private val database: Any) : Handle {
        private val type = database.javaClass

        private fun call(name: String, vararg args: Any?): Any? {
            val method = findMethod(type, name, args)
                ?: throw NoSuchMethodException("$REQUERY_DATABASE.$name(${args.size} args)")
            return invoke(method, database, *args)
        }

        /** Calls the first of [variants] (argument lists for method [name]) that exists. */
        private fun callFirst(name: String, vararg variants: Array<Any?>): Any? {
            for (args in variants) {
                val method = findMethod(type, name, args) ?: continue
                return invoke(method, database, *args)
            }
            throw NoSuchMethodException("$REQUERY_DATABASE.$name")
        }

        override fun query(sql: String, args: Array<String>?): Cursor =
            call("rawQuery", sql, args) as Cursor

        override fun insert(table: String, values: ContentValues): Long =
            (callFirst(
                "insert",
                arrayOf<Any?>(table, null, values),
                arrayOf<Any?>(table, CONFLICT_NONE, values)
            ) as Number).toLong()

        override fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?): Int =
            (callFirst(
                "update",
                arrayOf<Any?>(table, values, whereClause, whereArgs),
                arrayOf<Any?>(table, CONFLICT_NONE, values, whereClause, whereArgs)
            ) as Number).toInt()

        override fun delete(table: String, whereClause: String?, whereArgs: Array<String>?): Int =
            (call("delete", table, whereClause, whereArgs) as Number).toInt()

        override fun execSQL(sql: String) {
            call("execSQL", sql)
        }

        override fun close() {
            call("close")
        }

        companion object {
            private const val CONFLICT_NONE = 0

            fun open(type: Class<*>, classLoader: ClassLoader, file: File, writable: Boolean, wal: Boolean): Handle {
                val readOnly = constant(type, "OPEN_READONLY")
                val readWrite = constant(type, "OPEN_READWRITE")
                val walFlag = constant(type, "ENABLE_WRITE_AHEAD_LOGGING")
                val noCollators = optionalConstant(type, "NO_LOCALIZED_COLLATORS")

                var flags = (if (writable) readWrite else readOnly) or noCollators
                if (writable && wal) flags = flags or walFlag

                val opens = type.methods.filter {
                    it.name == "openDatabase" && Modifier.isStatic(it.modifiers) &&
                        it.parameterTypes.firstOrNull() == String::class.java &&
                        it.parameterTypes.getOrNull(2) == Int::class.javaPrimitiveType
                }

                // Prefer the overload that takes an error handler: the default handler deletes
                // the database file when it thinks it is damaged.
                val withHandler = opens.firstOrNull { it.parameterTypes.size == 4 }
                val handler = withHandler?.let { quietErrorHandler(it.parameterTypes[3], classLoader) }
                val database = if (withHandler != null && handler != null) {
                    invoke(withHandler, null, file.path, null, flags, handler)
                } else {
                    val plain = opens.firstOrNull { it.parameterTypes.size == 3 }
                        ?: throw NoSuchMethodException("$REQUERY_DATABASE.openDatabase")
                    invoke(plain, null, file.path, null, flags)
                } ?: throw IllegalStateException("Grindr's SQLite returned no database")

                return RequeryHandle(database)
            }

            private fun constant(type: Class<*>, name: String): Int =
                (type.getField(name).get(null) as Number).toInt()

            private fun optionalConstant(type: Class<*>, name: String): Int =
                try {
                    constant(type, name)
                } catch (_: Throwable) {
                    0
                }

            /** An error handler that only logs, so a bad read never deletes Grindr's file. */
            private fun quietErrorHandler(handlerType: Class<*>, classLoader: ClassLoader): Any? {
                if (!handlerType.isInterface) return null
                val loader = handlerType.classLoader ?: classLoader
                return Proxy.newProxyInstance(loader, arrayOf(handlerType)) { proxy, method, args ->
                    when (method.name) {
                        "equals" -> proxy === args?.getOrNull(0)
                        "hashCode" -> System.identityHashCode(proxy)
                        "toString" -> "GrindrPlusQuietErrorHandler"
                        else -> {
                            Logger.e("Grindr's database reported damage; leaving the file alone")
                            null
                        }
                    }
                }
            }
        }
    }

    /** The Android framework's SQLite: used only when Grindr has no SQLite of its own. */
    private class FrameworkHandle(private val database: FrameworkDatabase) : Handle {
        override fun query(sql: String, args: Array<String>?): Cursor = database.rawQuery(sql, args)

        override fun insert(table: String, values: ContentValues): Long = database.insert(table, null, values)

        override fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?): Int =
            database.update(table, values, whereClause, whereArgs)

        override fun delete(table: String, whereClause: String?, whereArgs: Array<String>?): Int =
            database.delete(table, whereClause, whereArgs)

        override fun execSQL(sql: String) = database.execSQL(sql)

        override fun close() = database.close()

        companion object {
            fun open(file: File, writable: Boolean, wal: Boolean): Handle {
                var flags = (if (writable) FrameworkDatabase.OPEN_READWRITE else FrameworkDatabase.OPEN_READONLY) or
                    FrameworkDatabase.NO_LOCALIZED_COLLATORS
                if (writable && wal) flags = flags or FrameworkDatabase.ENABLE_WRITE_AHEAD_LOGGING
                val database = FrameworkDatabase.openDatabase(file.path, null, flags) {
                    Logger.e("Grindr's database reported damage; leaving the file alone")
                }
                return FrameworkHandle(database)
            }
        }
    }
}
