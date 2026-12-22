package com.grindrplus.core

import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.findClass

class InstanceManager(private val classLoader: ClassLoader) {
    // One lock for both maps, never held while a callback runs: whichever of "object built" and
    // "callback set" comes second sees the other and runs the callback, exactly once.
    private val lock = Any()
    private val instances = mutableMapOf<String, Any>()
    private val callbacks = mutableMapOf<String, ((Any) -> Unit)?>()

    fun hookClassConstructors(vararg classNames: String) {
        classNames.forEach { className ->
            val clazz = findClass(className, classLoader)
            clazz.hookConstructor(HookStage.AFTER) { param ->
                val instance = param.thisObject()
                val callback = synchronized(lock) {
                    instances[className] = instance
                    callbacks[className]
                }
                callback?.invoke(instance)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getInstance(className: String): T? {
        return synchronized(lock) { instances[className] } as? T
    }

    fun setCallback(className: String, callback: ((Any) -> Unit)?) {
        val known = synchronized(lock) {
            callbacks[className] = callback
            instances[className]
        }
        if (known != null) callback?.invoke(known)
    }
}
