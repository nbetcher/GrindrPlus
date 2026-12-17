package com.grindrplus.hooks

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.grindrplus.BuildConfig
import com.grindrplus.GrindrPlus
import com.grindrplus.GrindrPlus.restartGrindr
import com.grindrplus.core.Config
import com.grindrplus.core.SettingsSource
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.HookGate
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hookConstructor
import java.io.File

class StatusDialog : Hook(
    "Status Dialog",
    "Check whether GrindrPlus is alive or not"
) {
    private val tabView = "com.google.android.material.tabs.TabLayout\$TabView"

    override fun init() {
        findClass(tabView).hookConstructor(HookStage.AFTER) { param ->
            val tabView = param.thisObject() as View

            tabView.post {
                val parent = tabView.parent as? ViewGroup
                val position = parent?.indexOfChild(tabView) ?: -1

                if (position == 0) {
                    tabView.setOnLongClickListener { v ->
                        showGrindrPlusDialog(v.context)
                        false
                    }
                }
            }
        }
    }

    private fun showGrindrPlusDialog(context: Context) {
        GrindrPlus.currentActivity?.runOnUiThread {
            try {
                val packageManager = context.packageManager
                val packageInfo = packageManager.getPackageInfo(context.packageName, 0)

                val appVersionName = packageInfo.versionName
                val appVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    packageInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    packageInfo.versionCode.toLong()
                }

                val packageName = context.packageName
                val deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}"
                val androidVersion = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
                val moduleVersion = try {
                    BuildConfig.VERSION_NAME
                } catch (e: Exception) {
                    "Unknown"
                }

                val managerConnected = GrindrPlus.managerLink.isConnected
                val bridgeStatus = if (managerConnected) {
                    "Connected"
                } else {
                    "Disconnected"
                }

                val settingsStatus = when (Config.source) {
                    SettingsSource.LIVE -> "Live"
                    SettingsSource.SAVED_COPY -> "Saved copy"
                    SettingsSource.DEFAULTS -> "Defaults"
                }

                val androidDeviceIdStatus = (Config.get("android_device_id", "") as String)
                    .let { id -> if (id.isNotEmpty()) "Spoofing ($id)" else "Not Spoofing (stock)" }

                val message = buildString {
                    appendLine("GrindrPlus is active and running")
                    appendLine()
                    appendLine("App Information:")
                    appendLine("• Version: $appVersionName ($appVersionCode)")
                    appendLine("• Package: $packageName")
                    appendLine("• Android ID: $androidDeviceIdStatus")
                    appendLine()
                    appendLine("Module Information:")
                    appendLine("• GrindrPlus: $moduleVersion")
                    appendLine("• Bridge Status: $bridgeStatus")
                    appendLine("• Settings: $settingsStatus")
                    if (managerConnected) {
                        appendLine("• LSPosed: ${GrindrPlus.managerLink.isLSPosed()}")
                    }
                    val nameTable = GrindrNames.table
                    if (nameTable != null) {
                        appendLine("• Name table: revision ${nameTable.revision}")
                    }
                    appendLine()
                    if (nameTable != null) {
                        val switchedOff = nameTable.features.keys
                            .filter { it != HookGate.CORE }
                            .sorted()
                            .mapNotNull { owner ->
                                nameTable.missingFor(owner).takeIf { it.isNotEmpty() }?.let { owner to it }
                            }
                        if (switchedOff.isNotEmpty()) {
                            appendLine("Switched off on this Grindr version:")
                            switchedOff.forEach { (owner, missing) ->
                                appendLine("• $owner (missing ${missing.joinToString()})")
                            }
                            appendLine()
                        }
                    }
                    appendLine("Device Information:")
                    appendLine("• Device: $deviceModel")
                    appendLine("• Android: $androidVersion")
                    appendLine()
                    appendLine("Long press this tab to show this dialog")
                    appendLine()
                    appendLine("\"Clear cache & restart\" deletes Grindr's temporary files and restarts Grindr. Settings, chats and saved media are kept.")
                }

                AlertDialog.Builder(context)
                    .setTitle("GrindrPlus")
                    .setMessage(message)
                    .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
                    .setNegativeButton("Clear cache & restart") { dialog, _ ->
                        dialog.dismiss()
                        performCacheClearOperation(context)
                    }
                    .setIcon(android.R.drawable.ic_dialog_info)
                    .show()

            } catch (e: Exception) {
                AlertDialog.Builder(context)
                    .setTitle("GrindrPlus")
                    .setMessage("GrindrPlus is active and running\n\nError retrieving details: ${e.message}")
                    .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
                    .show()
            }
        }
    }

    private fun performCacheClearOperation(context: Context) {
        GrindrPlus.executeAsync {
            val operationResult = CacheClearResult()

            try {
                val cacheDirs = getCacheDirectories(context)

                cacheDirs.forEach { cacheDir ->
                    if (cacheDir.exists() && cacheDir.canWrite()) {
                        val clearResult = clearDirectoryContents(cacheDir, topLevel = true)
                        operationResult.addResult(clearResult)
                    }
                }

                val totalSizeMB = operationResult.totalSize / (1024 * 1024)
                logi("Cache operation completed: ${operationResult.totalFiles} files removed, ${totalSizeMB}MB freed")
                restartGrindr(100, "Restarting Grindr... (${totalSizeMB}MB freed)")
            } catch (e: Exception) {
                loge("Cache clear operation failed: ${e.message}")
                GrindrPlus.runOnMainThread {
                    GrindrPlus.showToast(Toast.LENGTH_LONG, "Cache clear operation failed: ${e.localizedMessage}")
                }
            }
        }
    }

    private fun getCacheDirectories(context: Context): List<File> {
        val directories = mutableListOf<File>()

        context.cacheDir?.let { directories.add(it) }
        context.externalCacheDir?.let { directories.add(it) }

        return directories
    }

    /**
     * Deletes what is inside [directory]. At the [topLevel] of a cache folder, entries that
     * [RestartCleanup.isKept] says must stay (LSPatch's copy of Grindr's APK) are skipped.
     */
    private fun clearDirectoryContents(directory: File, topLevel: Boolean = false): ClearOperationResult {
        val result = ClearOperationResult()

        if (!directory.exists() || !directory.isDirectory) {
            return result
        }

        try {
            directory.listFiles()?.forEach { file ->
                if (topLevel && RestartCleanup.isKept(file.name)) {
                    logi("Keeping ${file.name} in the cache folder")
                    return@forEach
                }
                val fileSize = if (file.isFile) file.length() else 0L

                val deleted = if (file.isDirectory) {
                    val subResult = clearDirectoryContents(file)
                    result.addSubResult(subResult)
                    file.delete()
                } else {
                    file.delete()
                }

                if (deleted) {
                    result.filesCleared++
                    result.bytesCleared += fileSize
                }
            }
        } catch (e: SecurityException) {
            logw("Permission denied accessing directory: ${directory.absolutePath}")
        } catch (e: Exception) {
            logw("Error processing directory: ${directory.absolutePath} - ${e.message}")
        }

        return result
    }

    private data class ClearOperationResult(
        var filesCleared: Int = 0,
        var bytesCleared: Long = 0L
    ) {
        fun addSubResult(other: ClearOperationResult) {
            filesCleared += other.filesCleared
            bytesCleared += other.bytesCleared
        }
    }

    private data class CacheClearResult(
        var totalFiles: Int = 0,
        var totalSize: Long = 0L
    ) {
        fun addResult(result: ClearOperationResult) {
            totalFiles += result.filesCleared
            totalSize += result.bytesCleared
        }
    }
}

/** What "Clear cache & restart" must not delete. */
internal object RestartCleanup {
    /**
     * Top-level entries of Grindr's cache folder that are kept. Under LSPatch, Grindr reads its
     * own APK (resources, sounds) from `cache/lspatch/`; deleting it while Grindr runs breaks
     * resource loading (e.g. "file can't be opened, probably compressed" when a sound plays).
     */
    private val KEPT_CACHE_ENTRIES = setOf("lspatch")

    fun isKept(name: String): Boolean = KEPT_CACHE_ENTRIES.any { it.equals(name, ignoreCase = true) }
}
