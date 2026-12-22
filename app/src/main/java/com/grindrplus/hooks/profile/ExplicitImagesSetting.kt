package com.grindrplus.hooks.profile

import android.os.SystemClock
import com.grindrplus.GrindrPlus
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.hooks.FeatureGranting
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.SuspendRewrites
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.getStaticObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * With the "Right Now explicit images" flag on (Feature granting forces it), Grindr draws no profile page before
 * the server has answered a request for the account settings, again for every page. Here the setting's flow gives
 * the value Grindr already holds first, so a page never waits, and the settings are loaded once in the background.
 */
internal object ExplicitImagesSetting {
    private val needed = listOf(
        K.EXPLICIT_IMAGES_USE_CASE,
        K.EXPLICIT_IMAGES_USE_CASE_FLOW,
        K.EXPLICIT_IMAGES_USE_CASE_REPOSITORY,
        K.EXPLICIT_IMAGES_REPOSITORY,
        K.EXPLICIT_IMAGES_REPOSITORY_KNOWN,
        K.EXPLICIT_IMAGES_SETTINGS,
        K.CTOR_EXPLICIT_IMAGES_SETTINGS_VIEW_RIGHT_NOW_NSFW,
        K.LIB_KOTLINX_FLOW_KT,
        K.LIB_KOTLINX_FLOW_KT_FIRST,
        K.LIB_KOTLINX_FLOW_KT_ON_START,
    )

    private val gate = SettingsLoadGate(clock = { SystemClock.elapsedRealtime() })
    private val errorLogged = AtomicBoolean(false)

    /** Where Grindr keeps the value it knows, one per account. */
    private val knownValues = HashMap<String, Any>()

    /** True when the server's answer itself is seen; Grindr hides a failed load from whoever waits for it. */
    @Volatile
    private var seesAnswers = false

    fun start() {
        val missing = needed.filterNot { GrindrNames.has(it) }
        if (missing.isNotEmpty()) {
            Logger.i("Profile pages keep waiting for the explicit-images setting: names missing on this Grindr version", LogSource.HOOK, FeatureGranting.NAME)
            return
        }
        val flows = Flows()
        shareKnownValue()
        watchAnswers()
        GrindrPlus.loadClass(GrindrNames.name(K.EXPLICIT_IMAGES_USE_CASE))
            .hook(GrindrNames.name(K.EXPLICIT_IMAGES_USE_CASE_FLOW), HookStage.AFTER) { param ->
                try {
                    val original = param.getResult() ?: return@hook
                    val useCase = param.nullableThisObject() ?: return@hook
                    param.setResult(flows.knownValueFirst(useCase, original))
                } catch (t: Throwable) {
                    logOnce(t) // Grindr's own flow stays.
                }
            }
    }

    /**
     * Grindr makes a new settings repository for every screen, and each starts at "off" until its own request is
     * answered. All of one account's repositories get the same value holder here, so what one screen loaded or the
     * user switched is known to every page after it.
     */
    private fun shareKnownValue() {
        val field = GrindrNames.name(K.EXPLICIT_IMAGES_REPOSITORY_KNOWN)
        GrindrPlus.loadClass(GrindrNames.name(K.EXPLICIT_IMAGES_REPOSITORY)).hookConstructor(HookStage.AFTER) { param ->
            try {
                val account = accountNow() ?: return@hookConstructor
                val repository = param.nullableThisObject() ?: return@hookConstructor
                val own = getObjectField(repository, field) ?: return@hookConstructor
                val shared = synchronized(knownValues) { knownValues.getOrPut(account) { own } }
                if (shared !== own) setObjectField(repository, field, shared)
            } catch (t: Throwable) {
                logOnce(t) // This screen keeps its own.
            }
        }
    }

    /** Notes when the account settings arrive where every page of the account sees them, whoever asked for them. */
    private fun watchAnswers() {
        if (!GrindrNames.has(K.EXPLICIT_IMAGES_LOAD) || !GrindrNames.has(K.RETROFIT_RESULT_SUCCESS)) return
        try {
            val success = GrindrPlus.loadClass(GrindrNames.name(K.RETROFIT_RESULT_SUCCESS))
            val repositoryType = GrindrPlus.loadClass(GrindrNames.name(K.EXPLICIT_IMAGES_REPOSITORY))
            GrindrPlus.loadClass(GrindrNames.name(K.EXPLICIT_IMAGES_LOAD))
                .hook("invokeSuspend", HookStage.BEFORE) { param ->
                    if (!success.isInstance(param.args().getOrNull(0))) return@hook
                    try {
                        val load = param.nullableThisObject() ?: return@hook
                        val repository = load.javaClass.declaredFields.filter { it.type == repositoryType }
                            .firstNotNullOfOrNull { it.isAccessible = true; it.get(load) }
                        val account = accountNow()
                        // A repository made before the login keeps the answer to itself: that doesn't count.
                        if (repository != null && hasSharedValue(repository, account)) gate.loaded(account)
                    } catch (t: Throwable) {
                        logOnce(t)
                    }
                }
            seesAnswers = true
        } catch (t: Throwable) {
            logOnce(t)
        }
    }

    private fun hasSharedValue(repository: Any, account: String?): Boolean {
        val held = getObjectField(repository, GrindrNames.name(K.EXPLICIT_IMAGES_REPOSITORY_KNOWN))
        return held != null && held === synchronized(knownValues) { knownValues[account] }
    }

