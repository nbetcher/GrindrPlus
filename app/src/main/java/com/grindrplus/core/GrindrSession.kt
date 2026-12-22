package com.grindrplus.core

import com.grindrplus.GrindrPlus
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField

/**
 * What Grindr itself knows about the account in use, read at the moment it is needed. Grindr keeps one
 * session object for the whole process, so an answer kept from earlier would still be the previous
 * account's after a logout or an account switch.
 */
object GrindrSession {
    /** The profile id logged in right now, or null when logged out or not known. Never throws. */
    fun ownProfileId(): String? = try {
        if (!GrindrNames.has(K.USERSESSION_USER_SESSION_OWN_PROFILE_ID)) {
            null
        } else {
            current()
                ?.let { callMethod(it, GrindrNames.name(K.USERSESSION_USER_SESSION_OWN_PROFILE_ID)) as? String }
                ?.takeIf { (it.toLongOrNull() ?: 0) > 0 } // "0" while logged out
        }
    } catch (t: Throwable) {
        Logger.d("Can't read the own profile id: ${t.message}", LogSource.MODULE)
        null
    }

    /**
     * The login token in use right now, or null when there is none. Never throws; never log the result.
     * Read through its getter on older Grindr, straight from the field where newer Grindr removed the getter.
     */
    fun loginToken(session: Any? = current()): String? = try {
        val flow = when {
            session == null -> null
            GrindrNames.has(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW) ->
                callMethod(session, GrindrNames.name(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW))
            GrindrNames.has(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW_FIELD) ->
                getObjectField(session, GrindrNames.name(K.USERSESSION_USER_SESSION_AUTH_TOKEN_FLOW_FIELD))
            else -> null
        }
        flow?.let { callMethod(it, "getValue") as? String }?.takeIf { it.isNotEmpty() }
    } catch (t: Throwable) {
        Logger.w("Can't read the login token: ${t.javaClass.simpleName}", LogSource.MODULE)
        null
    }

    private fun current(): Any? = try {
        GrindrPlus.instanceManager.getInstance<Any>(GrindrPlus.userSession)
    } catch (_: Throwable) {
        null // Start-up hasn't got that far, or this Grindr version has no name for it.
    }
}
