package com.grindrplus.utils

import com.grindrplus.GrindrPlus
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

object RetrofitUtils {
    // Looked up when used: the name table is installed after this object is created.
    val FAIL_CLASS_NAME get() = GrindrNames.name(K.RETROFIT_RESULT_FAIL) // search for '"Fail(failValue="'
    val SUCCESS_CLASS_NAME get() = GrindrNames.name(K.RETROFIT_RESULT_SUCCESS) // search for '"Success(successValue="'
    val SUCCESS_VALUE_NAME get() = GrindrNames.name(K.RETROFIT_RESULT_SUCCESS_VALUE) // probably the only field in the success class
    val FAIL_VALUE_NAME get() = GrindrNames.name(K.RETROFIT_RESULT_FAIL_VALUE) // probably the only field in the fail class
    const val RETROFIT_NAME = "retrofit2.Retrofit"

    fun findPOSTMethod(clazz: Class<*>, value: String): Method? {
        return clazz.declaredMethods.find { method ->
            method.annotations.any {
                it.annotationClass.java.name == "retrofit2.http.POST"
                        && callMethod(it, "value") == value
            }
        }
    }

    fun Method.isPOST(value: String): Boolean {
        return this.annotations.any {
            it.annotationClass.java.name == "retrofit2.http.POST"
                    && callMethod(it, "value") == value
        }
    }

    fun Method.isDELETE(value: String): Boolean {
        return this.annotations.any {
            it.annotationClass.java.name == "retrofit2.http.DELETE"
                    && callMethod(it, "value") == value
        }
    }

    fun Method.isGET(value: String): Boolean {
        return this.annotations.any {
            it.annotationClass.java.name == "retrofit2.http.GET"
                    && callMethod(it, "value") == value
        }
    }

    fun Method.isPUT(value: String): Boolean {
        return this.annotations.any {
            it.annotationClass.java.name == "retrofit2.http.PUT"
                    && callMethod(it, "value") == value
        }
    }

    fun Any.isFail(): Boolean {
        return javaClass.name == FAIL_CLASS_NAME
    }

    fun Any.isSuccess(): Boolean {
        return javaClass.name == SUCCESS_CLASS_NAME
    }

    fun Any.isResult(): Boolean {
        return isSuccess() || isFail()
    }

    fun Any.getSuccessValue(): Any {
        return getObjectField(this, SUCCESS_VALUE_NAME)
    }

    fun Any.getFailValue(): Any {
        return getObjectField(this, FAIL_VALUE_NAME)
    }

    fun createSuccess(value: Any): Any {
        val successClass = GrindrPlus.loadClass(SUCCESS_CLASS_NAME)
        return successClass.constructors.first().newInstance(value)
    }

    /**
     * Wraps a Retrofit service so the [blockedMethods] answer `Success(Unit)` without reaching
     * the server; every other call goes through unchanged. Matching is by [Method], so other
     * methods that happen to share a (short, obfuscated) name are not affected.
     * With nothing to block (e.g. the endpoint wasn't found), the service is returned unwrapped.
     */
    fun createServiceProxy(
        originalService: Any,
        serviceClass: Class<*>,
        blockedMethods: Collection<Method>
    ): Any {
        if (blockedMethods.isEmpty()) return originalService
        val blocked = blockedMethods.toHashSet()
        val invocationHandler = Proxy.getInvocationHandler(originalService)
        val successConstructor =
            GrindrPlus.loadClass(SUCCESS_CLASS_NAME).constructors.firstOrNull()
                ?: return originalService
        return Proxy.newProxyInstance(
            originalService.javaClass.classLoader,
            arrayOf(serviceClass)
        ) { proxy, method, args ->
            if (method in blocked) {
                successConstructor.newInstance(Unit)
            } else {
                invocationHandler.invoke(proxy, method, args)
            }
        }
    }

    /**
     * The retrofit methods are suspend funs (use continuations) and therefore will sometimes
     * return COROUTINE_SUSPENDED constant instead of the actual result. The coroutine
     * case is handled by [withSuspendResult], so don't add isResult() early-return
     * guards here — they prevent the continuation from being hooked.
     *
     * [invoke] always gets a non-null `args` (empty for methods without arguments) and is
     * never called for `equals`/`hashCode`/`toString`, which the proxy answers itself.
     * [withSuspendResult] only works when called (directly) from inside [invoke].
     */
    fun hookService(
        serviceClass: Class<*>,
        invoke: (originalHandler: InvocationHandler, proxy: Any, method: Method, args: Array<Any?>) -> Any?
    ) {
        GrindrPlus.loadClass(RETROFIT_NAME)
            .hook("create", HookStage.AFTER) { param ->
                val serviceInstance = param.getResult()
                if (serviceInstance != null && serviceClass.isAssignableFrom(serviceInstance.javaClass)) {
                    val invocationHandler = Proxy.getInvocationHandler(serviceInstance)
                    param.setResult(Proxy.newProxyInstance(
                        serviceInstance.javaClass.classLoader,
                        arrayOf(serviceClass)
                    ) { proxy, method, args ->
                        val safeArgs: Array<Any?> = args ?: emptyArray()
                        if (method.declaringClass == Any::class.java) {
                            objectMethod(proxy, serviceClass, method, safeArgs)
                        } else {
                            SuspendRewrites.track(safeArgs) {
                                invoke(invocationHandler, proxy, method, safeArgs)
                            }
                        }
                    })
                }
            }
    }

    /** `equals`, `hashCode` and `toString` of a service proxy, answered without the network handler. */
    private fun objectMethod(proxy: Any, serviceClass: Class<*>, method: Method, args: Array<Any?>): Any? =
        when (method.name) {
            "equals" -> proxy === args.getOrNull(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "GrindrPlus proxy for ${serviceClass.name}"
            else -> null
        }
}
