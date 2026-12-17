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
 * APK files from [unzipFolder]. Runs right after extracting, before anything is changed.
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
        print("Keeping ${keep.size} of ${apks.size} files")
    }
}
