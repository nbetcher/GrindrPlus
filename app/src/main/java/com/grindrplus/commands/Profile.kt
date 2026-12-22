package com.grindrplus.commands

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.AppCompatTextView
import com.grindrplus.GrindrPlus
import com.grindrplus.core.ListImport
import com.grindrplus.core.Logger
import com.grindrplus.core.PeopleLists
import com.grindrplus.core.Utils.openChat
import com.grindrplus.core.Utils.openProfile
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.http.FavoriteList
import com.grindrplus.core.http.isOtherAccount
import com.grindrplus.ui.FilePicker
import com.grindrplus.ui.Utils.copyToClipboard
import com.grindrplus.ui.Utils.formatEpochSeconds
import com.grindrplus.ui.Utils.scrollingText
import java.io.IOException
import java.time.LocalDate

private val OPTION_WORDS = setOf("silent", "no-reflect")

private fun isOption(word: String): Boolean = word.lowercase() in OPTION_WORDS

private fun hasOption(args: List<String>, option: String): Boolean = args.any { it.equals(option, ignoreCase = true) }

/**
 * The profile ID a command is about: the first word that isn't an option, or [partner] (the open chat) when there is
 * none. Null when that isn't a profile ID, so a typing mistake never hits someone else.
 */
internal fun pickTarget(args: List<String>, partner: String): String? =
    (args.firstOrNull { !isOption(it) } ?: partner).takeIf { PeopleLists.isProfileId(it) }

