package com.grindrplus.hooks.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallerCheckTest {
    @Test
    fun firstGrindrFrameIsTheCaller() {
        val frames = listOf("java.lang.Thread", "com.grindrplus.x", "de.robv.y", "LSPHooker_1", "xte", "wq6", "kotlin.z")
        assertEquals("wq6", CallerCheck.nearestGrindrCaller(frames, skip = "xte"))
    }

    @Test
    fun modAndFrameworkFramesAreSkipped() {
        val frames = listOf(
            "dalvik.system.VMStack", "java.lang.Thread", "com.grindrplus.hooks.EmptyCalls", "de.robv.android.xposed.X",
            "org.lsposed.lspd.Y", "io.github.libxposed.Z", "LSPHooker_", "android.os.Handler", "androidx.core.A",
            "com.android.internal.B", "kotlin.coroutines.C", "kotlinx.coroutines.D", "javax.E", "jdk.F", "sun.G",
            "libcore.H", "ys7",
        )
        assertEquals("ys7", CallerCheck.nearestGrindrCaller(frames, skip = "xte"))
    }

    @Test
    fun checkClassItselfIsSkipped() {
        val frames = listOf("xte", "xte", "wq6")
        assertEquals("wq6", CallerCheck.nearestGrindrCaller(frames, skip = "xte"))
    }

    @Test
    fun noGrindrFrameGivesNull() {
        val frames = listOf("java.lang.Thread", "com.grindrplus.x", "xte", "kotlin.z")
        assertNull(CallerCheck.nearestGrindrCaller(frames, skip = "xte"))
        assertNull(CallerCheck.nearestGrindrCaller(emptyList(), skip = "xte"))
    }
}
