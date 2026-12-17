package com.grindrplus.manager.installation.steps

import com.grindrplus.tools.common.BundleRejected

/**
 * Picks the parts of a Grindr bundle this phone needs: the main file, the one processor part
 * that fits the phone, the one screen-density part that fits best, and every language part.
 */
object SplitSelector {
    const val NO_ABI_MATCH = "This Grindr download has no part for this phone's processor"

    private const val CONFIG_PREFIX = "config."

    /** Processor names as they appear in split names (`config.arm64_v8a`). */
    private val ABI_SUFFIXES = setOf("arm64_v8a", "armeabi_v7a", "armeabi", "x86", "x86_64", "mips", "mips64")

    /** Screen-density split names and the dots per inch each one stands for. */
    private val DENSITIES = mapOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640,
    )

    /**
     * [splits] maps each file name to its manifest split name (`null` for the main file).
     * [abis] is the phone's processor list, best first (`arm64-v8a`, ...). Returns the file
     * names to keep, sorted. Splits that are not `config.*` (feature parts) are kept too.
     * Throws [BundleRejected] when the bundle has processor parts but none for this phone.
     */
    fun keep(splits: Map<String, String?>, abis: List<String>, densityDpi: Int): List<String> {
        val kept = sortedSetOf<String>()
        val abiFiles = HashMap<String, MutableList<String>>()
        val densityFiles = HashMap<String, MutableList<String>>()

        for ((file, split) in splits) {
            val suffix = split?.takeIf { it.startsWith(CONFIG_PREFIX) }?.removePrefix(CONFIG_PREFIX)
            when {
                split == null -> kept += file
                suffix == null -> kept += file
                suffix in ABI_SUFFIXES -> abiFiles.getOrPut(suffix) { mutableListOf() } += file
                suffix in DENSITIES -> densityFiles.getOrPut(suffix) { mutableListOf() } += file
                else -> kept += file // languages and any other config part
            }
        }

        if (abiFiles.isNotEmpty()) {
            val match = abis.map { it.replace('-', '_') }.firstOrNull { it in abiFiles }
                ?: throw BundleRejected(NO_ABI_MATCH)
            kept += abiFiles.getValue(match)
        }

        if (densityFiles.isNotEmpty()) {
            val present = densityFiles.keys.sortedBy { DENSITIES.getValue(it) }
            val chosen = present.firstOrNull { DENSITIES.getValue(it) >= densityDpi } ?: present.last()
            kept += densityFiles.getValue(chosen)
        }

        return kept.toList()
    }
}
