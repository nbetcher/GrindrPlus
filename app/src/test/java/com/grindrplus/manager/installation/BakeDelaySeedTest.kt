package com.grindrplus.manager.installation

import com.grindrplus.core.connections.DelaySeed
import com.grindrplus.manager.installation.steps.BakeDelaySeedStep
import com.grindrplus.tools.common.TestApks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BakeDelaySeedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val code = 149389L
    private val name = "26.0.1"

    @Test
    fun addsSeedAsset() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", versionName = name, versionCode = code)
        val seed = 0x0123456789abcdefL

        BakeDelaySeedStep.bake(folder, seed)

        assertEquals(seed, BakeDelaySeedStep.bakedSeedOf(base))
        // Only base.apk is left: the temp file is gone.
        assertEquals(listOf("base.apk"), folder.list()!!.sorted())
    }

    @Test
    fun bakedSeedOf_absent_isNull() {
        val folder = tmp.newFolder("splitApks")
        val base = TestApks.build(folder, "base.apk", versionName = name, versionCode = code)
        assertNull(BakeDelaySeedStep.bakedSeedOf(base))
    }

    @Test
    fun reuse_readsExistingAppsBakedValue() {
        // Stand in for an already-installed app whose base.apk already carries the seed.
        val folder = tmp.newFolder("installed")
        val seed = -0x0123456789abcdefL
        val installed = TestApks.build(
            folder, "base.apk", versionName = name, versionCode = code,
            extraAssets = mapOf(DelaySeed.BAKED_ASSET to DelaySeed.formatSeed(seed).toByteArray(Charsets.UTF_8)),
        )
        assertEquals(seed, BakeDelaySeedStep.bakedSeedOf(installed))
    }

    @Test
    fun resolveSeed_reusesInstalledSeedFirst() {
        var stored: Long? = 0x99L
        val seed = BakeDelaySeedStep.resolveSeed(
            installedSeed = 0x7L,
            storedSeed = { stored },
            storeSeed = { stored = it },
            newRandomSeed = { 0x5L },
        )
        assertEquals(0x7L, seed)
        // Reuse must not touch the stored value.
        assertEquals(0x99L, stored)
    }

    @Test
    fun resolveSeed_installedSeedIsStoredWhenManagerHasNone() {
        var stored: Long? = null
        val seed = BakeDelaySeedStep.resolveSeed(
            installedSeed = 0x7L,
            storedSeed = { stored },
            storeSeed = { stored = it },
            newRandomSeed = { 0x5L },
        )
        assertEquals(0x7L, seed)
        // The manager lost its own seed: it takes over the installed one, so later clones share it.
        assertEquals(0x7L, stored)
    }

    @Test
    fun resolveSeed_usesStoredWhenNotInstalled() {
        var stored: Long? = 0x42L
        val seed = BakeDelaySeedStep.resolveSeed(
            installedSeed = null,
            storedSeed = { stored },
            storeSeed = { stored = it },
            newRandomSeed = { 0x5L },
        )
        assertEquals(0x42L, seed)
    }

    @Test
    fun resolveSeed_generatesAndStoresWhenNone() {
        var stored: Long? = null
        val seed = BakeDelaySeedStep.resolveSeed(
            installedSeed = null,
            storedSeed = { stored },
            storeSeed = { stored = it },
            newRandomSeed = { 0x5L },
        )
        assertEquals(0x5L, seed)
        assertEquals(0x5L, stored)
    }
}
