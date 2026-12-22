package com.grindrplus.core

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.commands.LeftoverResets
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.connections.writeFileAtomically
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.http.Client
import com.grindrplus.core.http.isOtherAccount
import com.grindrplus.ui.FilePicker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Blocks people or adds favorites from a list the user chose. What is left to do is kept in a file, so an import that
 * was stopped can go on later; it never starts, or goes on, without asking.
 */
object ListImport {
    /** Favorites come first when both are left. */
    enum class Kind(val fileName: String) {
        FAVORITES("favorites_to_import.txt"),
        BLOCKS("blocks_to_import.txt"),
    }

    private const val MAX_FILE_BYTES = 2 * 1024 * 1024
    private const val PAUSE_MS = 500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The running import. Set on the main thread only. */
    @Volatile
    private var job: Job? = null

    private val isRunning: Boolean get() = job?.isActive == true

    /** Lets the user choose a file, then asks before anything is sent. */
    fun choose(kind: Kind) {
        if (isRunning) {
            toast("An import is already running")
            return
        }
        GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
            FilePicker.open(activity) { screen, uri ->
                launchSafely("Couldn't read the file") { readChosen(screen, uri, kind) }
            }
        }
    }

    /** On the home screen: asks whether an unfinished import should go on. */
    fun offerLeftover(activity: Activity) {
        // Runs for every screen, also where the name table has no entry: then there is nothing to offer.
        if (!GrindrNames.has(K.HOME_HOME_ACTIVITY)) return
        if (activity.javaClass.name != GrindrNames.name(K.HOME_HOME_ACTIVITY) || isRunning) return
        launchSafely(null) {
            val counts = Kind.values().associateWith { readLines(it).size }.filterValues { it > 0 }
            if (counts.isNotEmpty()) withContext(Dispatchers.Main) { askToContinue(activity, counts) }
        }
    }

    private fun askToContinue(activity: Activity, counts: Map<Kind, Int>) {
        if (isRunning || !activity.canShowWindow()) return
        AlertDialog.Builder(activity)
            .setTitle("Import")
            .setMessage("An import isn't finished: ${leftText(counts)}. Continue?")
            .setPositiveButton("Continue") { _, _ -> start(activity, counts.keys.toList()) }
            .setNegativeButton("Not now", null)
            .setNeutralButton("Delete the list") { _, _ ->
                if (!isRunning) counts.keys.forEach { file(it).delete() }
            }
            .show()
    }

    private suspend fun readChosen(activity: Activity, uri: Uri, kind: Kind) {
        val text = readText(uri)
        if (text == null) {
            toast("That file is too big")
            return
        }
        val lines = text.lines().filter { it.isNotBlank() }
        val good = lines.mapNotNull { clean(kind, it) }
        if (good.isEmpty()) {
            toast("No profile IDs found in that file")
            return
        }
        // Together with what an earlier import left.
        val people = (readLines(kind) + good).distinct()
        val message = importQuestion(kind, people, unreadable = lines.size - good.size)
        withContext(Dispatchers.Main) { askToStart(activity, kind, people, message) }
    }

    private fun askToStart(activity: Activity, kind: Kind, people: List<String>, message: String) {
        if (!activity.canShowWindow()) {
            toast("The screen was closed. Try again")
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Import")
            .setMessage(message)
            .setPositiveButton("OK") { _, _ ->
                if (!isRunning && isReady()) {
                    launchSafely("Couldn't save the list") {
                        save(kind, people)
                        withContext(Dispatchers.Main) { start(activity, listOf(kind)) }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The line as it is kept, or null when it can't be read. */
    private fun clean(kind: Kind, line: String): String? = when (kind) {
        Kind.BLOCKS -> PeopleLists.parseBlock(line)
        Kind.FAVORITES -> PeopleLists.parseFavorite(line)
            ?.let { PeopleLists.formatFavorite(it.id, it.note, it.phone) }
    }

    private fun isReady(): Boolean {
        if (GrindrPlus.isServerLineReady) return true
        toast("Grindr isn't ready yet. Try again in a moment.")
        return false
    }

    /** Main thread only, so two windows can't start two imports. */
    private fun start(activity: Activity, kinds: List<Kind>) {
        if (isRunning || !isReady() || !activity.canShowWindow()) return
        val window = ProgressWindow(activity) { job?.cancel() }
        job = scope.launch {
            val message = try {
                importAll(kinds) { percent -> withContext(Dispatchers.Main) { window.update(percent) } }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.e("Import failed: ${t.message}")
                Logger.writeRaw(t.stackTraceToString())
                "The import stopped because of an error. The rest of the list is kept."
            }
            withContext(Dispatchers.Main) { window.finish(message) }
        }
    }

    /** Works through the lists and returns what to tell the user. Lines that failed stay in the file. */
    private suspend fun importAll(kinds: List<Kind>, onProgress: suspend (Int) -> Unit): String {
        val account = GrindrPlus.myProfileId
        val work = kinds.map { it to readLines(it) }
        val total = work.sumOf { (_, lines) -> lines.size }
        val failedPeople = mutableListOf<String>()
        var done = 0
        var cutNotes = 0
        for ((kind, lines) in work) {
            val failed = mutableListOf<String>()
            for ((index, line) in lines.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (isOtherAccount(account, GrindrPlus.myProfileId)) {
                    return "The import stopped: another account is logged in. The rest of the list is kept."
                }
                val favorite = if (kind == Kind.FAVORITES) PeopleLists.parseFavorite(line) else null
                val ok = when (kind) {
                    Kind.BLOCKS -> block(line)
                    Kind.FAVORITES -> favorite != null && addFavorite(favorite)
                }
                if (!ok) {
                    failed += line
                    failedPeople += line.substringBefore("|||").take(19)
                } else if (favorite != null && favorite.note.length > Client.MAX_NOTE_LENGTH) {
                    cutNotes++
                }
                save(kind, failed + lines.drop(index + 1))
                done++
                onProgress(done * 100 / total)
                HumanDelay.pause("import.${kind.name.lowercase()}", PAUSE_MS)
            }
        }
        return importSummary(total, failedPeople, cutNotes)
    }

    private suspend fun block(line: String): Boolean {
        val id = PeopleLists.parseBlock(line) ?: return false
        LeftoverResets.forget(GrindrPlus.myProfileId, id)
        return GrindrPlus.httpClient.blockUser(id, reflectInDb = false)
    }

    private suspend fun addFavorite(person: PeopleLists.Favorite): Boolean {
        if (!GrindrPlus.httpClient.favorite(person.id, reflectInDb = false)) return false
        if (person.note.isEmpty() && person.phone.isEmpty()) return true
        return GrindrPlus.httpClient.addProfileNote(
            person.id, person.note.take(Client.MAX_NOTE_LENGTH), person.phone
        )
    }

    // ---- Files ----

    private fun file(kind: Kind): File = GrindrPlus.context.getFileStreamPath(kind.fileName)

    private fun readLines(kind: Kind): List<String> {
        val file = file(kind)
        return if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()
    }

    private fun save(kind: Kind, lines: List<String>) {
        if (lines.isEmpty()) file(kind).delete() else writeFileAtomically(file(kind), lines.joinToString("\n"))
    }

    /** Null when the file is over [MAX_FILE_BYTES]. */
    private fun readText(uri: Uri): String? {
        val input = GrindrPlus.context.contentResolver.openInputStream(uri) ?: throw IOException("no file")
        val bytes = ByteArrayOutputStream()
        input.use {
            val buffer = ByteArray(8192)
            var read = it.read(buffer)
            while (read >= 0 && bytes.size() <= MAX_FILE_BYTES) {
                bytes.write(buffer, 0, read)
                read = it.read(buffer)
            }
        }
        return if (bytes.size() > MAX_FILE_BYTES) null else String(bytes.toByteArray(), Charsets.UTF_8)
    }

    // ---- Helpers ----

    private fun toast(message: String) = GrindrPlus.showToast(Toast.LENGTH_LONG, message)

    private fun Activity.canShowWindow(): Boolean = !isFinishing && !isDestroyed

    /** Runs [block] in the background. An error is logged and, with [failure] set, shown. */
    private fun launchSafely(failure: String?, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.e("Import: ${failure ?: "couldn't look for an unfinished list"}: ${t.message}")
                Logger.writeRaw(t.stackTraceToString())
                if (failure != null) toast(failure)
            }
        }
    }

    /** Shows how far the import is. Main thread only. */
    private class ProgressWindow(private val activity: Activity, onCancel: () -> Unit) {
        private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        private val label = TextView(activity).apply {
            textSize = 16f
            setPadding(20, 20, 20, 20)
        }
        private val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        private val dialog: AlertDialog = AlertDialog.Builder(activity)
            .setCancelable(false)
            .setView(content)
            .create()

        init {
            content.addView(bar)
            content.addView(label)
            content.addView(button("Cancel") {
                onCancel()
                dialog.dismiss()
            })
            content.addView(button("Run in Background") { dialog.dismiss() })
            update(0)
            dialog.show()
        }

        private fun button(caption: String, onClick: () -> Unit) = Button(activity).apply {
            text = caption
            setOnClickListener { onClick() }
        }

        fun update(percent: Int) {
            bar.progress = percent
            label.text = "Importing... ($percent%)"
        }

        fun finish(message: String) {
            if (!dialog.isShowing || !activity.canShowWindow()) {
                toast(message)
                return
            }
            content.removeAllViews()
            label.text = message
            label.gravity = Gravity.CENTER
            content.addView(label)
            content.addView(button("Close") { dialog.dismiss() })
        }
    }
}

/** What to ask before an import. [unreadable] is how many lines of the chosen file were left out. */
internal fun importQuestion(kind: ListImport.Kind, lines: List<String>, unreadable: Int): String {
    val people = lines.size
    // The server line leaves about 2.5 seconds between two calls; a note or phone number is a second call.
    val extraCalls = if (kind == ListImport.Kind.FAVORITES) {
        lines.mapNotNull { PeopleLists.parseFavorite(it) }.count { it.note.isNotEmpty() || it.phone.isNotEmpty() }
    } else {
        0
    }
    val minutes = ((people + extraCalls) * 2.5 / 60).toInt().coerceAtLeast(1)
    val time = "about $minutes ${if (minutes == 1) "minute" else "minutes"}"
    val question = when (kind) {
        ListImport.Kind.BLOCKS ->
            "Block $people ${if (people == 1) "person" else "people"}? This removes their chats and takes $time."
        ListImport.Kind.FAVORITES ->
            "Add $people ${if (people == 1) "favorite" else "favorites"}? This takes $time."
    }
    val skipped = if (unreadable == 0) "" else
        "\n\n$unreadable ${if (unreadable == 1) "line" else "lines"} couldn't be read and will be skipped."
    return "$question Doing many at once can get an account limited or banned.$skipped"
}

/** "3 favorites to add and 290 people to block". */
internal fun leftText(counts: Map<ListImport.Kind, Int>): String =
    counts.entries.joinToString(" and ") { (kind, count) ->
        when (kind) {
            ListImport.Kind.FAVORITES -> "$count ${if (count == 1) "favorite" else "favorites"} to add"
            ListImport.Kind.BLOCKS -> "$count ${if (count == 1) "person" else "people"} to block"
        }
    }

/** What to say at the end of an import. */
internal fun importSummary(total: Int, failed: List<String>, cutNotes: Int): String = buildString {
    append("${total - failed.size} of $total done.")
    if (failed.isNotEmpty()) {
        append(" ${failed.size} didn't work: ${failed.take(10).joinToString(", ")}")
        if (failed.size > 10) append(" and ${failed.size - 10} more")
        append(".")
    }
    if (cutNotes > 0) {
        append(" $cutNotes ${if (cutNotes == 1) "note was" else "notes were"} too long and cut to ")
        append("${Client.MAX_NOTE_LENGTH} characters.")
    }
}
