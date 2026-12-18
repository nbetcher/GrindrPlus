package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.core.connections.DelaySeed
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.tools.common.ApkFacts
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.zip.ZipFile

/**
 * Bakes the per-install delay seed into `base.apk` as `assets/grindrplus/delay-seed`, so the mod
 * finds it at launch (see [DelaySeed]). The value is chosen, in order:
 *  1. If the target package is already installed and its `base.apk` already carries the seed,
 *     reuse that value, so an existing install's timing never shifts on a re-patch.
 *  2. Otherwise the manager's stored seed ([DelaySeedStore]); if the manager has none, a fresh
 *     random 64-bit value is generated, stored, and used. One stored seed per manager → the main
 *     Grindr and all its clones share it.
 *
 * Runs right after [BakeNameTableStep], before any signing step (the clone signer or LSPatch
 * signs the changed file afterwards). The seed is never logged.
 */
class BakeDelaySeedStep(
    private val unzipFolder: File,
    private val store: DelaySeedStore,
) : BaseStep() {
    override val name = "Setting the delay seed"

    override suspend fun doExecute(context: Context, print: Print) {
        val baseApk = BakeNameTableStep.findBaseApk(unzipFolder)
        val pkg = ApkFacts.of(baseApk).packageName
        val installedSeed = installedBakedSeed(context, pkg)
        if (installedSeed != null) print("Reusing the delay seed already on the installed app")
        val seed = resolveSeed(
            installedSeed = installedSeed,
            storedSeed = { store.seed },
            storeSeed = { store.seed = it },
            newRandomSeed = ::randomSeed,
        )
        bake(unzipFolder, seed, print)
    }

    companion object {
        const val ASSET_PATH = "assets/" + DelaySeed.BAKED_ASSET

        fun randomSeed(): Long = SecureRandom().nextLong()

        /**
         * Picks the seed to bake: the installed app's baked seed if there is one (stored too when
         * the manager has none yet), else the stored seed, else a fresh random one (which is stored
         * for next time).
         */
        fun resolveSeed(
            installedSeed: Long?,
            storedSeed: () -> Long?,
            storeSeed: (Long) -> Unit,
            newRandomSeed: () -> Long,
        ): Long {
            installedSeed?.let {
                // A manager with no seed of its own (its data was lost) takes over the installed one, so the
                // clones it makes next share it. A seed it already has is never changed.
                if (storedSeed() == null) storeSeed(it)
                return it
            }
            storedSeed()?.let { return it }
            return newRandomSeed().also { storeSeed(it) }
        }

        /** The baked seed in the currently-installed [pkg], or null if it is not installed / has none. */
        fun installedBakedSeed(context: Context, pkg: String): Long? = try {
            val src = context.packageManager.getPackageInfo(pkg, 0).applicationInfo?.sourceDir
            src?.let { bakedSeedOf(File(it)) }
        } catch (_: Throwable) {
            null
        }

        /** Reads `assets/grindrplus/delay-seed` from an APK file; null if absent or unreadable. */
        fun bakedSeedOf(apk: File): Long? = try {
            ZipFile(apk).use { zip ->
                val entry = zip.getEntry(ASSET_PATH) ?: return null
                zip.getInputStream(entry).use { DelaySeed.parseSeed(it.readBytes().toString(Charsets.UTF_8)) }
            }
        } catch (_: Throwable) {
            null
        }

        /**
         * Writes [seed] into `base.apk` as [ASSET_PATH]. Written next to the original, then renamed
         * over it once the module is closed, so the original is never edited while still open.
         */
        fun bake(unzipFolder: File, seed: Long, print: Print = {}) {
            val baseApk = BakeNameTableStep.findBaseApk(unzipFolder)
            val bytes = DelaySeed.formatSeed(seed).toByteArray(Charsets.UTF_8)
            val tempApk = File(baseApk.parentFile, "${baseApk.name}.seed.tmp")
            try {
                tempApk.delete()
                ApkModule.loadApkFile(baseApk).use { apkModule ->
                    apkModule.zipEntryMap.remove(ASSET_PATH)
                    apkModule.add(ByteInputSource(bytes, ASSET_PATH))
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
            print("Set the delay seed on ${baseApk.name}")
        }
    }
}
