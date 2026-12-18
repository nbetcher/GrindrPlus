package com.grindrplus.core

import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.database.SQLException
import android.os.Looper
import com.grindrplus.GrindrPlus
import com.grindrplus.core.db.BundledConnection
import com.grindrplus.core.db.BundledNatives
import com.grindrplus.core.db.BundledSql
import com.grindrplus.core.db.DatabaseEngine
import com.grindrplus.core.db.DatabasePlaces
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import java.io.File
import java.io.RandomAccessFile
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * Reads and writes Grindr's own databases.
 *
 * Grindr opens its files with its own copy of SQLite: requery on older versions (one user file),
 * or its own bundled SQLite build on newer ones (several files, named in the name table). Opening
 * a file with a second copy of SQLite in the same process (the Android framework's) corrupts it:
 * each copy keeps its own lock bookkeeping, and closing one can delete the `-wal` file under the
 * other. So this opens files only through Grindr's own SQLite library, never creates one, opens
 * read-only for queries, and never touches the journal mode. When it can't tell which SQLite
 * Grindr uses, or can't reach it, database access is off; it never uses the phone's own SQLite.
 *
 * On the bundled build the mod holds one connection at a time (one process-wide lock), opens only
 * the files pinned in the name table, checks the table it needs is there before first use, and
 * never runs on the main thread.
 *
 * Rows come back as column name to value: integers as [Long], reals as [Double], text as
 * [String], blobs as [ByteArray] and SQL NULL as `null`.
 */
object DatabaseHelper {
    private const val REQUERY_DATABASE = "io.requery.android.database.sqlite.SQLiteDatabase"

    /** Either of these loading means Grindr uses its own bundled SQLite build (names fixed by that library). */
    private val BUNDLED_CLASSES = listOf(
        "androidx.sqlite.driver.bundled.BundledSQLiteDriver",
        "androidx.sqlite.driver.bundled.BundledSQLiteConnectionKt",
    )

    private const val LIST_TABLES = "SELECT name FROM sqlite_master WHERE type='table' ORDER BY name;"

    /** Which of Grindr's databases a call is for. On requery versions all three are today's user file. */
    enum class Place { USER, CHATS, NOTES }

    /** One open database handle, whichever SQLite library it came from. */
    private interface Handle {
        fun query(sql: String, args: Array<String>?): Cursor
        fun insert(table: String, values: ContentValues): Long
        fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?): Int
        fun delete(table: String, whereClause: String?, whereArgs: Array<String>?): Int
        fun execSQL(sql: String)
        fun close()
    }

    /** The engine for this Grindr version, and requery's class when that is the one. */
    private class Engine(val choice: DatabaseEngine.Choice, val requery: Class<*>?)

    /** The mod's one connection at a time on the bundled build (that SQLite allows a connection on one thread only). */
    private val bundledLock = ReentrantLock()

    /** Native calls, looked up once per process (under [bundledLock]). */
    @Volatile
    private var natives: BundledNatives? = null

    /** "file/table" pairs already checked to exist, so the check runs once per process. */
    private val checkedTables: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()

    fun query(query: String, args: Array<String>? = null, place: Place = Place.USER): List<Map<String, Any?>> {
        return withDatabase(writable = false, place = place) { database -> readRows(database, query, args) }
    }

    fun insert(table: String, values: ContentValues, place: Place = Place.USER): Long =
        withDatabase(writable = true, place = place) { it.insert(table, values) }

    fun update(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<String>?,
        place: Place = Place.USER
    ): Int = withDatabase(writable = true, place = place) { it.update(table, values, whereClause, whereArgs) }

    fun delete(table: String, whereClause: String?, whereArgs: Array<String>?, place: Place = Place.USER): Int =
        withDatabase(writable = true, place = place) { it.delete(table, whereClause, whereArgs) }

    fun execute(sql: String, place: Place = Place.USER) {
        withDatabase(writable = true, place = place) { it.execSQL(sql) }
    }

    /** The profile notes table on this version: `profile_note` on requery versions, the pinned name otherwise. */
    fun notesTable(): String {
        val choice = engine().choice
        return DatabasePlaces.notesTable(choice, ::nameOrNull)
            ?: throw IllegalStateException(
                DatabaseEngine.refusal(choice) ?: "This Grindr version's notes table isn't known; notes are off"
            )
    }

    /**
     * For the Database command: table names per database file. On requery versions that is today's one user
     * file; on the bundled build only the files pinned in the name table are opened (read-only), never other
     * names from the phone's database list.
     */
    fun tablesByFile(): Map<String, List<String>> {
        val engine = engine()
        val result = LinkedHashMap<String, List<String>>()
        when (engine.choice) {
            DatabaseEngine.Choice.REQUERY -> {
                val tables = query(LIST_TABLES).map { it["name"].toString() }
                result[findDatabaseFile().name] = tables
            }
            DatabaseEngine.Choice.BUNDLED -> {
                for (file in DatabasePlaces.filesToList(engine.choice, null, ::nameOrNull)) {
                    result[file] = withBundledFile(file, writable = false, checkTable = null) { connection ->
                        readRows(BundledHandle(connection), LIST_TABLES, null).map { it["name"].toString() }
                    }
                }
            }
            DatabaseEngine.Choice.OFF_UNKNOWN_BUNDLED, DatabaseEngine.Choice.OFF_UNKNOWN ->
                throw IllegalStateException(DatabaseEngine.refusal(engine.choice) ?: DatabaseEngine.UNKNOWN_ENGINE_MESSAGE)
        }
        return result
    }

    /**
     * Runs the read-only [sql] in the file that holds [table]. On requery versions that is today's one file; on
     * the bundled build the first pinned file whose own table list has [table] (no other file is ever opened).
     */
    fun queryWhereTableIs(table: String, sql: String, args: Array<String>? = null): List<Map<String, Any?>> {
        val engine = engine()
        if (engine.choice != DatabaseEngine.Choice.BUNDLED) return query(sql, args)
        for (file in DatabasePlaces.filesToList(engine.choice, null, ::nameOrNull)) {
            val rows = withBundledFile(file, writable = false, checkTable = null) { connection ->
                if (connection.hasTable(table)) readRows(BundledHandle(connection), sql, args) else null
            }
            if (rows != null) return rows
        }
        throw IllegalStateException("No table $table in Grindr's databases")
    }

    /**
     * Runs [block] here, except on the main thread when Grindr uses its bundled SQLite build: then it runs on a
     * background thread (the mod's database calls refuse the main thread there). Requery versions: always here.
     */
    fun runAwayFromMainThread(block: () -> Unit) {
        if (isMainThread() && engine().choice != DatabaseEngine.Choice.REQUERY) {
            GrindrPlus.executeAsync { block() }
        } else {
            block()
        }
    }

    private fun readRows(database: Handle, query: String, args: Array<String>?): List<Map<String, Any?>> {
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
            return results
        } finally {
            cursor.close()
        }
    }

    private inline fun <T> withDatabase(writable: Boolean, place: Place, crossinline block: (Handle) -> T): T {
        val engine = engine()
        if (engine.choice == DatabaseEngine.Choice.BUNDLED) {
            val file = DatabasePlaces.fileName(engine.choice, place, null, ::nameOrNull)
                ?: throw IllegalStateException("This Grindr version's database file for ${place.name.lowercase()} isn't known; database access is off")
            val notes = if (place == Place.NOTES) notesTable() else ""
            return withBundledFile(file, writable, DatabasePlaces.checkTable(place, notes)) { connection ->
                block(BundledHandle(connection))
            }
        }

        val database = open(engine, writable)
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

    private fun engine(): Engine {
        val classLoader = GrindrPlus.classLoader
        val requery = loadClass(REQUERY_DATABASE, classLoader)
        // Only looked for when requery is missing, so the requery path is exactly as before.
        val bundledPresent = requery == null && BUNDLED_CLASSES.any { loadClass(it, classLoader) != null }
        val namesKnown = requery == null && bundledNamesKnown()
        val choice = DatabaseEngine.choose(
            requeryPresent = requery != null,
            bundledNamesKnown = namesKnown,
            bundledPresent = bundledPresent
        )
        return Engine(choice, requery)
    }

    /** All three native holder classes are named in this version's table. */
    private fun bundledNamesKnown(): Boolean =
        GrindrNames.has(K.DB_BUNDLED_SQLITE_DRIVER_NATIVES) &&
            GrindrNames.has(K.DB_BUNDLED_SQLITE_CONNECTION_NATIVES) &&
            GrindrNames.has(K.DB_BUNDLED_SQLITE_STATEMENT_NATIVES)

    private fun nameOrNull(key: String): String? = if (GrindrNames.has(key)) GrindrNames.name(key) else null

    private fun open(engine: Engine, writable: Boolean): Handle {
        val classLoader = GrindrPlus.classLoader
        val requery = engine.requery
        if (engine.choice == DatabaseEngine.Choice.REQUERY && requery != null) {
            val file = findDatabaseFile()
            val wal = writable && isWalFile(file)
            Logger.d("Using database: ${file.name} (Grindr's SQLite, ${if (writable) "read-write" else "read-only"})")
            return RequeryHandle.open(requery, classLoader, file, writable, wal)
        }

        // Refused before anything has touched Grindr's files.
        throw IllegalStateException(DatabaseEngine.refusal(engine.choice) ?: DatabaseEngine.UNKNOWN_BUNDLED_MESSAGE)
    }

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    /**
     * Opens the pinned [fileName] through Grindr's bundled SQLite, holding the one lock from open to close, runs
     * [block] and closes the connection. Refuses the main thread (the lock and SQLite's 3000 ms busy wait can stall
     * it for seconds). When [checkTable] is given, refuses unless that table is in the file (checked once).
     */
    private fun <T> withBundledFile(
        fileName: String,
        writable: Boolean,
        checkTable: String?,
        block: (BundledConnection) -> T
    ): T {
        if (isMainThread()) {
            throw IllegalStateException("Grindr's database can't be used from the main screen thread on this version")
        }
        require(DatabasePlaces.isPlainFileName(fileName)) { "Not a database file name: $fileName" }
        val file = GrindrPlus.context.getDatabasePath(fileName)
        if (!file.isFile) throw IllegalStateException("Grindr's database file $fileName isn't there")

        bundledLock.lock()
        try {
            val connection = try {
                BundledConnection.open(bundledNatives(), file.path, writable)
            } catch (e: LinkageError) {
                throw IllegalStateException("Couldn't reach Grindr's database engine: ${e.message}")
            }
            try {
                if (checkTable != null) checkTableOnce(connection, fileName, checkTable)
                return block(connection)
            } catch (e: LinkageError) {
                throw IllegalStateException("Couldn't reach Grindr's database engine: ${e.message}")
            } finally {
                try {
                    connection.close()
                } catch (t: Throwable) {
                    Logger.w("Failed to close Grindr's database: ${t.message}")
                }
            }
        } finally {
            bundledLock.unlock()
        }
    }

    private fun checkTableOnce(connection: BundledConnection, fileName: String, table: String) {
        val key = "$fileName/$table"
        if (key in checkedTables) return
        if (!connection.hasTable(table)) {
            throw IllegalStateException("Grindr's $table table isn't in $fileName, where this version's names say it is")
        }
        checkedTables.add(key)
    }

    /**
     * The bundled build's native calls, found once. Checks Grindr's library is loaded (asking Grindr's own loader
     * class to load it if needed, never loading it from the mod) and refuses a build without thread safety.
     */
    private fun bundledNatives(): BundledNatives {
        natives?.let { return it }
        val loader = GrindrPlus.classLoader
        val found = try {
            BundledNatives.load(
                loader,
                GrindrNames.name(K.DB_BUNDLED_SQLITE_DRIVER_NATIVES),
                GrindrNames.name(K.DB_BUNDLED_SQLITE_CONNECTION_NATIVES),
                GrindrNames.name(K.DB_BUNDLED_SQLITE_STATEMENT_NATIVES)
            )
        } catch (e: ReflectiveOperationException) {
            throw IllegalStateException("Grindr's database engine has changed; database access is off (${e.message})")
        }
        val mode = try {
            found.threadSafeMode()
        } catch (_: UnsatisfiedLinkError) {
            val loaderClass = nameOrNull(K.DB_BUNDLED_SQLITE_LIBRARY_LOADER)
                ?: throw IllegalStateException("Grindr's database engine isn't started yet")
            try {
                // Grindr's own start-up code for its SQLite library, in Grindr's class loader.
                Class.forName(loaderClass, true, loader)
                found.threadSafeMode()
            } catch (_: Throwable) {
                throw IllegalStateException("Grindr's database engine isn't started yet")
            }
        }
        if (mode == 0) {
            throw IllegalStateException("Grindr's SQLite build isn't safe to share between threads; database access is off")
        }
        natives = found
        return found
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

    /**
     * Grindr's bundled SQLite build, through one [BundledConnection]. Writes are built as SQL with bound values;
     * results go into a [MatrixCursor] so [readRows] reads them like any other cursor.
     */
    private class BundledHandle(private val connection: BundledConnection) : Handle {
        override fun query(sql: String, args: Array<String>?): Cursor {
            val rows = connection.query(sql, BundledSql.bindsOf(args))
            return MatrixCursor(rows.columns, rows.rows.size).apply {
                rows.rows.forEach { addRow(it) }
            }
        }

        /** Like Android's insert: an SQLite error is logged and gives -1 (so a duplicate block is not a crash). */
        override fun insert(table: String, values: ContentValues): Long =
            try {
                val statement = BundledSql.insert(table, pairs(values))
                connection.execute(statement.sql, statement.binds)
                connection.longResult(BundledSql.LAST_INSERT_ROWID)
            } catch (e: SQLException) {
                Logger.e("Error inserting into $table: ${e.message}")
                -1L
            }

        override fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?): Int {
            val statement = BundledSql.update(table, pairs(values), whereClause, whereArgs)
            connection.execute(statement.sql, statement.binds)
            return connection.longResult(BundledSql.CHANGES).toInt()
        }

        override fun delete(table: String, whereClause: String?, whereArgs: Array<String>?): Int {
            val statement = BundledSql.delete(table, whereClause, whereArgs)
            connection.execute(statement.sql, statement.binds)
            return connection.longResult(BundledSql.CHANGES).toInt()
        }

        override fun execSQL(sql: String) {
            connection.execute(sql)
        }

        override fun close() {
            connection.close()
        }

        private fun pairs(values: ContentValues): List<Pair<String, Any?>> =
            values.keySet().sorted().map { it to values.get(it) }
    }
}
