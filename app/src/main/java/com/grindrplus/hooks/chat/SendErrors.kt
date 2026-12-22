package com.grindrplus.hooks.chat

import android.os.SystemClock
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.DatabaseHelper
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.http.ProfileLookup
import com.grindrplus.hooks.antiblock.ConversationSnapshot
import com.grindrplus.utils.GrindrValues
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.Throttle
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.callMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Says why a typed message got the red mark. Messages go over Grindr's live connection, and Grindr shows nothing
 * of the server's reason. Information only: what is sent and how Grindr marks it stay as they are.
 */
internal object SendErrors {
    private const val NAME = "Send errors"
    private const val TOAST_EVERY_MS = 30_000L
    private const val LOOKUP_EVERY_MS = 10 * 60_000L
    private const val LOOKUP_WAIT_MS = 60_000L
    /** Faster than anyone can see the red mark and tap Retry. */
    private const val SAME_REFUSAL_MS = 1_500L
    private const val MAX_REFS = 200

    private val refusals = Refusals(SAME_REFUSAL_MS, MAX_REFS) { SystemClock.elapsedRealtime() }
    private val toasts = Throttle(TOAST_EVERY_MS) { SystemClock.elapsedRealtime() }

    private class Answer(val at: Long, val lookup: ProfileLookup)

    /** Latest lookup per own account and person. Guarded by [lookupLock]. */
    private val answers = HashMap<String, Answer>()
    private val lookupLock = Mutex()

    fun start() {
        val known = listOf(
            K.CHAT_ACKNOWLEDGEMENT,
            K.CHAT_ACKNOWLEDGEMENT_REFUSED,
            K.NETWORK_SERVER_NOTIFICATION_GET_STATUS,
            K.NETWORK_SERVER_NOTIFICATION_GET_PAYLOAD,
        ).all { GrindrNames.has(it) } && GrindrNames.firstResolved(
            K.NETWORK_SERVER_NOTIFICATION_GET_REF_VALUE, K.NETWORK_SERVER_NOTIFICATION_REF_VALUE
        ) != null
        if (!known) {
            Logger.i("Refused messages are not explained: names missing on this Grindr version", LogSource.HOOK, NAME)
            return
        }
        GrindrPlus.loadClass(GrindrNames.name(K.CHAT_ACKNOWLEDGEMENT))
            .hook(GrindrNames.name(K.CHAT_ACKNOWLEDGEMENT_REFUSED), HookStage.BEFORE) { param ->
                try {
                    // Null when Grindr's coroutine comes back to the same call.
                    param.args().getOrNull(0)?.let(::onRefused)
                } catch (t: Throwable) {
                    Logger.w("Can't read a refused message: ${t.javaClass.simpleName}", LogSource.HOOK, NAME)
                }
            }
    }

    private fun onRefused(notification: Any) {
        val ref = GrindrValues.read(
            notification, K.NETWORK_SERVER_NOTIFICATION_GET_REF_VALUE, K.NETWORK_SERVER_NOTIFICATION_REF_VALUE
        ) as? String ?: return // Grindr marks no message without it.
        val status = callMethod(notification, GrindrNames.name(K.NETWORK_SERVER_NOTIFICATION_GET_STATUS)) as? Int ?: return
        val payload = callMethod(notification, GrindrNames.name(K.NETWORK_SERVER_NOTIFICATION_GET_PAYLOAD)) as? JSONObject
        val refusal = refusals.note(ref)
        if (refusal == Refusal.SAME) return
        val codes = plainCodes(payload)
        GrindrPlus.executeAsync { explain(ref, status, codes, retried = refusal == Refusal.RETRIED) }
    }

    private suspend fun explain(ref: String, status: Int, codes: String, retried: Boolean) {
        val myId = GrindrPlus.myProfileId
        val person = personOf(ref, myId)
        // The user tapped Retry and waits for the outcome: always answered, however soon after the last toast.
        val tellUser = toasts.allow("$myId:$person") || retried
        val lookup = if (tellUser && person != null && profileMatters(status)) lookUp(myId, person) else null

        val details = if (codes.isEmpty()) "" else " ($codes)"
        Logger.w("The server refused a message: status $status$details, profile lookup: ${lookupWord(lookup)}", LogSource.HOOK, NAME)
        // Another account now: the message isn't its own.
        if (tellUser && GrindrPlus.myProfileId == myId) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, sendErrorText(status, lookup))
        }
    }

    /** The other person of the message with this [ref], or null when not found (or a group chat). */
    private fun personOf(ref: String, myId: String): Long? = try {
        val row = DatabaseHelper.query(
            "SELECT recipient, conversation_id FROM chat_messages WHERE ref_id = ? LIMIT 1",
            arrayOf(ref),
            DatabaseHelper.Place.CHATS
        ).firstOrNull()
        val own = myId.toLongOrNull()
        val fromChat = own?.let { ConversationSnapshot.partnerOf(row?.get("conversation_id")?.toString().orEmpty(), it) }
        fromChat ?: row?.get("recipient")?.toString()?.toLongOrNull()?.takeIf { it > 0 && it != own }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Logger.w("Can't find a refused message: ${t.javaClass.simpleName}", LogSource.HOOK, NAME)
        null
    }

    /** One lookup per person per [LOOKUP_EVERY_MS]; in between the last answer is used again. */
    private suspend fun lookUp(myId: String, person: Long): ProfileLookup = lookupLock.withLock {
        val now = SystemClock.elapsedRealtime()
        answers.values.removeAll { now - it.at >= LOOKUP_EVERY_MS }
        val key = "$myId:$person"
        answers[key]?.let { return@withLock it.lookup }

        // While the line is paused the call would only wait: not checked, and free to try later.
        if (!GrindrPlus.isServerLineReady || !GrindrPlus.serverLine.isAccepting) return@withLock ProfileLookup.Unknown
        val lookup = try {
            withTimeoutOrNull(LOOKUP_WAIT_MS) {
                GrindrPlus.httpClient.getProfile(person.toString(), CallPriority.USER)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Logger.w("Profile lookup failed: ${t.javaClass.simpleName}", LogSource.HOOK, NAME)
            null
        } ?: ProfileLookup.Unknown
        answers[key] = Answer(now, lookup)
        lookup
    }
}
