package com.grindrplus.core.db

import com.grindrplus.core.db.BundledSql.Bind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BundledSqlTest {
    @Before
    fun reset() {
        FakeSqlite.reset()
    }

    @Test
    fun insertSqlAndBindOrder() {
        val statement = BundledSql.insert(
            "blocks",
            listOf("profileId" to "123", "order_" to 7L, "score" to 1.5, "photo" to byteArrayOf(1, 2), "note" to null)
        )
        assertEquals(
            "INSERT INTO \"blocks\" (\"profileId\",\"order_\",\"score\",\"photo\",\"note\") VALUES (?,?,?,?,?)",
            statement.sql
        )
        assertEquals(
            listOf(Bind.Text("123"), Bind.Integer(7L), Bind.Real(1.5), Bind.Blob(byteArrayOf(1, 2)), Bind.Null),
            statement.binds
        )
        // nothing to insert: SQLite's own form, no binds
        assertEquals(BundledSql.Statement("INSERT INTO \"t\" DEFAULT VALUES", emptyList()), BundledSql.insert("t", emptyList()))
    }

    @Test
    fun updateBindsValuesThenWhereArgs() {
        val statement = BundledSql.update(
            "profile_note_v2",
            listOf("note" to "hi", "phone_number" to "555"),
            "profile_id = ? AND note <> ?",
            arrayOf("42", "old")
        )
        assertEquals(
            "UPDATE \"profile_note_v2\" SET \"note\" = ?, \"phone_number\" = ? WHERE profile_id = ? AND note <> ?",
            statement.sql
        )
        assertEquals(listOf(Bind.Text("hi"), Bind.Text("555"), Bind.Text("42"), Bind.Text("old")), statement.binds)

        val noWhere = BundledSql.update("t", listOf("a" to 1), null, null)
        assertEquals("UPDATE \"t\" SET \"a\" = ?", noWhere.sql)
        assertEquals(listOf(Bind.Integer(1L)), noWhere.binds)

        assertThrows(IllegalArgumentException::class.java) { BundledSql.update("t", emptyList(), null, null) }
    }

    @Test
    fun deleteWithoutWhere() {
        assertEquals(BundledSql.Statement("DELETE FROM \"blocks\"", emptyList()), BundledSql.delete("blocks", null, null))
        assertEquals(BundledSql.Statement("DELETE FROM \"blocks\"", emptyList()), BundledSql.delete("blocks", "  ", emptyArray()))

        val withWhere = BundledSql.delete("blocks", "profileId = ?", arrayOf("9"))
        assertEquals("DELETE FROM \"blocks\" WHERE profileId = ?", withWhere.sql)
        assertEquals(listOf(Bind.Text("9")), withWhere.binds)
    }

    @Test
    fun quotesIdentifiers() {
        assertEquals("\"blocks\"", BundledSql.quote("blocks"))
        assertEquals("\"we\"\"ird\"", BundledSql.quote("we\"ird"))
        assertEquals("\"a; DROP TABLE x\"", BundledSql.quote("a; DROP TABLE x"))
        val statement = BundledSql.insert("t\"x", listOf("c\"y" to 1))
        assertEquals("INSERT INTO \"t\"\"x\" (\"c\"\"y\") VALUES (?)", statement.sql)
    }

    @Test
    fun booleanBindsAsLong() {
        assertEquals(Bind.Integer(1L), BundledSql.bindOf(true))
        assertEquals(Bind.Integer(0L), BundledSql.bindOf(false))
        assertEquals(Bind.Integer(5L), BundledSql.bindOf(5))
        assertEquals(Bind.Integer(5L), BundledSql.bindOf(5.toShort()))
        assertEquals(Bind.Integer(5L), BundledSql.bindOf(5.toByte()))
        assertEquals(Bind.Real(2.5), BundledSql.bindOf(2.5f))
        assertThrows(IllegalArgumentException::class.java) { BundledSql.bindOf(Any()) }

        // through the native calls: a Boolean goes to the long binder, never text
        val connection = openFake()
        connection.execute("INSERT INTO t (a) VALUES (?)", listOf(BundledSql.bindOf(true)))
        assertTrue(FakeSqlite.log.contains("bindLong 1 1"))
        assertFalse(FakeSqlite.log.any { it.startsWith("bindText") })
    }

    @Test
    fun columnTypesMapToReaders() {
        assertEquals(BundledSql.ColumnType.LONG, BundledSql.ColumnType.of(1))
        assertEquals(BundledSql.ColumnType.DOUBLE, BundledSql.ColumnType.of(2))
        assertEquals(BundledSql.ColumnType.TEXT, BundledSql.ColumnType.of(3))
        assertEquals(BundledSql.ColumnType.BLOB, BundledSql.ColumnType.of(4))
        assertEquals(BundledSql.ColumnType.NULL, BundledSql.ColumnType.of(5))
        assertThrows(IllegalArgumentException::class.java) { BundledSql.ColumnType.of(9) }

        FakeSqlite.results["SELECT * FROM t"] =
            listOf("n", "r", "s", "b", "z") to listOf(listOf<Any?>(3L, 0.5, "x", byteArrayOf(4), null))
        val rows = openFake().query("SELECT * FROM t", emptyList())

        assertArrayEquals(arrayOf("n", "r", "s", "b", "z"), rows.columns)
        assertEquals(1, rows.rows.size)
        val row = rows.rows[0]
        assertEquals(3L, row[0])
        assertEquals(0.5, row[1])
        assertEquals("x", row[2])
        assertArrayEquals(byteArrayOf(4), row[3] as ByteArray)
        assertNull(row[4])
        // each column read with the reader for its type, and the null column with none
        assertTrue(FakeSqlite.log.containsAll(listOf("getLong 0", "getDouble 1", "getText 2", "getBlob 3")))
        assertFalse(FakeSqlite.log.any { it.endsWith(" 4") && it.startsWith("get") })
        // the statement is closed after reading
        assertEquals("closeStatement", FakeSqlite.log.last())
    }

    @Test
    fun nullStringNeverReachesNative() {
        assertEquals(Bind.Null, BundledSql.bindOf(null))
        assertEquals(listOf(Bind.Text("a"), Bind.Null), BundledSql.bindsOf(arrayOf("a", null)))
        assertThrows(IllegalArgumentException::class.java) { BundledSql.requireSql(null) }
        assertThrows(IllegalArgumentException::class.java) { BundledSql.requireSql("  ") }

        val connection = openFake()
        val statement = BundledSql.insert("profile_note_v2", listOf("profile_id" to "1", "note" to null))
        connection.execute(statement.sql, statement.binds)
        assertTrue(FakeSqlite.log.contains("bindText 1 1"))
        assertTrue(FakeSqlite.log.contains("bindNull 2"))
        assertFalse(FakeSqlite.nullTextSeen)

        // a missing SQL text is refused before anything is prepared
        val prepared = FakeSqlite.log.count { it.startsWith("prepare") }
        assertThrows(IllegalArgumentException::class.java) { connection.query(null, emptyList()) }
        assertEquals(prepared, FakeSqlite.log.count { it.startsWith("prepare") })
        assertFalse(FakeSqlite.nullTextSeen)

        // a closed connection never hands its pointer to native code again
        connection.close()
        connection.close()
        assertEquals(1, FakeSqlite.log.count { it.startsWith("closeConnection") })
        assertThrows(IllegalStateException::class.java) { connection.execute("SELECT 1") }
    }

    @Test
    fun opensWithoutCreateAndSetsBusyWait() {
        openFake(writable = false)
        assertEquals("open /data/x.db 1", FakeSqlite.log.first())
        assertTrue(FakeSqlite.log.contains("prepare ${BundledSql.BUSY_TIMEOUT}"))
        FakeSqlite.reset()
        openFake(writable = true)
        assertEquals("open /data/x.db 2", FakeSqlite.log.first())
    }

    private fun openFake(writable: Boolean = true): BundledConnection {
        val natives = BundledNatives.load(
            javaClass.classLoader!!,
            FakeDriver::class.java.name,
            FakeConnection::class.java.name,
            FakeStatement::class.java.name
        )
        assertEquals(2, natives.threadSafeMode())
        return BundledConnection.open(natives, "/data/x.db", writable)
    }

    /** A scripted stand-in for Grindr's native SQLite calls; records every call. */
    object FakeSqlite {
        val log = mutableListOf<String>()
        val results = mutableMapOf<String, Pair<List<String>, List<List<Any?>>>>()
        var nullTextSeen = false
        var columns: List<String> = emptyList()
        var rows: List<List<Any?>> = emptyList()
        var cursor = -1

        fun reset() {
            log.clear()
            results.clear()
            nullTextSeen = false
            columns = emptyList()
            rows = emptyList()
            cursor = -1
        }

        fun value(index: Int): Any? = rows[cursor][index]
    }

    object FakeDriver {
        @JvmStatic
        fun nativeOpen(path: String?, flags: Int): Long {
            if (path == null) FakeSqlite.nullTextSeen = true
            FakeSqlite.log.add("open $path $flags")
            return 7L
        }

        @JvmStatic
        fun nativeThreadSafeMode(): Int = 2
    }

    object FakeConnection {
        @JvmStatic
        fun nativePrepare(db: Long, sql: String?): Long {
            if (sql == null) FakeSqlite.nullTextSeen = true
            FakeSqlite.log.add("prepare $sql")
            val result = FakeSqlite.results[sql]
            FakeSqlite.columns = result?.first ?: emptyList()
            FakeSqlite.rows = result?.second ?: emptyList()
            FakeSqlite.cursor = -1
            return 11L
        }

        @JvmStatic
        fun nativeClose(db: Long) {
            FakeSqlite.log.add("closeConnection $db")
        }
    }

    object FakeStatement {
        @JvmStatic
        fun nativeStep(stmt: Long): Boolean {
            FakeSqlite.cursor++
            return FakeSqlite.cursor < FakeSqlite.rows.size
        }

        @JvmStatic
        fun nativeGetColumnCount(stmt: Long): Int = FakeSqlite.columns.size

        @JvmStatic
        fun nativeGetColumnName(stmt: Long, index: Int): String = FakeSqlite.columns[index]

        @JvmStatic
        fun nativeGetColumnType(stmt: Long, index: Int): Int = when (FakeSqlite.value(index)) {
            is Long -> 1
            is Double -> 2
            is String -> 3
            is ByteArray -> 4
            else -> 5
        }

        @JvmStatic
        fun nativeGetLong(stmt: Long, index: Int): Long {
            FakeSqlite.log.add("getLong $index")
            return FakeSqlite.value(index) as Long
        }

        @JvmStatic
        fun nativeGetDouble(stmt: Long, index: Int): Double {
            FakeSqlite.log.add("getDouble $index")
            return FakeSqlite.value(index) as Double
        }

        @JvmStatic
        fun nativeGetText(stmt: Long, index: Int): String {
            FakeSqlite.log.add("getText $index")
            return FakeSqlite.value(index) as String
        }

        @JvmStatic
        fun nativeGetBlob(stmt: Long, index: Int): ByteArray {
            FakeSqlite.log.add("getBlob $index")
            return FakeSqlite.value(index) as ByteArray
        }

        @JvmStatic
        fun nativeBindText(stmt: Long, index: Int, value: String?) {
            if (value == null) FakeSqlite.nullTextSeen = true
            FakeSqlite.log.add("bindText $index $value")
        }

        @JvmStatic
        fun nativeBindLong(stmt: Long, index: Int, value: Long) {
            FakeSqlite.log.add("bindLong $index $value")
        }

        @JvmStatic
        fun nativeBindDouble(stmt: Long, index: Int, value: Double) {
            FakeSqlite.log.add("bindDouble $index $value")
        }

        @JvmStatic
        fun nativeBindBlob(stmt: Long, index: Int, value: ByteArray?) {
            FakeSqlite.log.add("bindBlob $index ${value?.size}")
        }

        @JvmStatic
        fun nativeBindNull(stmt: Long, index: Int) {
            FakeSqlite.log.add("bindNull $index")
        }

        @JvmStatic
        fun nativeClose(stmt: Long) {
            FakeSqlite.log.add("closeStatement")
        }
    }
}
