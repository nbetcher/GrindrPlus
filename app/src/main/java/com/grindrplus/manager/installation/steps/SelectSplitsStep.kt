package com.grindrplus.manager.installation.steps

import android.content.Context
import android.os.Build
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.tools.common.ApkFacts
import java.io.File
import java.io.IOException

/**
 * Keeps only the Grindr parts this phone needs (see [SplitSelector]) and deletes the other
 * APK files from [unzipFolder]. Then names them the usual way ([useStandardNames]). Runs right
 * after extracting, before anything is changed.
 */
class SelectSplitsStep(private val unzipFolder: File) : BaseStep() {
    override val name = "Picking the parts for this phone"

    override suspend fun doExecute(context: Context, print: Print) {
        val apks = unzipFolder.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".apk") }
            .orEmpty()
        if (apks.isEmpty()) throw IOException("No Grindr files found to install")

        val splits = apks.associate { it.name to ApkFacts.of(it).split }
        val abis = Build.SUPPORTED_ABIS.toList()
        val densityDpi = context.resources.displayMetrics.densityDpi
        print("Phone processor: ${abis.joinToString()}; screen density: $densityDpi")

        val keep = SplitSelector.keep(splits, abis, densityDpi).toSet()
        for (apk in apks) {
            if (apk.name in keep) {
                print("Keeping ${apk.name}")
            } else if (!apk.delete()) {
                throw IOException("Could not remove ${apk.name}")
            }
        }
        useStandardNames(unzipFolder, splits.filterKeys { it in keep })
        print("Keeping ${keep.size} of ${apks.size} files")
    }

    companion object {
        private val SPLIT_NAME = Regex("[A-Za-z0-9._-]+")

        /**
         * Names the main file `base.apk` and every other part `split_<name>.apk`. Other bundles use other
         * names (an .xapk has `com.grindrapp.android.apk` and `config.de.apk`), and LSPatch takes every file
         * whose name doesn't start with `split_` for a main file and puts the whole mod into it.
         * [splits] maps each file name to its manifest split name (`null` for the main file).
         */
        fun useStandardNames(folder: File, splits: Map<String, String?>) {
            for ((name, split) in splits) {
                if (split != null && !SPLIT_NAME.matches(split)) {
                    throw IOException("A Grindr part has a name that can't be used: $name")
                }
                val wanted = if (split == null) "base.apk" else "split_$split.apk"
                if (name == wanted) continue
                val target = File(folder, wanted)
                if (target.exists()) throw IOException("This bundle has two files for the same Grindr part: $name")
                if (!File(folder, name).renameTo(target)) throw IOException("Could not rename $name")
            }
        }
    }
}
