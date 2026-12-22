package com.grindrplus.commands

import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.PeopleLists
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.connections.writeFileAtomically
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** People a chat reset has blocked and not unblocked yet, per own account. One `own:other` per line. */
class PendingUnblocks(private val file: File) {
    @Synchronized
    fun add(own: String, other: String) {
        val lines = read()
        val line = "$own:$other"
        if (line !in lines) write(lines + line)
    }

    @Synchronized
    fun remove(own: String, other: String) {
        val lines = read()
        val line = "$own:$other"
        if (line in lines) write(lines - line)
    }

    @Synchronized
    fun forOwn(own: String): List<String> = read()
        .filter { it.substringBefore(":") == own }
        .map { it.substringAfter(":") }
        .filter { PeopleLists.isProfileId(it) }

    @Synchronized
    fun isEmpty(): Boolean = read().isEmpty()

    private fun read(): List<String> =
        if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()

    private fun write(lines: List<String>) {
        if (lines.isEmpty()) file.delete() else writeFileAtomically(file, lines.joinToString("\n"))
    }
}

/**
 * Resetting a chat blocks the person and unblocks them again a few seconds later, or minutes when Grindr's server
 * asks for a pause. If Grindr is closed in between, the unblock is made up for at the next start.
 */
object LeftoverResets {
    private const val OWN_ID_WAIT_MS = 15_000L
    private const val OWN_ID_TRIES = 20

    private val pending by lazy {
        PendingUnblocks(File(GrindrPlus.context.filesDir, "grindrplus_pending_unblocks.txt"))
    }
    private val resetting = ConcurrentHashMap.newKeySet<String>()
    private val finishing = AtomicBoolean(false)

    /** Call before the block goes out. False when this chat is being reset already. Throws when it can't be saved. */
    fun begin(own: String, other: String): Boolean {
        if (!resetting.add("$own:$other")) return false
        try {
            pending.add(own, other)
        } catch (t: Throwable) {
            resetting.remove("$own:$other")
            throw t
        }
        return true
    }

    /** False once the user blocked or unblocked this person themselves during the reset: nothing may be undone then. */
    fun isOpen(own: String, other: String): Boolean = try {
        other in pending.forOwn(own)
    } catch (e: Exception) {
        Logger.e("Couldn't read the unfinished chat resets: ${e.message}", LogSource.MODULE)
        true
    }

    /** The reset stopped. With [settled] false the person is still blocked and gets unblocked at the next start. */
    fun end(own: String, other: String, settled: Boolean) {
        if (settled) forget(own, other)
        resetting.remove("$own:$other")
    }

    /** The user blocked or unblocked this person themselves: nothing is left to make up for. */
    fun forget(own: String, other: String) {
        try {
            pending.remove(own, other)
        } catch (e: Exception) {
            Logger.e("Couldn't update the unfinished chat resets: ${e.message}", LogSource.MODULE)
        }
    }

    /** Unblocks whoever an earlier run left blocked, for the account that is logged in. Returns at once. */
    fun finish() {
        if (!finishing.compareAndSet(false, true)) return
        GrindrPlus.executeAsync {
            try {
                if (pending.isEmpty()) return@executeAsync
                var tries = 0
                while (GrindrPlus.myProfileId.isEmpty()) {
                    if (++tries > OWN_ID_TRIES) return@executeAsync
                    HumanDelay.pause("cmd.clear.ownId", OWN_ID_WAIT_MS)
                }
                val own = GrindrPlus.myProfileId
                for (other in pending.forOwn(own)) {
                    if (GrindrPlus.myProfileId != own) return@executeAsync
                    // Being reset right now, or settled by the user meanwhile.
                    if ("$own:$other" in resetting || other !in pending.forOwn(own)) continue
                    if (GrindrPlus.httpClient.unblockUser(other)) {
                        forget(own, other)
                        GrindrPlus.showToast(Toast.LENGTH_LONG, "Finished resetting a chat")
                    }
                }
            } finally {
                finishing.set(false)
            }
        }
    }
}
