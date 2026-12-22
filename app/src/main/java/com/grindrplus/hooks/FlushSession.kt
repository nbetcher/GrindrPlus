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

        /** Grindr's own "every optional input at its default" marker for the (name, int) constructor. */
        private const val ALL_DEFAULTS = 6

        /**
         * Builds the "join previous or run" refresh request with just a name, as Grindr itself does.
         * 26.0.1 has a constructor that takes only the name; that one is used whenever it exists, so 26.0.1 is
         * unchanged. Newer builds (26.28.0) have only (name, int), where the int is the compiler's "inputs left at
         * their default" marker; every one of Grindr's own calls passes 6 there (all optional inputs at their defaults).
         */
        private fun newJoinPreviousOrRun(paramClass: Class<*>, name: String): Any {
            paramClass.constructors.firstOrNull { it.parameterTypes.contentEquals(arrayOf(String::class.java)) }
                ?.let { return it.newInstance(name) }
            val withDefaults = paramClass.constructors.firstOrNull {
                it.parameterTypes.contentEquals(arrayOf(String::class.java, Int::class.javaPrimitiveType))
            } ?: throw NoSuchMethodException("no refresh request constructor that takes a name")
            return withDefaults.newInstance(name, ALL_DEFAULTS)
        }

        fun refresh() {
            val useCases = refreshSessionUseCases
            if (useCases == null) {
                Logger.e("FlushSession: RefreshSessionUseCases not captured yet.")
                showNotRefreshed()
                return
            }

            GrindrPlus.executeAsync {
                try {
                    val paramClass = GrindrPlus.classLoader.loadClass(CLASS_JOIN_PREVIOUS_OR_RUN)
                    val paramInstance = newJoinPreviousOrRun(paramClass, "TeleportRefresh")

                    val result = XposedHelpers.callMethod(
                        useCases, METHOD_EXECUTE, paramInstance
                    ) as Boolean

                    Logger.i("FlushSession: refresh result=$result")
                    if (!result) showNotRefreshed()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // XposedHelpers wraps Grindr's own errors in Errors (InvocationTargetError),
                    // which a catch of Exception would let through to crash Grindr.
                    Logger.e("FlushSession: failed — ${t.cause?.message ?: t.message}")
                    showNotRefreshed()
                }
            }
        }

        /** Only a failure is reported here: the caller already says what was changed. */
        private fun showNotRefreshed() = GrindrPlus.showToast(
            Toast.LENGTH_LONG,
            "Grindr couldn't be refreshed yet. Pull down on the grid to use the new place."
        )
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