    private fun accountNow(): String? = GrindrPlus.myProfileId.takeIf { it.isNotEmpty() }

    private fun logOnce(t: Throwable) {
        if (errorLogged.compareAndSet(false, true)) {
            Logger.w("Explicit-images setting: ${t.javaClass.simpleName}: ${t.message}", LogSource.HOOK, FeatureGranting.NAME)
        }
    }

    /** Grindr's copy of Kotlin's flow types. */
    private class Flows {
        private val flowType = GrindrPlus.loadClass("kotlinx.coroutines.flow.Flow")
        private val function2 = GrindrPlus.loadClass("kotlin.jvm.functions.Function2")
        private val continuation = GrindrPlus.loadClass("kotlin.coroutines.Continuation")
        private val emptyContext =
            getStaticObjectField(GrindrPlus.loadClass("kotlin.coroutines.EmptyCoroutineContext"), "INSTANCE")
        private val emit: Method = GrindrPlus.loadClass("kotlinx.coroutines.flow.FlowCollector")
            .getMethod("emit", Any::class.java, continuation)
        private val flowKt = GrindrPlus.loadClass(GrindrNames.name(K.LIB_KOTLINX_FLOW_KT))
        private val onStart: Method =
            flowKt.getMethod(GrindrNames.name(K.LIB_KOTLINX_FLOW_KT_ON_START), flowType, function2)
        private val first: Method =
            flowKt.getMethod(GrindrNames.name(K.LIB_KOTLINX_FLOW_KT_FIRST), flowType, continuation)
        private val newSettings = GrindrPlus.loadClass(GrindrNames.name(K.EXPLICIT_IMAGES_SETTINGS))
            .declaredConstructors
            .single { c -> c.parameterTypes.all { it == Boolean::class.javaObjectType } }
            .apply { isAccessible = true }
        private val valueIndex = GrindrNames.arg(K.CTOR_EXPLICIT_IMAGES_SETTINGS_VIEW_RIGHT_NOW_NSFW)

        /** A flow like [original] (same class) that gives the value Grindr already holds before anything else. */
        fun knownValueFirst(useCase: Any, original: Any): Any {
            val type = original.javaClass
            val inner = type.declaredFields.single { it.type == flowType }.apply { isAccessible = true }.get(original)
                ?: error("no inner flow")
            val wrap = type.declaredConstructors
                .single { it.parameterTypes.size == 1 && it.parameterTypes[0] == flowType }
                .apply { isAccessible = true }
            val repository = getObjectField(useCase, GrindrNames.name(K.EXPLICIT_IMAGES_USE_CASE_REPOSITORY))
            val stored = getObjectField(repository, GrindrNames.name(K.EXPLICIT_IMAGES_REPOSITORY_KNOWN))
            return wrap.newInstance(onStart.invoke(null, inner, emitKnown(stored, inner)))
        }

        private fun emitKnown(stored: Any, inner: Any): Any =
            proxy(function2) { args ->
                val value = try {
                    settingsWith(callMethod(stored, "getValue") == true)
                } catch (t: Throwable) {
                    logOnce(t)
                    return@proxy null // Nothing extra: the reader gets Grindr's own values.
                }
                try {
                    emit.invoke(args[0], value, args[1])
                } catch (e: InvocationTargetException) {
                    // A page stops at the first value this way, so Grindr's own load never starts for it.
                    loadInBackground(inner)
                    throw e.targetException
                }
            }

        private fun settingsWith(viewRightNowNsfw: Boolean): Any {
            val values = arrayOfNulls<Any>(newSettings.parameterTypes.size)
            values[valueIndex] = viewRightNowNsfw
            return newSettings.newInstance(*values)
        }

        /** Grindr's own load, away from the page. Its answer lands where [emitKnown] reads the value. */
        private fun loadInBackground(inner: Any) {
            val account = accountNow()
            if (!gate.start(account)) return
            GrindrPlus.executeAsync {
                try {
                    val waiter = proxy(continuation) { args ->
                        // One input: the answer (resumeWith). None: the context.
                        if (args.isEmpty()) {
                            emptyContext
                        } else {
                            ended(account, args[0])
                            null
                        }
                    }
                    val answer = first.invoke(null, inner, waiter)
                    if (answer == null || !SuspendRewrites.isSuspended(answer)) ended(account, answer)
                } catch (t: Throwable) {
                    gate.finished(account)
                    logOnce((t as? InvocationTargetException)?.targetException ?: t)
                }
            }
        }

        private fun ended(account: String?, answer: Any?) {
            gate.finished(account)
            val failed = answer?.javaClass?.name == "kotlin.Result\$Failure"
            // Without a view of the server's answer, a load that ended without an error counts as done.
            if (!seesAnswers && !failed && account == accountNow()) gate.loaded(account)
        }

        private fun proxy(type: Class<*>, onCall: (Array<out Any?>) -> Any?): Any =
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                if (method.declaringClass == Any::class.java) {
                    when (method.name) {
                        "equals" -> self === args?.getOrNull(0)
                        "hashCode" -> System.identityHashCode(self)
                        else -> "GrindrPlus explicit-images setting"
                    }
                } else {
                    onCall(args ?: emptyArray<Any?>())
                }
            }
    }
}
