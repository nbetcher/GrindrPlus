package com.grindrplus.utils

import java.lang.reflect.Modifier

/**
 * Grindr's own `kotlin.Unit` instance, or null if it can't be found. Grindr ships its own copy of Kotlin, so the
 * mod's `Unit` is a different class; a hook that answers "done" for one of Grindr's suspend calls must return this
 * one. Loads the class through [classLoader] without running its set-up code, then returns its one static field
 * whose type is the class itself (found by shape, not by field name, since the name differs between versions).
 * Never throws.
 */
fun grindrUnit(classLoader: ClassLoader): Any? = try {
    val cls = Class.forName("kotlin.Unit", false, classLoader)
    val field = cls.declaredFields.singleOrNull { Modifier.isStatic(it.modifiers) && it.type == cls }
    field?.let {
        it.isAccessible = true
        it.get(null)
    }
} catch (t: Throwable) {
    null
}
