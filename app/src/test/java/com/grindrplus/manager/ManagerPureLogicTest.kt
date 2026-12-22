package com.grindrplus.manager

import com.grindrplus.core.SettingsSource
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.manager.installation.steps.CheckStorageSpaceStep
import com.grindrplus.manager.settings.FeatureState
import com.grindrplus.manager.settings.settingChangedMessage
import com.grindrplus.manager.settings.spoofFetchMessage
import com.grindrplus.manager.SpoofFetchOutcome
import com.grindrplus.manager.settings.validateDateFormat
import com.grindrplus.manager.settings.validateSpoofedVersionCode
import com.grindrplus.manager.settings.validateSpoofedVersionName
import com.grindrplus.manager.tasks.runGapScore
import com.grindrplus.manager.ui.HttpError
import com.grindrplus.manager.ui.calculate
import com.grindrplus.manager.ui.compareVersionNames
import com.grindrplus.manager.ui.components.BlockLogFilters
import com.grindrplus.manager.ui.components.TaskLogFilters
import com.grindrplus.manager.ui.formatCalculatorResult
import com.grindrplus.manager.ui.homeErrorText
import com.grindrplus.manager.utils.AppCloneUtils
import com.grindrplus.manager.utils.StorageUtils
import com.grindrplus.manager.utils.extraCaAllowedFor
import com.grindrplus.manager.utils.readTextUpTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class ManagerPureLogicTest {

    // U77
    @Test
    fun calculatorShowsLargeWholeNumbersExactly() {
        assertEquals("9999800001", formatCalculatorResult(99999.0 * 99999.0))
        assertEquals("42", formatCalculatorResult(42.0))
        assertEquals("-7", formatCalculatorResult(-7.0))
        assertEquals("2.5", formatCalculatorResult(2.5))
        assertEquals("Error", formatCalculatorResult(Double.POSITIVE_INFINITY))
        assertEquals("Error", formatCalculatorResult(Double.NaN))
    }

    @Test
    fun calculatorRoundsDecimalsLikeARealOne() {
        assertEquals("0.3", formatCalculatorResult(0.1 + 0.2))
        assertEquals("0.00001", formatCalculatorResult(1.0 / 100000))
        assertEquals("0.3333333333", formatCalculatorResult(1.0 / 3))
        assertEquals("0", formatCalculatorResult(1e-12))
        assertEquals("12345678901.5", formatCalculatorResult(12345678901.5))
    }

    @Test
    fun calculatorOperators() {
        assertEquals(5.0, calculate(2.0, "+", 3.0), 0.0)
        assertEquals(-1.0, calculate(2.0, "-", 3.0), 0.0)
        assertEquals(6.0, calculate(2.0, "×", 3.0), 0.0)
        assertEquals(1.5, calculate(3.0, "÷", 2.0), 0.0)
        assertTrue(calculate(5.0, "÷", 0.0).isInfinite())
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
    fun gapsUpToTheLongestWaitAreOnTime() {
        val interval = 15 * 60 * 1000L
        val longestWait = (interval * HumanDelay.MAX_FACTOR * (1 + HumanDelay.CALL_LIMIT)).toLong()
        assertEquals(1.0, runGapScore(interval, interval), 0.0)
        assertEquals(1.0, runGapScore(longestWait, interval), 0.0)
        assertEquals(1.0, runGapScore(longestWait + 10_000, interval), 0.0)
        assertTrue(runGapScore(longestWait + 60_000, interval) < 1.0)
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
        // Java takes these, but can't show them for a date without a time zone.
        assertNotNull(validateDateFormat("dd/MM/yyyy z"))
        assertNotNull(validateDateFormat("yyyy-MM-dd XXX"))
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

    @Test
    fun spoofedVersionCodeIsAWholeNumber() {
        assertNull(validateSpoofedVersionCode("163471"))
        assertNull(validateSpoofedVersionCode(" 163471 "))
        assertNotNull(validateSpoofedVersionCode(""))
        assertNotNull(validateSpoofedVersionCode("0"))
        assertNotNull(validateSpoofedVersionCode("195.444"))
        assertNotNull(validateSpoofedVersionCode("163,471"))
    }

    // U68
    @Test
    fun settingChangeOnlyReportsSuccessWhenLiveAndSaved() {
        assertEquals("Setting updated", settingChangedMessage(SettingsSource.LIVE, saved = true, usedByGrindr = false))
        assertTrue(settingChangedMessage(SettingsSource.LIVE, saved = true, usedByGrindr = true).contains("Restart Grindr"))
        assertTrue(settingChangedMessage(SettingsSource.LIVE, saved = false, usedByGrindr = true).startsWith("Not saved"))
        assertTrue(settingChangedMessage(SettingsSource.SAVED_COPY, saved = true, usedByGrindr = true).startsWith("Not saved"))
        assertTrue(settingChangedMessage(SettingsSource.DEFAULTS, saved = true, usedByGrindr = false).startsWith("Not saved"))
    }

    @Test
    fun oldFeatureFlagsStoredAsBooleansStillCount() {
        assertEquals(FeatureState.ON, FeatureState.fromConfig("true"))
        assertEquals(FeatureState.OFF, FeatureState.fromConfig("false"))
        assertEquals(FeatureState.ON, FeatureState.fromConfig("on"))
        assertEquals(FeatureState.DEFAULT, FeatureState.fromConfig("something"))
    }

    @Test
    fun filtersAreActiveOnlyWhenTheyDifferFromTheDefault() {
        val blocksOff = BlockLogFilters().copy(showBlocks = false)
        assertTrue(blocksOff.isActive)
        assertFalse(blocksOff.copy(showBlocks = true).isActive)
        assertTrue(TaskLogFilters(showFailures = false).isActive)
        assertFalse(TaskLogFilters().isActive)
    }

    @Test
    fun homePageNamesTheRealProblem() {
        assertTrue(homeErrorText(UnknownHostException("api.github.com")).startsWith("No internet"))
        assertTrue(homeErrorText(HttpError(403)).contains("limiting"))
        assertTrue(homeErrorText(HttpError(429)).contains("limiting"))
        assertTrue(homeErrorText(HttpError(502)).contains("502"))
        assertTrue(homeErrorText(IOException("reset")).startsWith("Couldn't reach"))
    }

    @Test
    fun importedFileIsReadUpToTheLimit() {
        assertEquals("hällo", readTextUpTo("hällo".byteInputStream(), 6))
        assertThrows(IOException::class.java) { readTextUpTo("hällo".byteInputStream(), 5) }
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
