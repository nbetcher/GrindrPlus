package com.grindrplus.commands

import android.app.AlertDialog
import android.graphics.Color
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.AppCompatTextView
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class Utils(
    recipient: String,
    sender: String
) : CommandModule("Utils", recipient, sender) {

    @Command("shell", help = "Run a shell command and display output")
    fun shell(args: List<String>) {
        if (args.isEmpty()) {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Please provide a shell command to execute"
            )
            return
        }

        // Runs on a background thread: the chat hook that called us must not wait for it.
        GrindrPlus.executeAsync {
            val output = try {
                withContext(Dispatchers.IO) { runShell(args) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                "Error executing command: ${t.message}"
            }
            showOutput(output)
        }
    }

    /**
     * Runs [args] with stderr merged into stdout. Stops it after [SHELL_TIMEOUT_MS] and keeps
     * at most [SHELL_MAX_OUTPUT] characters of output.
     */
    private fun runShell(args: List<String>): String {
        val process = ProcessBuilder(args).redirectErrorStream(true).start()
        val output = StringBuilder()
        var truncated = false

        // Read on its own thread so a process that never closes its output can't hang us.
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(4096)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        synchronized(output) {
                            val room = SHELL_MAX_OUTPUT - output.length
                            if (room > 0) output.append(buffer, 0, minOf(read, room))
                            if (read > room) truncated = true
                        }
                        // Past the cap the rest is read and dropped so the process isn't blocked.
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        val finished = process.waitFor(SHELL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(2_000)

        return synchronized(output) {
            buildString {
                append(output)
                if (truncated) append("\n… (output cut at $SHELL_MAX_OUTPUT characters)")
                if (!finished) append("\n… (stopped after ${SHELL_TIMEOUT_MS / 1000} s)")
                else if (process.exitValue() != 0) append("\n(exit code ${process.exitValue()})")
            }
        }
    }

    private fun showOutput(text: String) {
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
                this.text = text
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
                .setTitle("Output")
                .setView(dialogView)
                .setPositiveButton("Close") { dialog, _ ->
                    dialog.dismiss()
                }
                .create()
                .show()
        }
    }

    @Command("prefix", help = "Change the command prefix (default: /)")
    fun prefix(args: List<String>) {
        val prefix = Config.get("command_prefix", "/")
        when {
            args.isEmpty() -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "The current command prefix is $prefix"
            )
            args[0].isBlank() -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Invalid command prefix"
            )
            args[0] == "reset" || args[0] == "clear" -> {
                Config.put("command_prefix", "/")
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    "Command prefix reset to /",
                )
            }
            args[0].length > 1 -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Command prefix must be a single character"
            )
            !args[0].matches(Regex("[^a-zA-Z0-9]")) -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Command prefix must be a special character (no letters or numbers)"
            )
            args[0] == prefix -> GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Command prefix is already set to ${args[0]}"
            )
            else -> {
                Config.put("command_prefix", args[0])
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    "Command prefix set to ${args[0]}"
                )
            }
        }
    }

    private companion object {
        const val SHELL_TIMEOUT_MS = 15_000L
        const val SHELL_MAX_OUTPUT = 4_000
    }
}
