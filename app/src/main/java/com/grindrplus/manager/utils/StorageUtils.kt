package com.grindrplus.manager.utils

import android.content.Context
import android.os.StatFs
import android.util.Log
import timber.log.Timber
import java.io.File

object StorageUtils {
    private const val TAG = "StorageUtils"

    fun getAvailableSpace(path: File): Long {
        return try {
            if (!path.exists()) {
                path.mkdirs()
            }

            val stat = StatFs(path.path)
            val blockSize = stat.blockSizeLong
            val availableBlocks = stat.availableBlocksLong
            blockSize * availableBlocks
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error checking available space")
            0L
        }
    }

    fun cleanupOldInstallationFiles(
        context: Context,
        keepLatestVersion: Boolean = true,
        latestVersion: String? = null
    ) {
        try {
            val folder = context.getExternalFilesDir(null) ?: return
            val threeDaysAgo = System.currentTimeMillis() - (3 * 24 * 60 * 60 * 1000)

            val splitApksDir = File(folder, "splitApks/")
            if (splitApksDir.exists() && splitApksDir.isDirectory) {
                if (splitApksDir.lastModified() < threeDaysAgo) {
                    splitApksDir.deleteRecursively()
                }
            }

            val outputDir = File(folder, "LSPatchOutput/")
            if (outputDir.exists() && outputDir.isDirectory) {
                if (outputDir.lastModified() < threeDaysAgo) {
                    outputDir.deleteRecursively()
                }
            }

            // Downloaded Grindr bundles (grindr-<version>.zip) and mods (mod-<version>.zip).
            folder.listFiles()?.forEach { file ->
                val version = installFileVersion(file.name) ?: return@forEach
                if (!keepLatestVersion || version != latestVersion) {
                    if (file.lastModified() < threeDaysAgo) {
                        file.delete()
                    }
                }
            }

            // Copies made for "Use Custom Files..." installs are never needed afterwards.
            context.filesDir.listFiles()?.forEach { file ->
                if (installFileVersion(file.name) != null) file.delete()
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during cleanup")
        }
    }

    /**
     * The version in an install file name (`grindr-<version>.zip`, older `grindr-<version>.xapk`,
     * `mod-<version>.zip`), or null when [name] is not one of those files.
     */
    internal fun installFileVersion(name: String): String? {
        val version = when {
            name.startsWith("grindr-") && name.endsWith(".zip") ->
                name.removePrefix("grindr-").removeSuffix(".zip")
            name.startsWith("grindr-") && name.endsWith(".xapk") ->
                name.removePrefix("grindr-").removeSuffix(".xapk")
            name.startsWith("mod-") && name.endsWith(".zip") ->
                name.removePrefix("mod-").removeSuffix(".zip")
            else -> return null
        }
        return version.ifEmpty { null }
    }
}