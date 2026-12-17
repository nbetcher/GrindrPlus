package com.grindrplus.hooks

import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers
import kotlinx.coroutines.CancellationException

/**
 * Attempt to force a (POST /v8/sessions) after teleporting without dirty workarounds
 * Needed so cascade on Grindr's servers updates you at the new coordinates set
 */
class FlushSession : Hook("Flush session", "Allows instant session refresh after teleporting.") {
    companion object {
        var refreshSessionUseCases: Any? = null
        // Looked up when used: the name table is not installed yet when this class is loaded.
        private val CLASS_REFRESH_SESSION get() = GrindrNames.name(K.SESSION_REFRESH_SESSION_USE_CASES)
        //search RefreshSessionUseCases.Param.JoinPreviousOrRun
        private val CLASS_JOIN_PREVIOUS_OR_RUN get() = GrindrNames.name(K.SESSION_REFRESH_SESSION_PARAM_JOIN_PREVIOUS_OR_RUN)
        private val METHOD_EXECUTE get() = GrindrNames.name(K.SESSION_REFRESH_SESSION_USE_CASES_EXECUTE)

        fun refresh() {
            val useCases = refreshSessionUseCases
            if (useCases == null) {
                Logger.e("FlushSession: RefreshSessionUseCases not captured yet.")
                return
            }

            GrindrPlus.executeAsync {
                try {
                    val paramClass = GrindrPlus.classLoader.loadClass(CLASS_JOIN_PREVIOUS_OR_RUN)
                    val paramInstance = paramClass
                        .getConstructor(String::class.java)
                        .newInstance("TeleportRefresh")

                    val result = XposedHelpers.callMethod(
                        useCases, METHOD_EXECUTE, paramInstance
                    ) as Boolean

                    Logger.i("FlushSession: refresh result=$result")
                    GrindrPlus.showToast(Toast.LENGTH_SHORT, "Session flushed!")
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // XposedHelpers wraps Grindr's own errors in Errors (InvocationTargetError),
                    // which a catch of Exception would let through to crash Grindr.
                    Logger.e("FlushSession: failed — ${t.cause?.message ?: t.message}")
                }
            }
        }
    }

    override fun init() {
        try {
            val clazz = findClass(CLASS_REFRESH_SESSION)
            clazz.hookConstructor(HookStage.AFTER) { param ->
                refreshSessionUseCases = param.thisObject()
                Logger.i("FlushSession: captured RefreshSessionUseCases instance.")
            }
        } catch (t: Throwable) {
            Logger.e("FlushSession: failed to hook constructor — ${t.message}")
        }
    }
}