package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.manager.server.NotEnoughSpace
import com.grindrplus.manager.server.isStorageFull
import com.grindrplus.manager.utils.unzip
import java.io.File
import java.io.IOException

// 3rd
class ExtractBundleStep(
    private val bundleFile: File,
    private val unzipFolder: File
) : BaseStep() {
    override val name = "Extracting Bundle"

    override suspend fun doExecute(context: Context, print: Print) {
        print("Cleaning extraction directory...")
        unzipFolder.deleteRecursively()

        print("Extracting bundle archive...")
        extract(bundleFile, unzipFolder)

        val apkFiles = unzipFolder.listFiles()?.filter { it.name.endsWith(".apk") } ?: emptyList()
        if (apkFiles.isEmpty()) throw IOException(NO_APKS)

        print("Successfully extracted ${apkFiles.size} APK files")

        apkFiles.forEachIndexed { index, file ->
            print("  ${index + 1}. ${file.name} (${file.length() / 1024}KB)")
        }
    }

    private fun extract(bundleFile: File, unzipFolder: File) {
        try {
            bundleFile.unzip(unzipFolder)
        } catch (e: Exception) {
            if (isStorageFull(e)) throw NotEnoughSpace()
            throw IOException(NOT_A_BUNDLE, e)
        }
    }

    private companion object {
        const val NOT_A_BUNDLE = "This file couldn't be opened as a Grindr bundle. Pick another one."
        const val NO_APKS = "There are no Grindr files in it. " +
            "Pick the whole bundle (.apkm, .xapk or .zip), not a single .apk."
    }
}