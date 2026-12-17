package com.grindrplus.manager

import com.grindrplus.core.SettingsSource
import com.grindrplus.manager.installation.steps.CheckStorageSpaceStep
import com.grindrplus.manager.settings.settingChangedMessage
import com.grindrplus.manager.settings.spoofFetchMessage
import com.grindrplus.manager.SpoofFetchOutcome
import com.grindrplus.manager.settings.validateDateFormat
import com.grindrplus.manager.settings.validateSpoofedVersionName
import com.grindrplus.manager.tasks.runGapScore
import com.grindrplus.manager.ui.compareVersionNames
import com.grindrplus.manager.ui.formatCalculatorResult
import com.grindrplus.manager.utils.AppCloneUtils
import com.grindrplus.manager.utils.StorageUtils
import com.grindrplus.manager.utils.extraCaAllowedFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagerPureLogicTest {

    // U77
    @Test
    fun calculatorShowsLargeWholeNumbersExactly() {
        assertEquals("9999800001", formatCalculatorResult(99999.0 * 99999.0))
        assertEquals("42", formatCalculatorResult(42.0))
        assertEquals("-7", formatCalculatorResult(-7.0))
        assertEquals("2.5", formatCalculatorResult(2.5))
        assertEquals("Infinity", formatCalculatorResult(Double.POSITIVE_INFINITY))
        assertEquals("NaN", formatCalculatorResult(Double.NaN))
    }

    @Test
    fun calculatorShowsNumbersBeyondLongWithoutOverflow() {
        val text = formatCalculatorResult(1e20)
        assertEquals("100000000000000000000", text)
    }

    // U70
    @Test
    fun versionsCompareByNumberNotText() {
        assertTrue(compareVersionNames("v5.0.10-26.0.1", "v5.0.9-26.0.1") > 0)
        assertTrue(compareVersionNames("v5.0.1-26.0.1", "v5.0.0-26.0.1") > 0)
        assertEquals(0, compareVersionNames("v5.0.1-26.0.1", "v5.0.1-26.0.1"))
        assertTrue(compareVersionNames("v5.0", "v5.0.1") < 0)
    }

    @Test
    fun newestVersionSortsFirst() {
        val sorted = listOf("v5.0.9-26.0.1", "v5.0.10-26.0.1", "v5.0.1-26.0.1")
            .sortedWith { a, b -> compareVersionNames(b, a) }
        assertEquals("v5.0.10-26.0.1", sorted.first())
    }

    // U75
    @Test
    fun gapsUpToOnePointThreeTimesTheIntervalAreOnTime() {
        val interval = 15 * 60 * 1000L
        assertEquals(1.0, runGapScore(interval, interval), 0.0)
        assertEquals(1.0, runGapScore(interval * 13 / 10, interval), 0.0)
        assertEquals(1.0, runGapScore(interval * 13 / 10 + 10_000, interval), 0.0)
        assertTrue(runGapScore(interval * 3, interval) < 1.0)
        assertTrue(runGapScore(interval * 3, interval) > 0.0)
    }

    // U74
    @Test
    fun cloneSuffixMustBeAValidPackagePart() {
        assertTrue(AppCloneUtils.isValidPackageSuffix("one"))
        assertTrue(AppCloneUtils.isValidPackageSuffix("my_clone"))
        assertTrue(AppCloneUtils.isValidPackageSuffix("work.two"))
        assertFalse(AppCloneUtils.isValidPackageSuffix("my clone"))
        assertFalse(AppCloneUtils.isValidPackageSuffix("my-clone"))
        assertFalse(AppCloneUtils.isValidPackageSuffix("clone."))
        assertFalse(AppCloneUtils.isValidPackageSuffix(".clone"))
        assertFalse(AppCloneUtils.isValidPackageSuffix("a..b"))
        assertFalse(AppCloneUtils.isValidPackageSuffix("_clone"))
        assertFalse(AppCloneUtils.isValidPackageSuffix(""))
    }

    // U61
    @Test
    fun cleanUpRecognisesZipBundlesAndMods() {
        assertEquals("v5.0.1-26.0.1", StorageUtils.installFileVersion("grindr-v5.0.1-26.0.1.zip"))
        assertEquals("custom", StorageUtils.installFileVersion("grindr-custom.zip"))
        assertEquals("old", StorageUtils.installFileVersion("grindr-old.xapk"))
        assertEquals("v5.0.1", StorageUtils.installFileVersion("mod-v5.0.1.zip"))
        assertNull(StorageUtils.installFileVersion("grindrplus.json"))
        assertNull(StorageUtils.installFileVersion("grindr-.zip"))
        assertNull(StorageUtils.installFileVersion("keystore.jks"))
    }

    // U66
    @Test
    fun storageNeedIsThreeMoreBundlesAndAtLeastTheMinimum() {
        val mb = 1024L * 1024
        assertEquals(CheckStorageSpaceStep.MIN_FREE_BYTES, CheckStorageSpaceStep.requiredFreeBytes(null))
        assertEquals(CheckStorageSpaceStep.MIN_FREE_BYTES, CheckStorageSpaceStep.requiredFreeBytes(10 * mb))
        assertEquals(450 * mb, CheckStorageSpaceStep.requiredFreeBytes(150 * mb))
        assertEquals(Long.MAX_VALUE, CheckStorageSpaceStep.requiredFreeBytes(Long.MAX_VALUE))
    }

    // U40
    @Test
    fun extraCertificateOnlyForItsOwnHost() {
        assertTrue(extraCaAllowedFor("api.estopia.net"))
        assertTrue(extraCaAllowedFor("API.Estopia.net."))
        assertFalse(extraCaAllowedFor("github.com"))
        assertFalse(extraCaAllowedFor("evil.api.estopia.net.example.com"))
        assertFalse(extraCaAllowedFor(null))
    }

    // U50
    @Test
    fun dateFormatMustBeUsableByJava() {
        assertNull(validateDateFormat("yyyy-MM-dd"))
        assertNull(validateDateFormat("dd/MM/yyyy"))
        assertNull(validateDateFormat("dd/MM/yyyy 'at' HH:mm"))
        assertNotNull(validateDateFormat("dd/MM/yyyy at HH:mm"))
        assertNotNull(validateDateFormat("MM/dd"))
        assertNotNull(validateDateFormat(""))
        assertNotNull(validateDateFormat("{yyyy-MM-dd"))
    }

    // U24
    @Test
    fun spoofedVersionNameIsNumbersAndDots() {
        assertNull(validateSpoofedVersionName("26.9.1"))
        assertNull(validateSpoofedVersionName(" 26.9.1 "))
        assertNull(validateSpoofedVersionName(""))
        assertNotNull(validateSpoofedVersionName("v26.9.1"))
        assertNotNull(validateSpoofedVersionName("26.25.0-rc1"))
        assertNotNull(validateSpoofedVersionName("26..1"))
        assertNotNull(validateSpoofedVersionName("26.9.1."))
    }

    // U68
    @Test
    fun settingChangeOnlyReportsSuccessWhenLive() {
        assertEquals("Setting updated", settingChangedMessage(SettingsSource.LIVE))
        assertTrue(settingChangedMessage(SettingsSource.SAVED_COPY).startsWith("Not saved"))
        assertTrue(settingChangedMessage(SettingsSource.DEFAULTS).startsWith("Not saved"))
    }

    @Test
    fun spoofFetchReportsWhatHappened() {
        assertTrue(spoofFetchMessage(SpoofFetchOutcome.UPDATED, false, "3").startsWith("Not fetched"))
        assertTrue(spoofFetchMessage(SpoofFetchOutcome.NOT_LOADED, true, "3").startsWith("Not fetched"))
        assertTrue(spoofFetchMessage(SpoofFetchOutcome.FAILED, true, "1").startsWith("Couldn't fetch"))
        assertTrue(spoofFetchMessage(SpoofFetchOutcome.UNCHANGED, true, "1").contains("already the latest"))
        assertEquals("Spoofed version updated to 3", spoofFetchMessage(SpoofFetchOutcome.UPDATED, true, "3"))
    }
}
