package com.grindrplus.manager.installation

import android.content.Context
import android.widget.Toast
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.grindr.NameTableLoader
import com.grindrplus.manager.installation.steps.AndroidAutoStep
import com.grindrplus.manager.installation.steps.ApplyMapsApiKeyStep
import com.grindrplus.manager.utils.StorageUtils
import com.grindrplus.manager.installation.steps.BakeDelaySeedStep
import com.grindrplus.manager.installation.steps.BakeNameTableStep
import com.grindrplus.manager.installation.steps.CapTargetSdkStep
import com.grindrplus.manager.installation.steps.DelaySeedStore
import com.grindrplus.manager.installation.steps.CheckAndroidVersionStep
import com.grindrplus.manager.installation.steps.CheckStorageSpaceStep
import com.grindrplus.manager.installation.steps.CloneGrindrStep
import com.grindrplus.manager.installation.steps.ExtractBundleStep
import com.grindrplus.manager.installation.steps.InstallApkStep
import com.grindrplus.manager.installation.steps.OwnModStep
import com.grindrplus.manager.installation.steps.PatchApkStep
import com.grindrplus.manager.installation.steps.SelectSplitsStep
import com.grindrplus.manager.installation.steps.ServerDownloadStep
import com.grindrplus.manager.installation.steps.SignClonedGrindrApk
import com.grindrplus.manager.installation.steps.SigningKeyStep
import com.grindrplus.manager.installation.steps.TakeVerifiedApksStep
import com.grindrplus.manager.server.IndexEntry
import com.grindrplus.manager.server.VerifiedBundle
import com.grindrplus.manager.utils.KeyStoreUtils
import com.grindrplus.tools.common.ApkFacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.system.measureTimeMillis

typealias Print = (String) -> Unit

/**
 * Installs or clones Grindr with this app as the mod.
 *
 * [entry] is the Grindr version picked from the server (needed for [install] and [cloneGrindr]);
 * it is `null` for [installCustom], which takes the Grindr bundle the user picked.
 */
