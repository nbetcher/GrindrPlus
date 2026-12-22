package com.grindrplus.manager.installation

import com.grindrplus.manager.installation.steps.CheckAndroidVersionStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CheckAndroidVersionTest {
    @Test
    fun patchingNeedsAndroid9() {
        val message = "GrindrPlus can only patch Grindr on Android 9 or newer."
        assertEquals(message, CheckAndroidVersionStep.problem(27, null, patched = true))
        assertEquals(message, CheckAndroidVersionStep.problem(27, 26, patched = true))
        assertNull(CheckAndroidVersionStep.problem(28, 26, patched = true))
        // A clone without LSPatch keeps Grindr's own limit.
        assertNull(CheckAndroidVersionStep.problem(27, 26, patched = false))
    }

    @Test
    fun grindrsOwnLimitCounts() {
        assertEquals(
            "This Grindr needs Android 12L or newer. This phone has Android 11.",
            CheckAndroidVersionStep.problem(30, 32, patched = true),
        )
        assertEquals(
            "This Grindr needs Android 14 or newer. This phone has Android 13.",
            CheckAndroidVersionStep.problem(33, 34, patched = false),
        )
        assertNull(CheckAndroidVersionStep.problem(32, 32, patched = true))
    }
}
