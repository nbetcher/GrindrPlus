package com.grindrplus.hooks.chat

import com.grindrplus.core.http.ProfileLookup
import org.json.JSONObject

/** True when the other person's profile says more about the refusal than [status] alone. */
internal fun profileMatters(status: Int): Boolean = status in 400..499 && status != 401 && status != 429

/** What to tell the user when the server refused a message. [lookup] is null when it wasn't or couldn't be made. */
internal fun sendErrorText(status: Int, lookup: ProfileLookup?): String = when {
    status == 401 -> "Grindr refused the message (401): your login needs a refresh. Reopen Grindr."
    status == 429 -> "Grindr refused the message (429): too many messages in a short time. Wait a while."
    status >= 500 -> "Grindr's server had a problem ($status). Try again later."
    lookup is ProfileLookup.NotVisible ->
        "Grindr refused the message ($status). Their profile is gone for you too: they probably blocked you or closed their account."
    lookup is ProfileLookup.Visible ->
        "Grindr refused the message ($status), but their profile is still visible to you, so this is not a normal block."
    else -> "Grindr refused the message ($status). The reason couldn't be checked."
}

/** How a refusal relates to the ones before it. */
internal enum class Refusal { FIRST, SAME, RETRIED }

/**
 * Grindr's Retry sends a message again with the same ref. A ref refused again within [sameMs] is the same refusal
 * seen twice; later it is a new try of the user's. Plain Kotlin, safe from any thread.
 */
internal class Refusals(private val sameMs: Long, private val maxRefs: Int, private val clock: () -> Long) {
    /** When each ref was last refused, oldest first. */
    private val refusedAt = LinkedHashMap<String, Long>()

    @Synchronized
    fun note(ref: String): Refusal {
        val now = clock()
        val before = refusedAt[ref]
        if (before != null && now - before < sameMs) return Refusal.SAME
        refusedAt.remove(ref)
        refusedAt[ref] = now
        if (refusedAt.size > maxRefs) refusedAt.remove(refusedAt.keys.first())
        return if (before == null) Refusal.FIRST else Refusal.RETRIED
    }
}

/** The lookup's result for the log, without the name in it. */
internal fun lookupWord(lookup: ProfileLookup?): String = when (lookup) {
    null -> "not made"
    is ProfileLookup.Visible -> "visible"
    is ProfileLookup.NotVisible -> "not visible"
    is ProfileLookup.Unknown -> "no answer"
}

private val plainFields = listOf("code", "type", "error", "reason", "message")
private val plainWord = Regex("[A-Za-z][A-Za-z0-9_.:-]{0,59}")
private val capitalCode = Regex("[A-Z][A-Z0-9]*(_[A-Z0-9]+)+")
private val longNumber = Regex("[0-9]{5,}")

/**
 * The server's own error codes in [payload], such as `code=RATE_LIMITED`, for the log. Only short codes: anything
 * that could be a message text or an id is left out.
 */
internal fun plainCodes(payload: JSONObject?): String {
    if (payload == null) return ""
    val nested = payload.optJSONObject("error")
    return listOfNotNull(payload, nested).flatMap { source ->
        plainFields.mapNotNull { field -> plainCode(field, source.opt(field))?.let { "$field=$it" } }
    }.distinct().joinToString(", ")
}

private fun plainCode(field: String, value: Any?): String? = when (value) {
    is Int -> value.toString().takeIf { value in 0..9999 }
    is String -> value.takeIf {
        plainWord.matches(it) && !longNumber.containsMatchIn(it) &&
            // Words in "message" could be what the user typed: only codes like RATE_LIMITED pass there.
            (field != "message" || capitalCode.matches(it))
    }
    else -> null
}