class Installation(
    private val context: Context,
    val version: String,
    private val entry: IndexEntry?,
    private val mapsApiKey: String?,
    private val onBundleRefused: () -> Unit = {},
) {
    private val keyStoreUtils = KeyStoreUtils(context)
    // App-private and never backed up: no other app can read or swap the checked Grindr files before they are
    // patched and signed (the shared app folder can be written by apps with storage access on older Android).
    private val folder = StorageUtils.installFolder(context)
    private val unzipFolder = File(folder, "splitApks/").also { it.mkdirs() }
    private val outputDir = File(folder, "LSPatchOutput/").also { it.mkdirs() }
    private val modFile = File(folder, "mod-$version.zip")
    private val bundleFile = File(folder, "grindr-$version.zip")

    /** Set by the server download once the bundle passed every check. */
    @Volatile
    private var verifiedBundle: VerifiedBundle? = null

    private val installStep = InstallApkStep(outputDir)
    private val delaySeedStore = DelaySeedStore(context)

    /** What can be checked before anything is downloaded. [patched] is false for a clone without LSPatch. */
    private fun firstSteps(targetPackage: String = GRINDR_PACKAGE_NAME, patched: Boolean = true): List<Step> = listOf(
        CheckAndroidVersionStep(unzipFolder = null, patched = patched),
        SigningKeyStep(keyStoreUtils, targetPackage),
    )

    /** Download from the server, check it, take this app as the mod, keep only this phone's parts. */
    private fun serverSteps(patched: Boolean = true): List<Step> {
        val serverEntry = entry
            ?: throw IOException("Pick a Grindr version from your server first")
        verifiedBundle = null
        return listOf(
            // Order matters
            CheckStorageSpaceStep(folder, bundleFile),
            ServerDownloadStep(
                entry = serverEntry,
                bundleFile = bundleFile,
                onVerified = { verifiedBundle = it },
                onRefused = onBundleRefused,
            ),
            OwnModStep(modFile),
            TakeVerifiedApksStep(unzipFolder) { verifiedBundle },
            SelectSplitsStep(unzipFolder),
            CheckAndroidVersionStep(unzipFolder, patched),
        )
    }

    private fun serverTable(): String? = verifiedBundle?.tableJson

    suspend fun install(print: Print) = performOperation(
        steps = firstSteps() + serverSteps() + listOf(
            ApplyMapsApiKeyStep(unzipFolder, mapsApiKey),
            AndroidAutoStep(unzipFolder),
            BakeNameTableStep(unzipFolder, ::serverTable),
            BakeDelaySeedStep(unzipFolder, delaySeedStore),
            CapTargetSdkStep(unzipFolder),
            PatchApkStep(unzipFolder, outputDir, modFile, { keyStoreUtils.keyStore }),
            installStep
        ),
        operationName = "install-$version",
        print = print,
    )

    suspend fun cloneGrindr(
        packageName: String,
        appName: String,
        debuggable: Boolean,
        embedLSpatch: Boolean,
        print: Print,
    ) = performOperation(
        steps = firstSteps(packageName, embedLSpatch) + serverSteps(embedLSpatch) + listOf(
            CloneGrindrStep(
                folder = unzipFolder,
                packageName = packageName,
                appName = appName,
                debuggable = debuggable,
            ),
            // The Maps key and the name table must go in before signing:
            // without LSPatch nothing signs again.
            ApplyMapsApiKeyStep(unzipFolder, mapsApiKey),
            AndroidAutoStep(unzipFolder),
            BakeNameTableStep(unzipFolder, ::serverTable),
            BakeDelaySeedStep(unzipFolder, delaySeedStore),
            CapTargetSdkStep(unzipFolder),
            SignClonedGrindrApk(keyStoreUtils, unzipFolder),
            PatchApkStep(unzipFolder, outputDir, modFile,
                { keyStoreUtils.keyStore }, embedLSpatch, debuggable),
            installStep
        ),
        operationName = "clone",
        print = print,
    )

    /** Installs a Grindr bundle the user picked, with the name table built into this app. */
    suspend fun installCustom(
        bundleFile: File,
        print: Print
    ) = performOperation(
        steps = firstSteps() + listOf(
            CheckStorageSpaceStep(folder, bundleFile),
            OwnModStep(modFile),
            ExtractBundleStep(bundleFile, unzipFolder),
            SelectSplitsStep(unzipFolder),
            CheckAndroidVersionStep(unzipFolder, patched = true),
            ApplyMapsApiKeyStep(unzipFolder, mapsApiKey),
            AndroidAutoStep(unzipFolder),
            BakeNameTableStep(unzipFolder) {
                val code = ApkFacts.of(BakeNameTableStep.findBaseApk(unzipFolder)).versionCode
                NameTableLoader.builtInJson(code, requireNotNull(javaClass.classLoader), null)
            },
            BakeDelaySeedStep(unzipFolder, delaySeedStore),
            CapTargetSdkStep(unzipFolder),
            PatchApkStep(unzipFolder, outputDir, modFile, { keyStoreUtils.keyStore }),
            InstallApkStep(outputDir)
        ),
        operationName = "custom_install",
        print = print
    )

    suspend fun performOperation(
        steps: List<Step>,
        operationName: String,
        onSuccess: suspend () -> Unit = {},
        print: Print,
    ) = try {
        withContext(Dispatchers.IO) {
            // What an install that was cut off left behind; the space check then counts it as free.
            StorageUtils.clearWorkFiles(context)

            for (step in steps) {
                print("Executing step: ${step.name}")

                val time = measureTimeMillis {
                    step.execute(context, print)
                }

                print("Step ${step.name} completed in ${time / 1000} seconds")
            }

            StorageUtils.clearWorkFiles(context)
            onSuccess()
        }
    } catch (e: CancellationException) {
        print("$operationName was cancelled")
        showToast("$operationName was cancelled")
        removeVerifiedFolder()
        throw e
    } catch (e: Throwable) {
        val errorMsg = "$operationName failed: ${e.localizedMessage}"
        print(errorMsg)
        showToast(errorMsg)
        cleanupOnFailure()
        throw e
    }

    /** The checked download, unpacked: only needed until its APKs are taken. */
    private fun removeVerifiedFolder() {
        try {
            verifiedBundle?.folder?.deleteRecursively()
        } catch (_: Exception) {
        }
        verifiedBundle = null
    }

    private fun cleanupOnFailure() {
        try {
            removeVerifiedFolder()
            StorageUtils.clearWorkFiles(context)

            if (bundleFile.exists() && bundleFile.length() <= 100) bundleFile.delete()
        } catch (_: Exception) {
        }
    }

    fun showToast(message: String) {
        CoroutineScope(Dispatchers.Main).launch {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}