package com.grindrplus.manager.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.Logger
import com.grindrplus.manager.ManagerProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Folder names of log exports in the cache; "Clear Logs" removes everything starting with this. */
private const val LOG_EXPORT_PREFIX = "log_export"
private const val REPORTS_FOLDER = "logs"
private const val MAX_IMPORT_BYTES = 5 * 1024 * 1024

/**
 * Saves and opens files the user picks. Everything but reading and writing runs on the main
 * thread. The screen behind the picker may have been rebuilt when a result arrives, so callbacks
 * must not rely on it (use a view model or a Toast on the application context).
 */
object FileOperationHandler {
    private lateinit var appContext: Context

    private lateinit var importFileLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var exportFileLauncher: ActivityResultLauncher<String>
    private lateinit var exportZipLauncher: ActivityResultLauncher<String>

    /** One export waiting for the user to pick a file. [discard] removes what it left behind. */
    private class PendingExport(
        val write: (OutputStream) -> Unit,
        val discard: () -> Unit,
        val onDone: (Boolean) -> Unit
    )

    private var pendingFile: PendingExport? = null
    private var pendingZip: PendingExport? = null
    private var pendingImport: ((Result<String>) -> Unit)? = null

    /**
     * Call from onCreate. [freshStart] is true when the screen isn't being restored: a picker
     * opened before is gone then, and what waited for it must not block later exports.
     */
    fun init(activity: ComponentActivity, freshStart: Boolean) {
        appContext = activity.applicationContext

        if (freshStart) {
            pendingFile?.discard?.invoke()
            pendingZip?.discard?.invoke()
            pendingFile = null
            pendingZip = null
            pendingImport = null
        }

        // Keep this order: results after a rotation are matched by it.
        importFileLauncher = activity.registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val onResult = pendingImport
            pendingImport = null
            if (uri != null) finishImport(uri, onResult)
        }

