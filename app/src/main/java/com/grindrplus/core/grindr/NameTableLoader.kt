package com.grindrplus.core.grindr

import android.content.res.AssetManager
import com.grindrplus.core.Logger
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipFile

/**
 * Finds the name table for the running Grindr version: one baked into the patched Grindr APK
 * ([BAKED_ASSET]) and one built into the mod ([BUILT_IN_DIR]). Unreadable or invalid tables
 * count as absent.
 */
object NameTableLoader {
    const val BAKED_ASSET = "grindrplus/name-table.json"
    const val BUILT_IN_DIR = "grindrplus/tables/"

    /**
     * The built-in table text for [versionCode]: first from [loader]'s Java resources, then from
     * the same entry inside the mod's own APK ([moduleApk]), for loaders that don't serve resources.
     */
    fun builtInJson(versionCode: Long, loader: ClassLoader, moduleApk: File?): String? {
        val entryName = "$BUILT_IN_DIR$versionCode.json"
        try {
            loader.getResourceAsStream(entryName)?.use { return it.readBytes().toString(Charsets.UTF_8) }
        } catch (t: Throwable) {
            log("Could not read built-in name table from the class loader: ${NameTable.describe(t)}")
        }
        if (moduleApk == null || !moduleApk.isFile) return null
        try {
            ZipFile(moduleApk).use { zip ->
                val entry = zip.getEntry(entryName) ?: return null
                return zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
            }
        } catch (t: Throwable) {
            log("Could not read built-in name table from the module APK: ${NameTable.describe(t)}")
        }
        return null
    }

    fun builtIn(versionCode: Long, loader: ClassLoader, moduleApk: File?): NameTable? {
        val json = builtInJson(versionCode, loader, moduleApk) ?: return null
        return parseOrNull(json, "built-in")
    }

    fun baked(assets: AssetManager): NameTable? {
        val json = try {
            assets.open(BAKED_ASSET).use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: FileNotFoundException) {
            return null
        } catch (t: Throwable) {
            log("Could not read baked name table: ${NameTable.describe(t)}")
            return null
        }
        return parseOrNull(json, "baked")
    }

    /**
     * Drops tables made for another version than [versionCode], then picks the higher revision;
     * the built-in table wins a tie.
     */
    fun choose(baked: NameTable?, builtIn: NameTable?, versionCode: Long): NameTable? {
        val b = baked?.takeIf { it.versionCode == versionCode }
        val i = builtIn?.takeIf { it.versionCode == versionCode }
        if (baked != null && b == null) log("Ignoring baked name table made for version ${baked.versionCode}")
        if (builtIn != null && i == null) log("Ignoring built-in name table made for version ${builtIn.versionCode}")
        return when {
            b == null -> i
            i == null -> b
            b.revision > i.revision -> b
            else -> i
        }
    }

    private fun parseOrNull(json: String, label: String): NameTable? = try {
        NameTable.parse(json)
    } catch (t: Throwable) {
        // Class name only: parse errors can carry the table text.
        log("Ignoring invalid $label name table (${t.javaClass.simpleName})")
        null
    }

    private fun log(message: String) {
        try {
            Logger.w(message)
        } catch (_: Throwable) {
            // Logging must never stop the table from loading.
        }
    }
}
