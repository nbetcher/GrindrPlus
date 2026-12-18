package com.grindrplus.commands

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Color
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.AppCompatTextView
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Constants.NEWLINE
import com.grindrplus.core.Utils.openChat
import com.grindrplus.core.Utils.openProfile
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.ui.Utils.copyToClipboard
import com.grindrplus.ui.Utils.formatEpochSeconds

class Profile(
    recipient: String,
    sender: String
) : CommandModule("Profile", recipient, sender) {
    @Command("open", help = "Open a user's profile")
    fun open(args: List<String>) {
        if (args.isNotEmpty()) {
            return openProfile(args[0])
        } else {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Please provide valid ID"
            )
        }
    }

    /** The profile ID given as first argument, unless that argument is an option word. */
    private fun targetId(args: List<String>): String =
        args.firstOrNull()?.takeIf { it !in OPTION_WORDS } ?: sender

    @Command("block", help = "Block a user")
    fun block(args: List<String>) {
        val profileId = targetId(args)
        val silent = args.contains("silent")
        val reflectInDb = !args.contains("no-reflect")
        GrindrPlus.executeAsync {
            val success = GrindrPlus.httpClient.blockUser(profileId, reflectInDb = reflectInDb)
            if (!silent) {
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    if (success) "User blocked successfully" else "Failed to block user"
                )
            }
        }
    }

    @Command("clear", aliases = ["reset"], help = "Reset chat with a user")
    fun reset(args: List<String>) {
        val profileId = if (args.isNotEmpty()) args[0] else sender
        GrindrPlus.executeAsync {
            if (!GrindrPlus.httpClient.blockUser(profileId, reflectInDb = false)) {
                // Nothing changed on the server: don't unblock someone who wasn't blocked.
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't reset the chat (block failed)")
                return@executeAsync
            }
            HumanDelay.pause("cmd.clear.afterBlock", 200)
            var unblocked = GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false)
            if (!unblocked) {
                HumanDelay.pause("cmd.clear.unblockRetry", 3_000)
                unblocked = GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false)
            }
            if (!unblocked) {
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    "Chat reset failed: $profileId is still blocked. Unblock them with /unblock $profileId"
                )
                return@executeAsync
            }
            HumanDelay.pause("cmd.clear.afterUnblock", 200)
            GrindrPlus.runOnMainThread { openChat("$recipient:$profileId") }
        }
    }

    @Command("unblock", help = "Unblock a user")
    fun unblock(args: List<String>) {
        val profileId = targetId(args)
        val silent = args.contains("silent")
        val reflectInDb = !args.contains("no-reflect")
        GrindrPlus.executeAsync {
            val success = GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = reflectInDb)
            if (!silent) {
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
            return openChat("$recipient:${args[0]}")
        } else {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Please provide valid ID"
            )
        }
    }

    @Command("favorite", aliases = ["fav", "favourite"], help = "Favorite a user")
    fun favorite(args: List<String>) {
        val profileId = if (args.isNotEmpty()) args[0] else sender
        GrindrPlus.executeAsync {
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
            GrindrPlus.executeAsync {
                val favorites = GrindrPlus.httpClient.getFavorites()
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
        val profileId = if (args.isNotEmpty()) args[0] else sender
        GrindrPlus.executeAsync {
            val success = GrindrPlus.httpClient.unfavorite(profileId)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "User unfavorited successfully" else "Failed to unfavorite user"
            )
        }
    }

    @Command("blocks", help = "Get a list of blocked users")
    fun blocks(args: List<String>) {
        GrindrPlus.executeAsync {
            val blocks = GrindrPlus.httpClient.getBlocks()
            val blockList = blocks.joinToString("\n") { "• $it" }
            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                val dialogView = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(60, 40, 60, 40)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }

                val textView = AppCompatTextView(activity).apply {
                    text = blockList
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setPadding(20, 20, 20, 20)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        setMargins(0, 20, 0, 0)
                    }
                }

                dialogView.addView(textView)

                AlertDialog.Builder(activity)
                    .setTitle("Blocked users")
                    .setView(dialogView)
                    .setPositiveButton("Copy") { _, _ ->
                        copyToClipboard("Blocked users", blocks.joinToString("\n") { it })
                    }
                    .setNegativeButton("Close") { dialog, _ ->
                        dialog.dismiss()
                    }
                    .setNeutralButton("Export") { _, _ ->
                        val file = GrindrPlus.context.getFileStreamPath("blocks.txt")
                        file.writeText(blocks.joinToString("\n") { it })
                        GrindrPlus.showToast(
                            Toast.LENGTH_LONG,
                            "Exported blocked users. Use Mod Settings to access the file!"
                        )
                    }
                    .create()
                    .show()
            }
        }
    }

    @Command("favorites", aliases = ["favourites", "favs"], help = "Get a list of favorited users")
    fun favorites(args: List<String>) {
        GrindrPlus.executeAsync {
            val favorites = GrindrPlus.httpClient.getFavorites()
            val favoriteList = favorites.joinToString("\n") { "• ${it.first}" }

            val favoriteListExport = favorites.joinToString("\n") {
                val sanitizedNote = it.second.replace("\r\n", NEWLINE).replace("\r", NEWLINE).replace("\n", NEWLINE)
                val sanitizedPhone = it.third.replace("\r\n", NEWLINE).replace("\r", NEWLINE).replace("\n", NEWLINE)
                "${it.first}|||$sanitizedNote|||$sanitizedPhone"
            }

            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                val dialogView = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(60, 40, 60, 40)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }

                val textView = AppCompatTextView(activity).apply {
                    text = favoriteList
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setPadding(20, 20, 20, 20)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        setMargins(0, 20, 0, 0)
                    }
                }

                dialogView.addView(textView)

                AlertDialog.Builder(activity)
                    .setTitle("Favorited users")
                    .setView(dialogView)
                    .setPositiveButton("Copy") { _, _ ->
                        copyToClipboard("Favorited users", favoriteList)
                    }
                    .setNegativeButton("Close") { dialog, _ ->
                        dialog.dismiss()
                    }
                    .setNeutralButton("Export") { _, _ ->
                        val file = GrindrPlus.context.getFileStreamPath("favorites.txt")
                        file.writeText(favoriteListExport)
                        GrindrPlus.showToast(
                            Toast.LENGTH_LONG,
                            "Exported favorited users. Use Mod Settings to access the file!"
                        )
                    }
                    .create()
                    .show()
            }
        }
    }

    @Command("report", help = "Report a user")
    fun report(args: List<String>) {
        val profileId = if (args.isNotEmpty()) args[0] else sender
        val reason = if (args.size > 1) args[1] else "SPAM"
        GrindrPlus.executeAsync {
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

    private companion object {
        val OPTION_WORDS = setOf("silent", "no-reflect")
    }
}
