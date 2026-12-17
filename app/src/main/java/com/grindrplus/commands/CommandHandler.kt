package com.grindrplus.commands

import android.app.AlertDialog
import com.grindrplus.GrindrPlus

class CommandHandler(
    recipient: String,
    sender: String = ""
) {
    private val commandModules: MutableList<CommandModule> = mutableListOf()

    init {
        commandModules.add(Location(recipient, sender))
        commandModules.add(Profile(recipient, sender))
        commandModules.add(Utils(recipient, sender))
        commandModules.add(Database(recipient, sender))
    }

    /** Runs the command in [input]. Returns true when a command matched (even if it failed). */
    fun handle(input: String): Boolean {
        val args = input.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }
        val command = args.firstOrNull() ?: return false

        if (command == "help") {
            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                AlertDialog.Builder(activity)
                    .setTitle("Help")
                    .setMessage(commandModules.joinToString("\n\n") { it.getHelp() })
                    .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
                    .create()
                    .show()
            }
            return true
        }

        return commandModules.any { it.handle(command, args.drop(1)) }
    }
}
