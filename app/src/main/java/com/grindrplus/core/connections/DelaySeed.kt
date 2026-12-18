package com.grindrplus.core.connections

import java.io.File
import java.io.InputStream

/**
 * This install's delay seed: a random 64-bit value that Grindr never sees, so the per-place
 * timing in [HumanDelay] stays unpredictable to it. Consistent per install, shared across a
 * user's main Grindr and its clones (one seed per manager), and stable across a manager
 * reinstall.
 *
 * Resolved in order:
 *  1. A baked asset [BAKED_ASSET] the manager adds to the patched app ([bakedSeed]).
 *  2. Otherwise a file [SEED_FILE] in Grindr's own files dir; if absent, a fresh random seed is
 *     written there and reused ([fileSeed]). The file lives in Grindr's data, so it survives a
 *     manager reinstall and covers a stock-Grindr LSPosed build that was never patched.
 *
 * The value is stored as 16 lowercase hex digits (unsigned, big-endian). Never derive it from
 * the Android ID or anything else the mod sends Grindr, and never log it. No Android types, so
 * the logic is unit-testable on the JVM.
 */
object DelaySeed {
    /** Served path inside the APK, under `assets/` (mirrors NameTableLoader's baked-asset style). */
    const val BAKED_ASSET = "grindrplus/delay-seed"

    /** File name in the app's own files dir, used when there is no baked asset. */
    const val SEED_FILE = "grindrplus-delay-seed"

    /** Serializes [fileSeed] so two first-callers can't each generate and race on the temp file. */
    private val fileLock = Any()

    /**
     * The seed for this install: the baked asset if present, otherwise the file seed (created on
     * first use). [openAsset] opens an APK asset by path (null if absent); [newRandomSeed]
     * supplies a cryptographically-random 64-bit value. Returns null only if nothing could be
     * read or written, so the caller falls back to a per-process seed.
     */
    fun resolve(openAsset: (String) -> InputStream?, filesDir: File, newRandomSeed: () -> Long): Long? =
        bakedSeed(openAsset) ?: fileSeed(filesDir, newRandomSeed)

    /** The baked seed, or null when the asset is absent or unreadable. */
    fun bakedSeed(openAsset: (String) -> InputStream?): Long? = try {
        openAsset(BAKED_ASSET)?.use { parseSeed(it.readBytes().toString(Charsets.UTF_8)) }
    } catch (_: Throwable) {
        null
    }

    /**
     * The seed stored in [SEED_FILE] under [filesDir]: reads it if present and valid; otherwise
     * generates one with [newRandomSeed], writes it (temp file, then rename), and returns it.
     * Null only on I/O failure.
     */
    fun fileSeed(filesDir: File, newRandomSeed: () -> Long): Long? = synchronized(fileLock) {
        val file = File(filesDir, SEED_FILE)
        try {
            // A concurrent first-caller may have just written it, so re-check inside the lock.
            if (file.isFile) parseSeed(file.readText())?.let { return@synchronized it }
        } catch (_: Throwable) {
            // Unreadable or invalid: fall through and write a fresh one.
        }
        try {
            val seed = newRandomSeed()
            val temp = File(filesDir, "$SEED_FILE.tmp")
            temp.writeText(formatSeed(seed))
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) {
                    temp.copyTo(file, overwrite = true)
                    temp.delete()
                }
            }
            seed
        } catch (_: Throwable) {
            null
        }
    }

    /** Parses a seed written as 16 (or fewer) hex digits, optionally `0x`-prefixed; null if invalid. */
    fun parseSeed(text: String): Long? {
        val t = text.trim().removePrefix("0x").removePrefix("0X")
        if (t.isEmpty()) return null
        return try {
            t.toULong(16).toLong()
        } catch (_: NumberFormatException) {
            null
        }
    }

    /** The canonical stored form: 16 lowercase hex digits (unsigned, big-endian). */
    fun formatSeed(seed: Long): String = "%016x".format(seed)
}
