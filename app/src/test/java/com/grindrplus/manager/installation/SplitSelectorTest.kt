package com.grindrplus.manager.installation

import com.grindrplus.manager.installation.steps.SplitSelector
import com.grindrplus.tools.common.BundleRejected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SplitSelectorTest {
    private fun splitsOf(vararg names: String?): Map<String, String?> =
        names.associate { (if (it == null) "base.apk" else "split_$it.apk") to it }

    @Test
    fun keepsMatchingAbiDensityAndAllLanguages() {
        val splits = splitsOf(
            null, "config.arm64_v8a", "config.armeabi_v7a", "config.x86_64",
            "config.xxhdpi", "config.xhdpi", "config.de", "config.ja",
        )
        val kept = SplitSelector.keep(splits, listOf("arm64-v8a", "armeabi-v7a"), 480)
        assertEquals(
            listOf(
                "base.apk",
                "split_config.arm64_v8a.apk",
                "split_config.de.apk",
                "split_config.ja.apk",
                "split_config.xxhdpi.apk",
            ),
            kept,
        )
    }

    @Test
    fun nearestLargerDensity() {
        val splits = splitsOf(null, "config.xhdpi", "config.xxxhdpi")
        val kept = SplitSelector.keep(splits, listOf("arm64-v8a"), 400)
        assertEquals(listOf("base.apk", "split_config.xxxhdpi.apk"), kept)
    }

    @Test
    fun noMatchingAbiIsRefused() {
        val splits = splitsOf(null, "config.x86_64")
        val e = assertThrows(BundleRejected::class.java) {
            SplitSelector.keep(splits, listOf("arm64-v8a"), 480)
        }
        assertEquals("This Grindr download has no part for this phone's processor", e.message)
    }
}
