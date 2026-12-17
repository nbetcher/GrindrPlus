package com.grindrplus.manager.installation

import android.content.Context
import android.widget.Toast
import com.grindrplus.manager.installation.steps.ApplyMapsApiKeyStep
import com.grindrplus.manager.installation.steps.CheckStorageSpaceStep
import com.grindrplus.manager.installation.steps.CloneGrindrStep
import com.grindrplus.manager.installation.steps.DownloadStep
import com.grindrplus.manager.installation.steps.ExtractBundleStep
import com.grindrplus.manager.installation.steps.InstallApkStep
import com.grindrplus.manager.installation.steps.PatchApkStep
import com.grindrplus.manager.installation.steps.SignClonedGrindrApk
import com.grindrplus.manager.utils.KeyStoreUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.system.measureTimeMillis

typealias Print = (String) -> Unit

class Installation(
    private val context: Context,
    val version: String,
    modUrl: String,
    grindrUrl: String,
    private val mapsApiKey: String?
) {
    private val keyStoreUtils = KeyStoreUtils(context)
    private val folder = context.getExternalFilesDir(null)
        ?: throw IOException("External files directory not available")
    private val unzipFolder = File(folder, "splitApks/").also { it.mkdirs() }
    private val outputDir = File(folder, "LSPatchOutput/").also { it.mkdirs() }
    private val modFile = File(folder, "mod-$version.zip")
    private val bundleFile = File(folder, "grindr-$version.zip")

    private val installStep = InstallApkStep(outputDir)
    private val commonSteps = listOf(
        // Order matters
        CheckStorageSpaceStep(folder, bundleFile),
        DownloadStep(bundleFile, grindrUrl, "Grindr bundle"),
        DownloadStep(modFile, modUrl, "mod"),
        // Again, now that the bundle's size is known.
        CheckStorageSpaceStep(folder, bundleFile),
        ExtractBundleStep(bundleFile, unzipFolder),
    )

    suspend fun install(print: Print) = performOperation(
        steps = commonSteps + listOf(
            ApplyMapsApiKeyStep(unzipFolder, mapsApiKey),
            PatchApkStep(unzipFolder, outputDir, modFile, keyStoreUtils.keyStore),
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
        steps = commonSteps + listOf(
            CloneGrindrStep(
                folder = unzipFolder,
                packageName = packageName,
                appName = appName,
                debuggable = debuggable,
            ),
            // The Maps key must go in before signing: without LSPatch nothing signs again.
            ApplyMapsApiKeyStep(unzipFolder, mapsApiKey),
            SignClonedGrindrApk(keyStoreUtils, unzipFolder),
            PatchApkStep(unzipFolder, outputDir, modFile,
                keyStoreUtils.keyStore, embedLSpatch),
            installStep
        ),
        operationName = "clone",
        print = print,
    )

    suspend fun installCustom(
        bundleFile: File,
        modFile: File,
        print: Print
    ) = performOperation(
        steps = listOf(
            CheckStorageSpaceStep(folder, bundleFile),
            ExtractBundleStep(bundleFile, unzipFolder),
            ApplyMapsApiKeyStep(unzipFolder, mapsApiKey),
            PatchApkStep(unzipFolder, outputDir, modFile, keyStoreUtils.keyStore),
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
            for (step in steps) {
                print("Executing step: ${step.name}")

                val time = measureTimeMillis {
                    step.execute(context, print)
                }

                print("Step ${step.name} completed in ${time / 1000} seconds")
            }

            onSuccess()
        }
    } catch (e: CancellationException) {
        print("$operationName was cancelled")
        showToast("$operationName was cancelled")
        throw e
    } catch (e: Exception) {
        val errorMsg = "$operationName failed: ${e.localizedMessage}"
        print(errorMsg)
        showToast(errorMsg)
        cleanupOnFailure()
        throw e
    }

    private fun cleanupOnFailure() {
        try {
            unzipFolder.listFiles()?.forEach { it.delete() }
            outputDir.listFiles()?.forEach { it.delete() }

            if (bundleFile.exists() && bundleFile.length() <= 100) bundleFile.delete()
            if (modFile.exists() && modFile.length() <= 100) modFile.delete()
        } catch (_: Exception) {
        }
    }

    fun showToast(message: String) {
        CoroutineScope(Dispatchers.Main).launch {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}