class Profile(
    recipient: String,
    sender: String
) : CommandModule("Profile", recipient, sender) {
    /** The person a command is about, or null (after telling the user) when the given word isn't a profile ID. */
    private fun target(args: List<String>): String? = pickTarget(args, sender) ?: run {
        val word = args.firstOrNull { !isOption(it) } ?: sender
        GrindrPlus.showToast(Toast.LENGTH_LONG, "\"$word\" isn't a profile ID")
        null
    }

    /**
     * Runs [block] in the background, unless its call to Grindr's server would have to wait for minutes: the
     * waiting calls are lost when Grindr is closed, and nothing would show that.
     */
    private fun account(block: suspend () -> Unit) {
        when {
            !GrindrPlus.isServerLineReady -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Not done: Grindr isn't ready yet. Try again in a moment."
            )
            !GrindrPlus.serverLine.isAccepting -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Not done: Grindr's server asked for a pause. Try again in a few minutes."
            )
            else -> GrindrPlus.executeAsync(block)
        }
    }

    @Command("open", help = "Open a user's profile")
    fun open(args: List<String>) {
        if (args.isNotEmpty()) {
            openProfile(target(args) ?: return)
        } else {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Please provide valid ID"
            )
        }
    }

    @Command("block", help = "Block a user")
    fun block(args: List<String>) {
        val profileId = target(args) ?: return
        val silent = hasOption(args, "silent")
        val reflectInDb = !hasOption(args, "no-reflect")
        account {
            // Blocked on purpose: an unfinished chat reset must not unblock them later.
            LeftoverResets.forget(recipient, profileId)
            val success = GrindrPlus.httpClient.blockUser(profileId, reflectInDb = reflectInDb)
            if (!silent || !success) {
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    if (success) "User blocked successfully" else "Failed to block user"
                )
            }
        }
    }

    @Command("clear", aliases = ["reset"], help = "Reset chat with a user")
    fun reset(args: List<String>) {
        val profileId = target(args) ?: return
        account { resetChat(profileId) }
    }

    private suspend fun resetChat(profileId: String) {
        // Kept on disk first: closing Grindr before the unblock would leave the person blocked.
        val begun = try {
            LeftoverResets.begin(recipient, profileId)
        } catch (e: Exception) {
            Logger.e("Couldn't note a chat reset: ${e.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't reset the chat")
            return
        }
        if (!begun) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "This chat is already being reset")
            return
        }
        val loggedInAs = GrindrPlus.myProfileId
        // With another account logged in, the unblock is made up for at the next start of this one.
        fun mayUnblock() =
            !isOtherAccount(loggedInAs, GrindrPlus.myProfileId) && LeftoverResets.isOpen(recipient, profileId)
        var settled = false
        try {
            if (!GrindrPlus.httpClient.blockUser(profileId, reflectInDb = false)) {
                // Nothing changed on the server: don't unblock someone who wasn't blocked.
                settled = true
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't reset the chat (block failed)")
                return
            }
            HumanDelay.pause("cmd.clear.afterBlock", 200)
            if (!mayUnblock()) return
            settled = GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false)
            if (!settled) {
                HumanDelay.pause("cmd.clear.unblockRetry", 3_000)
                if (!mayUnblock()) return
                settled = GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false)
            }
        } finally {
            LeftoverResets.end(recipient, profileId, settled)
        }
        if (!settled) {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Chat reset failed: $profileId is still blocked. It will be tried again at the next start, " +
                    "or use /unblock $profileId"
            )
            return
        }
        HumanDelay.pause("cmd.clear.afterUnblock", 200)
        GrindrPlus.runOnMainThread { openChat(recipient, profileId) }
    }

    @Command("unblock", help = "Unblock a user")
    fun unblock(args: List<String>) {
        val profileId = target(args) ?: return
        val silent = hasOption(args, "silent")
        val reflectInDb = !hasOption(args, "no-reflect")
        account {
            val success = GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = reflectInDb)
            if (success) LeftoverResets.forget(recipient, profileId)
            if (!silent || !success) {
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    if (success) "User unblocked successfully" else "Failed to unblock user"
                )
            }
        }
    }

    @Command("chat", help = "Open chat with a user")
    fun chat(args: List<String>) {
        if (args.isNotEmpty()) {
            openChat(recipient, target(args) ?: return)
        } else {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Please provide valid ID"
            )
        }
    }

    @Command("favorite", aliases = ["fav", "favourite"], help = "Favorite a user")
    fun favorite(args: List<String>) {
        val profileId = target(args) ?: return
        account {
            val success = GrindrPlus.httpClient.favorite(profileId)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "User favorited successfully" else "Failed to favorite user"
            )
        }
    }

    @Command("unfavorite", aliases = ["unfav", "unfavourite"], help = "Unfavorite a user")
    fun unfavorite(args: List<String>) {
        if (args.isNotEmpty() && args[0] == "all") {
            account {
                val favorites = GrindrPlus.httpClient.getFavorites()?.people ?: run {
                    showNotLoaded()
                    return@account
                }
                var removed = 0
                favorites.forEach {
                    HumanDelay.pause("cmd.unfavoriteAll", 1000)
                    if (GrindrPlus.httpClient.unfavorite(it.first)) removed++
                }
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    "Unfavorited $removed of ${favorites.size} users"
                )
            }
            return
        }
        val profileId = target(args) ?: return
        account {
            val success = GrindrPlus.httpClient.unfavorite(profileId)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "User unfavorited successfully" else "Failed to unfavorite user"
            )
        }
    }

    private fun showNotLoaded() =
        GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't load the list. Try again later.")

    @Command("blocks", help = "Get a list of blocked users. \"blocks import\" blocks everyone in a file")
    fun blocks(args: List<String>) {
        if (hasOption(args, "import")) return ListImport.choose(ListImport.Kind.BLOCKS)
        account {
            val blocks = GrindrPlus.httpClient.getBlocks() ?: run {
                showNotLoaded()
                return@account
            }
            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                AlertDialog.Builder(activity)
                    .setTitle("Blocked users")
                    .setView(scrollingText(activity, blocks.joinToString("\n") { "• $it" }))
                    .setPositiveButton("Copy") { _, _ ->
                        copyToClipboard("Blocked users", blocks.joinToString("\n"))
                    }
                    .setNegativeButton("Close") { dialog, _ ->
                        dialog.dismiss()
                    }
                    .setNeutralButton("Export") { _, _ ->
                        export(activity, "grindr-blocks", blocks.joinToString("\n"), "Saved ${blocks.size} blocked people")
                    }
                    .create()
                    .show()
            }
        }
    }

    @Command(
        "favorites", aliases = ["favourites", "favs"],
        help = "Get a list of favorited users. \"favorites import\" adds everyone in a file"
    )
    fun favorites(args: List<String>) {
        if (hasOption(args, "import")) return ListImport.choose(ListImport.Kind.FAVORITES)
        account {
            val list = GrindrPlus.httpClient.getFavorites() ?: run {
                showNotLoaded()
                return@account
            }
            GrindrPlus.runOnMainThreadWithCurrentActivity { activity -> showFavorites(activity, list) }
        }
    }

    private fun showFavorites(activity: Activity, list: FavoriteList) {
        val favoriteList = list.people.joinToString("\n") { "• ${it.first}" }
        AlertDialog.Builder(activity)
            .setTitle("Favorited users")
            .setView(scrollingText(activity, favoriteList))
            .setPositiveButton("Copy") { _, _ ->
                copyToClipboard("Favorited users", favoriteList)
            }
            .setNegativeButton("Close") { dialog, _ ->
                dialog.dismiss()
            }
            .setNeutralButton("Export") { _, _ ->
                if (list.notesRead) {
                    exportFavorites(activity, list)
                } else {
                    AlertDialog.Builder(activity)
                        .setTitle("Export")
                        .setMessage("The notes couldn't be read, so they won't be in the file.")
                        .setPositiveButton("Export anyway") { _, _ -> exportFavorites(activity, list) }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .create()
            .show()
    }

    private fun exportFavorites(activity: Activity, list: FavoriteList) {
        val text = list.people.joinToString("\n") { (id, note, phone) -> PeopleLists.formatFavorite(id, note, phone) }
        export(activity, "grindr-favorites", text, "Saved ${list.people.size} favorites")
    }

    /** Lets the user choose where to save [text], and says [saved] only once it is written. */
    private fun export(activity: Activity, name: String, text: String, saved: String) {
        FilePicker.create(activity, "$name-${LocalDate.now()}.txt") { _, uri ->
            GrindrPlus.executeAsync {
                val message = try {
                    val output = GrindrPlus.context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("no file")
                    output.use { it.write(text.toByteArray()) }
                    saved
                } catch (e: Exception) {
                    Logger.e("Couldn't save a list: ${e.message}")
                    "Couldn't save the file"
                }
                GrindrPlus.showToast(Toast.LENGTH_LONG, message)
            }
        }
    }

    @Command("report", help = "Report a user")
    fun report(args: List<String>) {
        val profileId = target(args) ?: return
        val reason = args.filterNot { isOption(it) }.getOrNull(1) ?: "SPAM"
        account {
            val success = GrindrPlus.httpClient.reportUser(profileId, reason)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "User reported successfully" else "Failed to report user"
            )
        }
    }

    @SuppressLint("SetTextI18n")
    @Command("id", help = "Get and copy profile IDs")
    fun id(args: List<String>) {
        val accountCreationTime = formatEpochSeconds(
            GrindrPlus.spline.invert(sender.toDouble()).toLong())

        GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
            val dialogView = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(60, 0, 60, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val textView = activity.let {
                AppCompatTextView(it).apply {
                    text = "• Your ID: $recipient\n• Profile ID: $sender\n• Estimated creation: $accountCreationTime"
                    textSize = 18f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
            }

            dialogView.addView(textView)

            AlertDialog.Builder(activity)
                .setTitle("Profile IDs")
                .setView(dialogView)
                .setPositiveButton("Copy my ID") { _, _ ->
                    copyToClipboard("Your ID", recipient)
                }
                .setNegativeButton("Copy profile ID") { _, _ ->
                    copyToClipboard("Profile ID", sender)
                }
                .setNeutralButton("Close") { dialog, _ ->
                    dialog.dismiss()
                }
                .create()
                .also { alertDialog ->
                    alertDialog.show()
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnLongClickListener {
                        copyToClipboard("Your ID", " $recipient")
                        alertDialog.dismiss()
                        true
                    }

                    alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnLongClickListener {
                        copyToClipboard("Profile ID", " $sender")
                        alertDialog.dismiss()
                        true
                    }
                }
        }
    }
}