        exportFileLauncher = activity.registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            val export = pendingFile
            pendingFile = null
            finishExport(uri, export)
        }

        exportZipLauncher = activity.registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")
        ) { uri ->
            val export = pendingZip
            pendingZip = null
            finishExport(uri, export)
        }
    }

    /**
     * Asks the user where to save [content], then writes it. [onDone] gets true only once the
     * file was written; false when no file was chosen or writing failed. Ignored while another
     * export is still waiting for its file.
     */
    fun exportFile(filename: String, content: String, onDone: (Boolean) -> Unit) {
        if (pendingFile != null) return
        val export = PendingExport(
            write = { it.write(content.toByteArray()) },
            discard = {},
            onDone = onDone
        )
        pendingFile = export
        if (!launchPicker { exportFileLauncher.launch(filename) }) {
            pendingFile = null
            onDone(false)
        }
    }

    /** Same as [exportFile] for a ZIP from [createLogsZip], which is removed afterwards. */
    fun exportZipFile(filename: String, zipFile: File, onDone: (Boolean) -> Unit) {
        if (pendingZip != null) {
            deleteLogExport(zipFile)
            return
        }
        val export = PendingExport(
            write = { output -> zipFile.inputStream().use { it.copyTo(output) } },
            discard = { deleteLogExport(zipFile) },
            onDone = onDone
        )
        pendingZip = export
        if (!launchPicker { exportZipLauncher.launch(filename) }) {
            pendingZip = null
            export.discard()
            onDone(false)
        }
    }

    /**
     * Lets the user pick a file and hands over its text, or the error that stopped it.
     * [onResult] isn't called when no file is chosen.
     */
    fun importFile(mimeTypes: Array<String>, onResult: (Result<String>) -> Unit) {
        pendingImport = onResult
        if (!launchPicker { importFileLauncher.launch(mimeTypes) }) {
            pendingImport = null
            onResult(Result.failure(IOException("No file picker on this phone")))
        }
    }

    /** False when the picker can't open, for example because the Files app is switched off. */
    private fun launchPicker(launch: () -> Unit): Boolean = try {
        launch()
        true
    } catch (e: ActivityNotFoundException) {
        Logger.e("No file picker: ${e.message}")
        false
    } catch (e: IllegalStateException) {
        Logger.e("Couldn't open the file picker: ${e.message}")
        false
    }

    private fun finishExport(uri: Uri?, export: PendingExport?) {
        if (export == null) {
            // Android closed the app while the picker was open: what to save is gone.
            if (uri == null) return
            ManagerProcess.scope.launch {
                withContext(Dispatchers.IO) { removeIfEmpty(uri) }
                toast("Not saved: the app was closed in between. Please export again.")
            }
            return
        }
        ManagerProcess.scope.launch {
            val saved = withContext(Dispatchers.IO) {
                val ok = uri != null && save(uri, export.write)
                export.discard()
                ok
            }
            export.onDone(saved)
        }
    }

    private fun finishImport(uri: Uri, onResult: ((Result<String>) -> Unit)?) {
        if (onResult == null) {
            toast("Not imported. Please try again.")
            return
        }
        ManagerProcess.scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: throw IOException("The storage app gave no file")
                    Result.success(input.use { readTextUpTo(it, MAX_IMPORT_BYTES) })
                } catch (e: Exception) {
                    Logger.e("Failed to read file: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                    Result.failure(e)
                }
            }
            onResult(result)
        }
    }

    private fun save(uri: Uri, write: (OutputStream) -> Unit): Boolean = try {
        openForWriting(uri).use(write)
        true
    } catch (e: Exception) {
        Logger.e("Failed to write file: ${e.message}")
        Logger.writeRaw(e.stackTraceToString())
        removeIfEmpty(uri)
        false
    }

    /** Opens [uri] so that nothing of a longer old file stays behind the new content. */
    private fun openForWriting(uri: Uri): OutputStream {
        val resolver = appContext.contentResolver
        val stream = try {
            resolver.openOutputStream(uri, "wt")
        } catch (_: Exception) {
            // Some storage apps don't know "wt".
            resolver.openOutputStream(uri, "w")?.also {
                runCatching { (it as? FileOutputStream)?.channel?.truncate(0) }
            }
        }
        return stream ?: throw IOException("The storage app gave no file")
    }

    /**
     * Removes the file the picker created when nothing was written to it. Only when it is known
     * to be empty: the user may have picked an older backup.
     */
    private fun removeIfEmpty(uri: Uri) {
        runCatching {
            val resolver = appContext.contentResolver
            val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
            if (size == 0L) DocumentsContract.deleteDocument(resolver, uri)
        }
    }

    /** Removes the folder [createLogsZip] made for [zipFile]. */
    private fun deleteLogExport(zipFile: File) {
        zipFile.parentFile
            ?.takeIf { it.name.startsWith(LOG_EXPORT_PREFIX) }
            ?.deleteRecursively()
    }

    private fun toast(text: String) =
        Toast.makeText(appContext, text, Toast.LENGTH_LONG).show()

    /** Packs the logs into a ZIP in a folder of its own; null when that failed. */
    suspend fun createLogsZip(context: Context): File? = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "${LOG_EXPORT_PREFIX}_${System.nanoTime()}")
        try {
            tempDir.mkdirs()

            val zipFile = File(tempDir, "grindrplus_logs.zip")

            val deviceInfoFile = File(tempDir, "device_info.json")

            val mainJson = JSONObject()

            val deviceSection = JSONObject().apply {
                put("manufacturer", Build.MANUFACTURER)
                put("model", Build.MODEL)
                put("device", Build.DEVICE)
                put("brand", Build.BRAND)
                put("hardware", Build.HARDWARE)
                put("fingerprint", Build.FINGERPRINT)
            }
            mainJson.put("device", deviceSection)

            val androidSection = JSONObject().apply {
                put("version", Build.VERSION.RELEASE)
                put("sdk_level", Build.VERSION.SDK_INT)
                put("security_patch", Build.VERSION.SECURITY_PATCH)
                put("is_lsposed", isLSPosed())
            }
            mainJson.put("android", androidSection)

            val appsSection = JSONObject().apply {
                val grindrPlusPackageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                val grindrPackageInfo = try {
                    context.packageManager.getPackageInfo(GRINDR_PACKAGE_NAME, 0)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }

                val grindrPlusVersionCode = if (Build.VERSION.SDK_INT >= 28) {
                    grindrPlusPackageInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    grindrPlusPackageInfo.versionCode.toLong()
                }

                put("grindrplus_version", "${grindrPlusPackageInfo.versionName} (${grindrPlusVersionCode})")

                if (grindrPackageInfo != null) {
                    val grindrVersionCode = if (Build.VERSION.SDK_INT >= 28) {
                        grindrPackageInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        grindrPackageInfo.versionCode.toLong()
                    }
                    put("grindr_version", "${grindrPackageInfo.versionName} (${grindrVersionCode})")
                } else {
                    put("grindr_version", "not installed")
                }
                put("clones", AppCloneUtils.getExistingClones(context).size)
            }
            mainJson.put("apps", appsSection)

            val systemSection = JSONObject().apply {
                put("timestamp", System.currentTimeMillis())
                put("locale", java.util.Locale.getDefault().toString())
                put("timezone", java.util.TimeZone.getDefault().id)
                val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val memoryInfo = android.app.ActivityManager.MemoryInfo()
                activityManager.getMemoryInfo(memoryInfo)
                put("total_memory_mb", memoryInfo.totalMem / (1024 * 1024))
                put("available_memory_mb", memoryInfo.availMem / (1024 * 1024))
            }
            mainJson.put("system", systemSection)

            deviceInfoFile.writeText(mainJson.toString(4))
            val logFiles = mutableListOf<File>()

            val mainLogFile = File(context.getExternalFilesDir(null), "grindrplus.log")
            if (mainLogFile.exists()) {
                val logCopy = File(tempDir, "grindrplus.log")
                mainLogFile.copyTo(logCopy, overwrite = true)
                logFiles.add(logCopy)
            }

            val backupLogFile = File("${mainLogFile.absolutePath}.bak")
            if (backupLogFile.exists()) {
                val backupCopy = File(tempDir, "grindrplus.log.bak")
                backupLogFile.copyTo(backupCopy, overwrite = true)
                logFiles.add(backupCopy)
            }

            logFiles.add(deviceInfoFile)

            // Reports of failed installs (see ErrorHandler).
            val reportsCopy = File(tempDir, REPORTS_FOLDER)
            File(context.getExternalFilesDir(null), REPORTS_FOLDER)
                .listFiles { file -> file.name.startsWith("grindrplus_log_") && file.name.endsWith(".txt") }
                .orEmpty()
                .sortedByDescending { it.lastModified() }
                .take(6)
                .forEach { report ->
                    // Old reports are removed now and then; one missing doesn't matter.
                    runCatching { report.copyTo(File(reportsCopy, report.name)) }
                        .onSuccess { logFiles.add(it) }
                }

            ZipOutputStream(FileOutputStream(zipFile)).use { zipOut ->
                logFiles.forEach { file ->
                    val entry = ZipEntry(file.relativeTo(tempDir).invariantSeparatorsPath)
                    zipOut.putNextEntry(entry)

                    file.inputStream().use { input ->
                        input.copyTo(zipOut)
                    }

                    zipOut.closeEntry()
                }
            }

            // Only the ZIP is still needed; it goes with its folder after the export.
            logFiles.forEach { it.delete() }
            return@withContext zipFile
        } catch (e: Exception) {
            tempDir.deleteRecursively()
            Logger.apply {
                e("Failed to create logs zip: ${e.message}")
                writeRaw(e.stackTraceToString())
            }
            return@withContext null
        }
    }
}

/** Reads [input] as UTF-8 text; fails when it holds more than [maxBytes]. */
internal fun readTextUpTo(input: InputStream, maxBytes: Int): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (output.size() + count > maxBytes) throw IOException("The file is too big")
        output.write(buffer, 0, count)
    }
    return output.toByteArray().toString(Charsets.UTF_8)
}
