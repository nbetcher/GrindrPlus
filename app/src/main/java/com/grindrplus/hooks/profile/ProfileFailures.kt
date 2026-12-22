package com.grindrplus.hooks.profile

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.grindrplus.GrindrPlus
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.callMethod
import java.io.IOException

/** Why Grindr couldn't load a profile. */
internal enum class ProfileFailure { NOT_THERE, NO_CONNECTION, OTHER }

/**
 * [httpError] is Grindr's error for the call, null when the server answered but without this profile. A call that got
 * no answer at all has the network error as its cause; otherwise [status] is the server's answer.
 */
internal fun profileFailure(httpError: Throwable?, status: Int?): ProfileFailure = when {
    httpError == null -> ProfileFailure.NOT_THERE
    httpError.cause is IOException -> ProfileFailure.NO_CONNECTION
    status == 403 || status == 404 -> ProfileFailure.NOT_THERE
    else -> ProfileFailure.OTHER
}

/** Shown in place of "last seen" when Grindr couldn't load a profile; that text wraps to more lines. */
internal fun profileNotLoadedText(failure: ProfileFailure): String = when (failure) {
    ProfileFailure.NOT_THERE -> "Couldn't load this profile. They may have blocked you or closed their account."
    ProfileFailure.NO_CONNECTION -> "Couldn't load this profile. Check your connection."
    ProfileFailure.OTHER -> "Couldn't load this profile. Try again later."
}

/**
 * Remembers why Grindr's latest lookup of a profile failed: a page itself only knows that it did. Grindr makes one
 * and the same exception for every failed lookup, with the profile ids and the error in it.
 */
internal object ProfileFailures {
    private const val MAX_PROFILES = 200

    /** The latest failure per profile id, oldest first. */
    private val failures = LinkedHashMap<String, ProfileFailure>()

    fun start() {
        if (!GrindrNames.has(K.PROFILE_UNAVAILABLE)) return
        GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_UNAVAILABLE)).hookConstructor(HookStage.AFTER) { param ->
            // Never into Grindr's own lookup: without a note [of] falls back to the connection's state.
            runCatching {
                val ids = param.args().firstNotNullOfOrNull { it as? List<*> } ?: return@hookConstructor
                val httpError = (param.nullableThisObject() as Throwable).cause
                val failure = profileFailure(httpError, httpError?.let(::statusOf))
                synchronized(failures) {
                    for (id in ids.filterIsInstance<String>()) {
                        failures.remove(id)
                        failures[id] = failure
                    }
                    while (failures.size > MAX_PROFILES) failures.remove(failures.keys.first())
                }
            }
        }
    }

    fun of(profileId: String): ProfileFailure =
        synchronized(failures) { failures[profileId] }
            ?: if (phoneIsOffline()) ProfileFailure.NO_CONNECTION else ProfileFailure.NOT_THERE

    private fun statusOf(httpError: Throwable): Int? =
        if (!GrindrNames.has(K.NETWORK_HTTP_ERROR_STATUS)) null
        else runCatching { callMethod(httpError, GrindrNames.name(K.NETWORK_HTTP_ERROR_STATUS)) as? Int }.getOrNull()

    private fun phoneIsOffline(): Boolean = runCatching {
        val manager = GrindrPlus.context.getSystemService(ConnectivityManager::class.java)
        manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
    }.getOrDefault(false)
}
