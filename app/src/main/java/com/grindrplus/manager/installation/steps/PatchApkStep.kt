package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.patch.ApkPatcher
import org.lsposed.patch.KeystoreSpec
import org.lsposed.patch.PatchSpec
import org.lsposed.patch.util.Logger
import java.io.File
import java.io.IOException

// 5th. The Maps key is applied earlier by ApplyMapsApiKeyStep, before any signing.
class PatchApkStep(
    private val unzipFolder: File,
    private val outputDir: File,
    private val modFile: File,
    private val keyStoreFile: () -> File,
    private val embedLSPatch: Boolean = true,
    private val debuggable: Boolean = false,
) : BaseStep() {
    override val name = "Patching Grindr APK"

    override suspend fun doExecute(context: Context, print: Print) {
        print("Cleaning output directory...")
        outputDir.deleteRecursively()
        outputDir.mkdirs()

        val apkFiles = unzipFolder.listFiles()?.filter { it.name.endsWith(".apk") && it.exists() && it.length() > 0 }

        if (apkFiles.isNullOrEmpty()) {
            throw IOException("No valid APK files found to patch")
        }

        if (!embedLSPatch) {
            print("Skipping LSPatch as embedLSPatch is disabled")

            apkFiles.forEach { apkFile ->
                val outputFile = File(outputDir, apkFile.name)
                apkFile.copyTo(outputFile, overwrite = true)
                print("Copied ${apkFile.name} to output directory")
            }

            val copiedFiles = outputDir.listFiles()
            if (copiedFiles.isNullOrEmpty()) {
                throw IOException("Copying APKs failed - no output files generated")
            }

            print("Copying completed successfully")
            print("Copied ${copiedFiles.size} files")

            copiedFiles.forEachIndexed { index, file ->
                print("  ${index + 1}. ${file.name} (${file.length() / 1024}KB)")
            }

            return
        }

        print("Starting LSPatch process with ${apkFiles.size} APK files")

        // The new LSPatch silently skips a missing/invalid module (it only logs), producing a
        // module-less patch that looks successful. Fail loud instead.
        if (!modFile.exists() || modFile.length() == 0L) {
            throw IOException("Mod file missing or empty, cannot embed it: ${modFile.absolutePath}")
        }

        val logger = object : Logger() {
            override fun d(message: String?) {
                message?.let { print("DEBUG: $it") }
            }

            override fun i(message: String?) {
                message?.let { print("INFO: $it") }
            }

            override fun e(message: String?) {
                message?.let { print("ERROR: $it") }
            }
        }

        val keyStore = keyStoreFile()
        print("Using mod file: ${modFile.absolutePath}")
        print("Using keystore: ${keyStore.absolutePath}")

        withContext(Dispatchers.IO) {
            // New LSPatch API (JingMatrix fork): build a PatchSpec, then run ApkPatcher.
            // Mirrors the old CLI: sigbypass level 2, force overwrite, verbose, embed the mod, custom keystore.
            val spec = PatchSpec.builder()
                .apks(apkFiles)
                .outputDir(outputDir)
                .modules(listOf(modFile))
                .keystore(KeystoreSpec.of(keyStore, "password", "alias", "password"))
                .sigBypassLevel(2)
                // Always written into the manifest, so a clone's own choice must be passed on.
                .debuggable(debuggable)
                .forceOverwrite(true)
                .verbose(true)
                .build()
            ApkPatcher(logger, spec).patch()
        }

        val patchedFiles = outputDir.listFiles()
        if (patchedFiles.isNullOrEmpty()) {
            throw IOException("Patching failed - no output files generated")
        }

        print("Patching completed successfully")
        print("Generated ${patchedFiles.size} patched files")

        patchedFiles.forEachIndexed { index, file ->
            print("  ${index + 1}. ${file.name} (${file.length() / 1024}KB)")
        }
    }
}
