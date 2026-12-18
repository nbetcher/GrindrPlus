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

    /**
     * Where installs keep their work files (the download, the checked Grindr files, the mod and the patched
     * output): a folder in the manager's private storage that is never backed up. Not the shared app folder,
     * which other apps with storage access can write to on older Android, and not the private files folder
     * root, which holds the signing key.
     */
    fun installFolder(context: Context): File =
        File(context.noBackupFilesDir, "install").also { it.mkdirs() }

    /**
     * Removes install files that older builds kept in the shared app folder. Nothing uses them any more; only
     * the names installs made are removed (logs and other files there stay).
     */
    private fun removeSharedLeftovers(context: Context) {
        val shared = context.getExternalFilesDir(null) ?: return
        File(shared, "splitApks").deleteRecursively()
        File(shared, "LSPatchOutput").deleteRecursively()
        shared.listFiles()?.forEach { file ->
            if (installFileVersion(file.name) != null) file.deleteRecursively()
            if (file.name == "verify" && file.isDirectory) file.deleteRecursively()
        }
    }

    fun cleanupOldInstallationFiles(
        context: Context,
        keepLatestVersion: Boolean = true,
        latestVersion: String? = null
    ) {
        try {
            removeSharedLeftovers(context)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error removing old shared install files")
        }
        try {
            val folder = installFolder(context)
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