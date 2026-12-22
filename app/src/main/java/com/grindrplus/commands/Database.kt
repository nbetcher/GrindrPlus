package com.grindrplus.commands

import android.app.AlertDialog
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.DatabaseHelper
import com.grindrplus.ui.Utils.copyToClipboard
import com.grindrplus.ui.Utils.scrollingText

private const val MAX_ROWS = 200
private const val MAX_VALUE_CHARS = 500
private const val MAX_TABLE_CHARS = 100_000

/** The text for a table's [rows], kept small enough to show: whole chat histories don't fit in a window. */
internal fun tableText(tableName: String, rows: List<Map<String, Any?>>): String {
    if (rows.isEmpty()) return "No rows found in table $tableName."
    val text = rows.take(MAX_ROWS).joinToString("\n\n") { row ->
        row.entries.joinToString(", ") { (column, value) ->
            val shown = if (value is ByteArray) "(${value.size} bytes)" else value.toString()
            "$column: " + if (shown.length > MAX_VALUE_CHARS) shown.take(MAX_VALUE_CHARS) + "…" else shown
        }
    }
    return buildString {
        append(text.take(MAX_TABLE_CHARS))
        if (text.length > MAX_TABLE_CHARS) append("…\n\nThe rest is too long to show")
        else if (rows.size > MAX_ROWS) append("\n\nOnly the first $MAX_ROWS rows are shown")
    }
}

class Database(
    recipient: String,
    sender: String
) : CommandModule("Database", recipient, sender) {
    @Command("list_tables", aliases = ["lts"], help = "List all tables in the database")
    fun listTables(args: List<String>) {
        DatabaseHelper.runAwayFromMainThread { showTables() }
    }

    private fun showTables() {
        try {
            // Only the database files this Grindr version's names point to are opened.
            val tablesByFile = DatabaseHelper.tablesByFile()

            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                // One file (older Grindr versions): the same plain list as always. Several: a heading per file.
                val tableList = if (tablesByFile.size <= 1) {
                    val tables = tablesByFile.values.firstOrNull().orEmpty()
                    if (tables.isEmpty()) "No tables found." else tables.joinToString("\n")
                } else {
                    tablesByFile.entries.joinToString("\n\n") { (file, tables) ->
                        val list = if (tables.isEmpty()) "No tables found." else tables.joinToString("\n")
                        "$file:\n$list"
                    }
                }

                AlertDialog.Builder(activity)
                    .setTitle("Database Tables")
                    .setView(scrollingText(activity, tableList))
                    .setPositiveButton("Close") { dialog, _ ->
                        dialog.dismiss()
                    }
                    .setNegativeButton("Copy") { _, _ ->
                        copyToClipboard("Database Tables", tableList)
                    }
                    .create()
                    .show()
            }
        } catch (e: Throwable) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Error: ${e.message}")
        }
    }

    @Command("list_table", aliases = ["lt"], help = "List all rows from a specific table")
    fun listTable(args: List<String>) {
        if (args.isEmpty()) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Please provide a table name.")
            return
        }

        val tableName = args[0]
        DatabaseHelper.runAwayFromMainThread { showTable(tableName) }
    }

    private fun showTable(tableName: String) {
        try {
            val query = "SELECT * FROM $tableName LIMIT ${MAX_ROWS + 1}"
            // Read from the database file that holds this table (only the files this version's names point to).
            val rows = DatabaseHelper.queryWhereTableIs(tableName, query)
            val tableContent = tableText(tableName, rows)

            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                AlertDialog.Builder(activity)
                    .setTitle("Table Content: $tableName")
                    .setView(scrollingText(activity, tableContent))
                    .setPositiveButton("Close") { dialog, _ ->
                        dialog.dismiss()
                    }
                    .setNegativeButton("Copy") { _, _ ->
                        copyToClipboard("Table Content: $tableName", tableContent)
                    }
                    .create()
                    .show()
            }
        } catch (e: Throwable) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Error: ${e.message}")
        }
    }

    @Command("list_databases", aliases = ["ldbs"], help = "List all database files in the app's files directory")
    fun listDatabases(args: List<String>) {
        try {
            val context = GrindrPlus.context
            val databases = context.databaseList()

            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                val dbList = if (databases.isEmpty()) "No databases found." else databases.joinToString("\n")

                AlertDialog.Builder(activity)
                    .setTitle("Database Files")
                    .setView(scrollingText(activity, dbList))
                    .setPositiveButton("Close") { dialog, _ ->
                        dialog.dismiss()
                    }
                    .setNegativeButton("Copy") { _, _ ->
                        copyToClipboard("Database Files", dbList)
                    }
                    .create()
                    .show()
            }
        } catch (e: Throwable) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Error: ${e.message}")
        }
    }
}
