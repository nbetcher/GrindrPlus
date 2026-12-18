package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.manager.server.BundleVerifier
import com.grindrplus.manager.server.IndexEntry
import com.grindrplus.manager.server.ServerClient
import com.grindrplus.manager.server.ServerException
import com.grindrplus.manager.server.ServerSettings
import com.grindrplus.manager.server.VerifiedBundle
import com.grindrplus.manager.ui.HttpClient
import com.grindrplus.manager.utils.StorageUtils
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/**
 * Downloads [entry] from the Grindr server to [bundleFile] and checks it with [BundleVerifier].
 * The checked files are unpacked into their own folder under [workDir], inside the install folder
 * (never the private files folder root, which holds the signing key); [onVerified] gets them.
 * Any failure stops the install with a plain message and removes the unpacked folder.
 * [onRefused] runs when the check refuses the download (for example after the server
 * published a corrected copy), so the version list can be read again.
 */
class ServerDownloadStep(
    private val entry: IndexEntry,
    private val bundleFile: File,
    private val onVerified: (VerifiedBundle) -> Unit,
    private val workDir: File = File(bundleFile.absoluteFile.parentFile, "verify"),
    private val onRefused: () -> Unit = {},
) : BaseStep() {
    override val name = "Downloading Grindr ${entry.versionName}"

    override suspend fun doExecute(context: Context, print: Print) {
        try {
            if (bundleFile.isFile && ApkFacts.sha256Hex(bundleFile).equals(entry.sha256, ignoreCase = true)) {
                print("Grindr ${entry.versionName} is already downloaded")
            } else {
                bundleFile.delete()
                checkSpace(bundleFile.absoluteFile.parentFile ?: workDir)
                val client = ServerClient(ServerSettings(context), HttpClient.instance)
                var lastPercent = -1
                client.download(entry, bundleFile) { done, total ->
                    val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                    if (percent != lastPercent) {
                        lastPercent = percent
                        print("Download status<>: $percent%<progressBar:${percent / 100f}:>")
                    }
                }
                print("Download finished (${bundleFile.length() / 1024 / 1024}MB)")
            }

            print("Checking the download...")
            val bundle = BundleVerifier.verify(bundleFile, entry, workDir)
            print("The download checks out: Grindr ${bundle.versionName} (${bundle.versionCode})")
            onVerified(bundle)
        } catch (e: CancellationException) {
            cleanUp()
            throw e
        } catch (e: BundleRejected) {
            // A refused download is useless: remove it so the next try downloads it again.
            cleanUp()
            bundleFile.delete()
            try {
                onRefused()
            } catch (_: Exception) {
                // Reading the list again is only a convenience.
            }
            throw IOException(e.message ?: GENERIC)
        } catch (e: ServerException) {
            cleanUp()
            throw IOException(e.message ?: GENERIC)
        } catch (e: NotEnoughSpace) {
            cleanUp()
            throw IOException(e.message)
        } catch (e: Exception) {
            cleanUp()
            print("Details: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}")
            throw IOException(GENERIC)
        }
    }

    private fun checkSpace(folder: File) {
        val needed = CheckStorageSpaceStep.requiredFreeBytes(entry.size) + entry.size
        val available = StorageUtils.getAvailableSpace(folder)
        if (available < needed) {
            val missingMb = (needed - available + MB - 1) / MB
            throw NotEnoughSpace("Not enough free space. Free up about $missingMb MB and try again.")
        }
    }

    /** The phone lacks room for the download; its message is shown as is. */
    private class NotEnoughSpace(message: String) : IOException(message)

    private fun cleanUp() {
        BundleVerifier.folderFor(workDir, entry.versionCode).deleteRecursively()
    }

    private companion object {
        const val GENERIC = "Something went wrong while getting Grindr. Try again."
        const val MB = 1024L * 1024L
    }
}

/**
 * Puts the checked Grindr files from the server download into [unzipFolder], in place of
 * extracting the zip again: only the `.apk` files are moved, then the checked folder is
 * deleted. [bundle] is read when the step runs (it is set by [ServerDownloadStep]).
 */
class TakeVerifiedApksStep(
    private val unzipFolder: File,
    private val bundle: () -> VerifiedBundle?,
) : BaseStep() {
    override val name = "Unpacking Grindr"

    override suspend fun doExecute(context: Context, print: Print) {
        val verified = bundle() ?: throw IOException("The Grindr download was not checked")
        try {
            unzipFolder.mkdirs()
            unzipFolder.listFiles()?.forEach { it.deleteRecursively() }

            val apks = verified.folder.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".apk") }
                .orEmpty()
            if (apks.isEmpty()) throw IOException("No Grindr files found in the download")

            for (apk in apks) {
                val target = File(unzipFolder, apk.name)
                // Same storage, so this is normally a rename; copy if the phone won't allow it.
                if (!apk.renameTo(target)) {
                    apk.copyTo(target, overwrite = true)
                }
            }
            print("Unpacked ${apks.size} Grindr files")
        } finally {
            verified.folder.deleteRecursively()
        }
    }
}
