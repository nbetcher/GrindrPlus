package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.core.grindr.HookGate
import com.grindrplus.core.grindr.NameTable
import com.grindrplus.core.grindr.NameTableLoader
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import java.io.File
import java.io.IOException

/**
 * Puts the approved name table into `base.apk` as `assets/grindrplus/name-table.json`, so the
 * mod finds it at launch without the manager. Refuses a Grindr version with no table, a table
 * made for another version, and a table missing names the mod needs to start (its `core`
 * names), since the mod would stay off on that version. Runs before any signing step (the
 * clone signer or LSPatch signs the changed file afterwards).
 */
class BakeNameTableStep(
    private val unzipFolder: File,
    private val tableJson: () -> String?,
) : BaseStep() {
    override val name = "Adding the name table"

    override suspend fun doExecute(context: Context, print: Print) {
        bake(unzipFolder, tableJson, print)
    }

    companion object {
        const val ASSET_PATH = "assets/" + NameTableLoader.BAKED_ASSET
        const val WRONG_VERSION = "The name table is for a different Grindr version."
        const val NEEDS_NEWER_APP = "This name table needs a newer GrindrPlus. Update GrindrPlus, then try again."

        fun noTable(versionName: String, versionCode: Long) =
            "This Grindr version ($versionName, $versionCode) has no approved name table yet."

        fun notReady(versionName: String, versionCode: Long) =
            "This Grindr version ($versionName, $versionCode) isn't ready yet: " +
                "some names the mod needs to start are missing."

        /**
         * The main Grindr file in [unzipFolder]: `base.apk` when present, otherwise the only
         * APK that is not a split.
         */
        fun findBaseApk(unzipFolder: File): File {
            File(unzipFolder, "base.apk").takeIf { it.isFile }?.let { return it }
            val bases = unzipFolder.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".apk") }
                ?.filter { ApkFacts.of(it).split == null }
                .orEmpty()
            return bases.singleOrNull() ?: throw IOException("Could not find the main Grindr file")
        }

        /** Checks the table against `base.apk` and writes it in. Throws [BundleRejected] on refusal. */
        fun bake(unzipFolder: File, tableJson: () -> String?, print: Print = {}) {
            val baseApk = findBaseApk(unzipFolder)
            val facts = ApkFacts.of(baseApk)

            val json = tableJson() ?: throw BundleRejected(noTable(facts.versionName, facts.versionCode))
            // Reads table formats 1 and 2 (NameTable.SUPPORTED_SCHEMAS); a newer format is refused.
            val table = try {
                NameTable.parse(json)
            } catch (e: Exception) {
                if (NameTable.isNewerThanSupported(json)) throw BundleRejected(NEEDS_NEWER_APP)
                throw BundleRejected("The name table could not be read.")
            }
            if (table.versionCode != facts.versionCode) throw BundleRejected(WRONG_VERSION)
            if (!HookGate.coreReady(table)) throw BundleRejected(notReady(facts.versionName, facts.versionCode))
            print("Using name table revision ${table.revision} for Grindr ${facts.versionName} (${facts.versionCode})")

            // Written next to the original, then renamed over it once the module is closed,
            // so the original file is never edited while it is still open.
            val tempApk = File(baseApk.parentFile, "${baseApk.name}.table.tmp")
            try {
                tempApk.delete()
                ApkModule.loadApkFile(baseApk).use { apkModule ->
                    apkModule.zipEntryMap.remove(ASSET_PATH)
                    apkModule.add(ByteInputSource(json.toByteArray(Charsets.UTF_8), ASSET_PATH))
                    apkModule.writeApk(tempApk)
                }
                if (!tempApk.renameTo(baseApk)) {
                    // renameTo can't replace on every file system: delete, then rename.
                    if (!baseApk.delete() || !tempApk.renameTo(baseApk)) {
                        throw IOException("Could not replace ${baseApk.name}")
                    }
                }
            } finally {
                tempApk.delete()
            }
            print("Added the name table to ${baseApk.name}")
        }
    }
}
