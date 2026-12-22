package com.grindrplus.manager.utils

import android.content.Context
import android.os.StatFs
import timber.log.Timber
import java.io.File
import java.io.IOException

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

    /** Deletes files, counting the bytes that came free and remembering the first one that stayed. */
    private class Remover {
        var freed = 0L
            private set
        var notRemoved: File? = null
            private set

        fun remove(file: File) {
            if (!file.exists()) return
            val before = sizeOf(file)
            if (!file.deleteRecursively() && notRemoved == null) notRemoved = file
            freed += before - sizeOf(file)
        }

        private fun sizeOf(file: File): Long = file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Removes install files that older builds kept in the shared app folder. Nothing uses them any more; only
     * the names installs made are removed (logs and other files there stay).
     */
    private fun removeSharedLeftovers(context: Context, remover: Remover) {
        val shared = context.getExternalFilesDir(null) ?: return
        remover.remove(File(shared, "splitApks"))
        remover.remove(File(shared, "LSPatchOutput"))
        shared.listFiles()?.forEach { file ->
            if (installFileVersion(file.name) != null) remover.remove(file)
            if (file.name == "verify" && file.isDirectory) remover.remove(file)
        }
    }

    /**
     * Removes what an install only needs while it runs: unpacked and patched files, the mod copy and half
     * downloads. Whole Grindr downloads stay, so patching the same version again doesn't download it again.
     * Never call it while another install runs. A problem here is only logged. Returns the bytes freed.
     */
    fun clearWorkFiles(context: Context): Long = try {
        Remover().also { removeWorkFiles(installFolder(context), it) }.freed
    } catch (e: Exception) {
        Timber.tag(TAG).e(e, "Error removing install work files")
        0L
    }

    private fun removeWorkFiles(installFolder: File, remover: Remover) {
        for (name in listOf("splitApks", "LSPatchOutput", "verify")) remover.remove(File(installFolder, name))
        installFolder.listFiles()?.forEach { file ->
            val isWorkFile = file.name.endsWith(".part") || file.name.endsWith(".tmp") ||
                (file.name.startsWith("mod-") && file.name.endsWith(".zip"))
            if (file.isFile && isWorkFile) remover.remove(file)
        }
    }

    /**
     * Removes everything installs left behind, except the download of [keepVersion]. Never call it while an
     * install runs. Returns the bytes freed; throws when something couldn't be removed.
     */
    fun cleanupOldInstallationFiles(context: Context, keepVersion: String?): Long {
        val remover = Remover()
        removeSharedLeftovers(context, remover)
        removePrivateFiles(installFolder(context), context.filesDir, keepVersion, remover)
        return finish(remover)
    }

    /** The part of [cleanupOldInstallationFiles] in the manager's private storage. */
    internal fun cleanUpPrivateFiles(installFolder: File, filesDir: File, keepVersion: String?): Long {
        val remover = Remover()
        removePrivateFiles(installFolder, filesDir, keepVersion, remover)
        return finish(remover)
    }

    private fun removePrivateFiles(installFolder: File, filesDir: File, keepVersion: String?, remover: Remover) {
        removeWorkFiles(installFolder, remover)
        installFolder.listFiles()?.forEach { file ->
            val version = installFileVersion(file.name)
            if (version != null && version != keepVersion) remover.remove(file)
        }
        // Copies that older builds made for "Use Custom Files..." installs. The signing key lives here
        // too: only names that installs made may be touched.
        filesDir.listFiles()?.forEach { file ->
            if (installFileVersion(file.name) != null) remover.remove(file)
        }
    }

    private fun finish(remover: Remover): Long {
        remover.notRemoved?.let { throw IOException("${it.name} couldn't be removed") }
        return remover.freed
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