package com.grindrplus.hooks.calls

/**
 * Finds which part of Grindr called a method, from the call stack.
 *
 * Frames from Java, Android, Kotlin, the hook framework and this mod are not Grindr's own code and are skipped,
 * as is the class whose method is being checked. The first frame left is Grindr's caller.
 */
object CallerCheck {
    private val NOT_GRINDR = listOf(
        "java.", "javax.", "jdk.", "sun.", "libcore.", "dalvik.", "android.", "androidx.", "com.android.",
        "kotlin.", "kotlinx.", "de.robv.", "org.lsposed.", "io.github.libxposed.", "LSPHooker", "com.grindrplus.",
    )

    /** The first class name in [frames] (closest call first) that is Grindr's own code and not [skip]; else null. */
    fun nearestGrindrCaller(frames: List<String>, skip: String): String? =
        frames.firstOrNull { c -> c != skip && NOT_GRINDR.none { c.startsWith(it) } }

    /** The same, read from the current thread's call stack. */
    fun nearestGrindrCaller(skip: String): String? =
        nearestGrindrCaller(Thread.currentThread().stackTrace.map { it.className }, skip)
}
