package com.grindrplus.core.connections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class DelaySeedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun asset(seed: Long): (String) -> InputStream? = { name ->
        if (name == DelaySeed.BAKED_ASSET)
            ByteArrayInputStream(DelaySeed.formatSeed(seed).toByteArray(Charsets.UTF_8))
        else null
    }

    private val noAsset: (String) -> InputStream? = { null }

    @Test
    fun formatSeed_parseSeed_roundTrip() {
        for (seed in listOf(0L, 1L, -1L, Long.MAX_VALUE, Long.MIN_VALUE, 0x0123456789abcdefL)) {
            val text = DelaySeed.formatSeed(seed)
            assertEquals(16, text.length)
            assertEquals(seed, DelaySeed.parseSeed(text))
        }
    }

    @Test
    fun parseSeed_acceptsPrefixAndShortHex_rejectsJunk() {
        assertEquals(0x1aL, DelaySeed.parseSeed("0x1a"))
        assertEquals(0xffL, DelaySeed.parseSeed("  ff \n"))
        assertNull(DelaySeed.parseSeed(""))
        assertNull(DelaySeed.parseSeed("   "))
        assertNull(DelaySeed.parseSeed("nothex"))
    }

    @Test
    fun bakedSeed_readsAsset_sameSeedEachTime() {
        val seed = 0x00000000deadbeefL
        assertEquals(seed, DelaySeed.bakedSeed(asset(seed)))
        // Same baked value → same install seed → same place factors.
        val a = DelaySeed.bakedSeed(asset(seed))!!
        val b = DelaySeed.bakedSeed(asset(seed))!!
        assertEquals(
            HumanDelay.placeFactor(a, "serverCall.space"),
            HumanDelay.placeFactor(b, "serverCall.space"),
            0.0,
        )
    }

    @Test
    fun bakedSeed_absent_isNull() {
        assertNull(DelaySeed.bakedSeed(noAsset))
    }

    @Test
    fun fileSeed_generatesThenReuses_stableAcrossCalls() {
        val dir = tmp.newFolder("files")
        var generated = 0
        val gen = { generated++; 0x12345678L + generated }
        val first = DelaySeed.fileSeed(dir, gen)
        assertNotNull(first)
        // The file now exists and is reused: the generator is never called again.
        repeat(5) { assertEquals(first, DelaySeed.fileSeed(dir, gen)) }
        assertEquals(1, generated)
        assertTrue(File(dir, DelaySeed.SEED_FILE).isFile)
    }

    @Test
    fun resolve_prefersBakedOverFile() {
        val dir = tmp.newFolder("files")
        val bakedSeedValue = 0x1111111111111111L
        val fileSeedValue = 0x2222222222222222L
        val resolved = DelaySeed.resolve(asset(bakedSeedValue), dir, { fileSeedValue })
        assertEquals(bakedSeedValue, resolved)
        // The baked path is used, so no seed file is written.
        assertTrue(!File(dir, DelaySeed.SEED_FILE).exists())
    }

    @Test
    fun resolve_fallsBackToFileWhenNoAsset() {
        val dir = tmp.newFolder("files")
        val fileSeedValue = 0x3333333333333333L
        assertEquals(fileSeedValue, DelaySeed.resolve(noAsset, dir, { fileSeedValue }))
        // The reused file keeps it stable even if a different random would be generated.
        assertEquals(fileSeedValue, DelaySeed.resolve(noAsset, dir, { 0x4444444444444444L }))
    }

    @Test
    fun fileSeed_anotherProcessFirst_usesItsSeed() {
        val dir = tmp.newFolder("files")
        val theirs = 0x5555555555555555L
        // Another Grindr process writes the seed file while this one is making its own.
        val gen = {
            File(dir, DelaySeed.SEED_FILE).writeText(DelaySeed.formatSeed(theirs))
            0x6666666666666666L
        }
        assertEquals(theirs, DelaySeed.fileSeed(dir, gen))
        assertEquals(theirs, DelaySeed.parseSeed(File(dir, DelaySeed.SEED_FILE).readText()))
        // No temp files are left behind.
        assertEquals(listOf(DelaySeed.SEED_FILE), dir.list()!!.toList())
    }

    @Test
    fun fileSeed_invalidFileIsReplaced() {
        val dir = tmp.newFolder("files")
        File(dir, DelaySeed.SEED_FILE).writeText("not a seed")
        val fresh = 0x7777777777777777L
        assertEquals(fresh, DelaySeed.fileSeed(dir, { fresh }))
        assertEquals(fresh, DelaySeed.parseSeed(File(dir, DelaySeed.SEED_FILE).readText()))
    }
}
