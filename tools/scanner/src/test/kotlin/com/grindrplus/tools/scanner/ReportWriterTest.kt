package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.scanner.fingerprint.Fingerprints
import com.grindrplus.tools.scanner.io.CatalogKey
import com.grindrplus.tools.scanner.io.ResolvedEntry
import com.grindrplus.tools.scanner.recipe.EngineResult
import com.grindrplus.tools.scanner.report.ReportWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TreeMap

class ReportWriterTest {
    private val facts = ApkFacts("com.grindrapp.android", "26.28.0", 201109L, null, emptySet())

    private val switchedOff = "## Switched off on this version"
    private val optionalHeading = "## Optional names not found (these never switch a feature off)"

    private fun key(name: String, owner: String, optional: Boolean = false) =
        CatalogKey(name, "class", listOf(owner), "", optional)

    private fun notFound() = ResolvedEntry("class", "", "unresolved", "recipe")
    private fun changed() = ResolvedEntry("class", "", "changed", "fingerprint")
    private fun found() = ResolvedEntry("class", "a.b", "resolved", "recipe")

    private fun write(catalog: List<CatalogKey>, vararg entries: Pair<String, ResolvedEntry>): String =
        ReportWriter.write(
            facts, 1, "0.1.0", catalog,
            EngineResult(TreeMap(mapOf(*entries)), Fingerprints(TreeMap()), emptyList()),
        )

    /** The non-empty lines under [heading], up to the next heading. */
    private fun section(report: String, heading: String): List<String> {
        val lines = report.lines()
        val start = lines.indexOf(heading)
        assertTrue("No \"$heading\" in:\n$report", start >= 0)
        return lines.drop(start + 1).takeWhile { !it.startsWith("## ") }.filter { it.isNotEmpty() }
    }

    @Test
    fun optionalNamesAreListedApartFromSwitchedOff() {
        val catalog = listOf(
            key("ads.needed", "Enable unlimited"),
            key("ads.optional", "Enable unlimited", optional = true),
            key("core.optional", "core", optional = true),
            key("profile.found", "Profile views"),
            key("socket.gone", "Keep Alive WebSocket", optional = true),
            key("socket.optionalFound", "Keep Alive WebSocket", optional = true),
        )
        val report = write(
            catalog,
            "ads.needed" to notFound(),
            "ads.optional" to changed(),
            "core.optional" to notFound(),
            "profile.found" to found(),
            "socket.gone" to notFound(),
            "socket.optionalFound" to found(),
        )

        assertEquals(listOf("- Enable unlimited: `ads.needed`"), section(report, switchedOff))
        assertEquals(
            listOf(
                "- Enable unlimited: `ads.optional`",
                "- Keep Alive WebSocket: `socket.gone`",
                "- core: `core.optional`",
            ),
            section(report, optionalHeading),
        )
        // An optional name owned by core doesn't stop the mod.
        assertFalse(report, report.contains("A core name is missing"))
    }

    @Test
    fun onlyOptionalNamesMissingSwitchesNothingOff() {
        val catalog = listOf(key("ads.found", "Enable unlimited"), key("ads.optional", "Enable unlimited", optional = true))
        val report = write(catalog, "ads.found" to found(), "ads.optional" to notFound())

        assertEquals(listOf("Nothing is switched off."), section(report, switchedOff))
        assertEquals(listOf("- Enable unlimited: `ads.optional`"), section(report, optionalHeading))
    }

    @Test
    fun missingCoreNameIsStillCalledOut() {
        val catalog = listOf(key("core.needed", "core"), key("ads.optional", "Enable unlimited", optional = true))
        val report = write(catalog, "core.needed" to notFound(), "ads.optional" to found())

        assertEquals(
            listOf(
                "A core name is missing, so the mod will not run on this version.",
                "- core (the whole mod): `core.needed`",
            ),
            section(report, switchedOff),
        )
        assertFalse(report, report.contains(optionalHeading))
    }
}
