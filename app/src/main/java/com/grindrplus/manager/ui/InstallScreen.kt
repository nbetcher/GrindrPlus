package com.grindrplus.manager.ui

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.grindrplus.core.Config
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.Logger
import com.grindrplus.manager.MainActivity
import com.grindrplus.manager.ManagerProcess
import com.grindrplus.manager.TAG
import com.grindrplus.manager.installation.Installation
import com.grindrplus.manager.installation.Print
import com.grindrplus.manager.server.IndexEntry
import com.grindrplus.manager.ui.components.BannerType
import com.grindrplus.manager.ui.components.CloneDialog
import com.grindrplus.manager.ui.components.MessageBanner
import com.grindrplus.manager.ui.components.VersionSelector
import com.grindrplus.manager.utils.ErrorHandler
import com.grindrplus.manager.utils.StorageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import com.grindrplus.manager.ui.components.FileDialog
import com.grindrplus.manager.utils.isLSPosed

private val logEntries = mutableStateListOf<LogEntry>()
private val mainHandler = Handler(Looper.getMainLooper())

/**
 * Install state for the whole process. The work runs in [ManagerProcess.scope], so this must
 * outlive the screen too: after a rotation the buttons still show what is running.
 */
private object InstallJobState {
    var isInstalling by mutableStateOf(false)
    var isCloning by mutableStateOf(false)
    var installationSuccessful by mutableStateOf(false)

    /** Set when the server's download was refused: the version list is read again. */
    var versionListStale by mutableStateOf(false)
}

@Composable
fun InstallPage(context: Activity, innerPadding: PaddingValues, viewModel: InstallScreenViewModel = viewModel()) {
    // 1. State from ViewModel
    val isLoading by viewModel.isLoading.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val serverConfigured by viewModel.serverConfigured.collectAsState()
    val listGeneration by viewModel.listGeneration.collectAsState()
    val versionData = viewModel.versionData

    // Long-running work must not hold on to this screen.
    val appContext = context.applicationContext

    // 2. UI-Specific State
    var selectedVersion by remember { mutableStateOf<Data?>(null) }
    val isInstalling = InstallJobState.isInstalling
    val isCloning = InstallJobState.isCloning
    val installationSuccessful = InstallJobState.installationSuccessful
    val isLSPosed = remember { isLSPosed() }
    var showCloneDialog by remember { mutableStateOf(false) }
    var installation by remember { mutableStateOf<Installation?>(null) }
    var installationFailed by remember { mutableStateOf(false) }
    var warningBannerVisible by remember { mutableStateOf(true) }
    var lsposedBannerVisible by remember { mutableStateOf(isLSPosed) }
    var infoBannerVisible by remember { mutableStateOf(true) }
    var showCustomFileDialog by remember { mutableStateOf(false) }
    var useCustomFiles by remember { mutableStateOf(false) }
    var customVersionName by remember { mutableStateOf("custom") }
    var customBundleUri by remember { mutableStateOf<Uri?>(null) }

    // 3. Side Effects
    LaunchedEffect(Unit) {
        viewModel.loadVersionData(appContext)
    }

    // A refused download may mean the server now has a corrected copy: read the list again.
    val versionListStale = InstallJobState.versionListStale
    LaunchedEffect(versionListStale) {
        if (versionListStale) {
            InstallJobState.versionListStale = false
            viewModel.loadVersionData(appContext)
        }
    }

    // Each new list: keep the same Grindr version picked (with its new details), else the latest.
    LaunchedEffect(listGeneration) {
        if (versionData.isEmpty()) return@LaunchedEffect
        val previousCode = selectedVersion?.entry?.versionCode
        val match = versionData.firstOrNull { it.entry?.versionCode == previousCode }
        if (match != null) {
            selectedVersion = match
        } else {
            selectedVersion = versionData.first()
            addLog("Auto-selected latest version: ${selectedVersion?.modVer}", LogType.INFO)
        }
    }

    LaunchedEffect(selectedVersion) {
        val entry = selectedVersion?.entry ?: return@LaunchedEffect
        installation = null
        installationFailed = false

        // Building it may create the signing key: slow, and it can fail. Not on the main thread.
        installation = try {
            createInstallation(appContext, entry.versionCode.toString(), entry)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            addLog("Couldn't get ready to install: ${e.localizedMessage ?: e.javaClass.simpleName}", LogType.ERROR)
            showToast(appContext, "Couldn't get ready to install. See the log below.")
            installationFailed = true
            null
        }
    }

    val print: Print = { output ->
        val logType = ConsoleLogger.parseLogType(output)
        mainHandler.post {
            addLog(output, logType)
        }
    }

    fun startCustomInstallation() {
        val bundleUri = customBundleUri
        if (bundleUri == null) {
            showToast(context, "Please pick a Grindr bundle first")
            return
        }
        val versionName = customVersionName

        InstallJobState.isInstalling = true
        addLog("Starting custom installation with version name: $versionName...", LogType.INFO)

        ManagerProcess.scope.launch {
            var bundleFile: File? = null
            try {
                bundleFile = createTempFileFromUri(appContext, bundleUri, "grindr-$versionName.zip")

                val customInstallation = createInstallation(appContext, versionName, null)

                withContext(Dispatchers.IO) {
                    customInstallation.installCustom(
                        bundleFile,
                        print
                    )
                }

                addLog("Custom installation completed successfully!", LogType.SUCCESS)
                showToast(appContext, "Installation complete!")
                InstallJobState.installationSuccessful = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                handleInstallationError(e, appContext)
            } finally {
                // The copies in filesDir are only needed for this install.
                withContext(NonCancellable + Dispatchers.IO) {
                    bundleFile?.delete()
                }
                InstallJobState.isInstalling = false
            }
        }
    }

    if (showCloneDialog) {
        CloneDialog(
            context = context,
            onDismiss = { showCloneDialog = false },
            onStartCloning = { packageName, appName, debuggable, embedLSPatch ->
                showCloneDialog = false
                val cloneInstallation = installation
                if (cloneInstallation == null || useCustomFiles) {
                    val reason = when {
                        useCustomFiles || selectedVersion?.entry == null ->
                            "Pick a Grindr version from your server first."
                        installationFailed ->
                            "Couldn't get ready to clone. See the log below."
                        else -> "Not ready yet. Try again in a moment."
                    }
                    showToast(context, reason)
                    return@CloneDialog
                }
                InstallJobState.isCloning = true
                ManagerProcess.scope.launch {
                    addLog("Starting Grindr cloning process...", LogType.INFO)
                    addLog("Target package: $packageName", LogType.INFO)
                    addLog("Target app name: $appName", LogType.INFO)

                    val success = try {
                        cloneInstallation.cloneGrindr(
                            packageName, appName, debuggable, embedLSPatch,
                            print
                        )
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.i("Cloning failed: ${e.localizedMessage}")
                        addLog("Cloning failed: ${e.localizedMessage}", LogType.ERROR)
                        false
                    } finally {
                        InstallJobState.isCloning = false
                    }

                    if (success) {
                        addLog("Grindr clone created successfully!", LogType.SUCCESS)
                    } else {
                        addLog("Failed to clone Grindr", LogType.ERROR)
                    }
                }
            }
        )
    }

    if (showCustomFileDialog) {
        FileDialog(
            context = context,
            onDismiss = { showCustomFileDialog = false },
            onSelect = { versionName, bundleUri ->
                customVersionName = versionName
                customBundleUri = bundleUri
                useCustomFiles = true
                showCustomFileDialog = false
                addLog("Custom files selected. Version: $versionName", LogType.INFO)
                addLog("Bundle: ${bundleUri.lastPathSegment}", LogType.INFO)
            }
        )
    }

    Column(
        modifier = Modifier
            .padding(innerPadding)
            .padding(16.dp)
            .fillMaxSize()
    ) {
        if (isLoading) {
            LoadingScreen()
        } else {
            MessageBanner(
                text = "• Don't close the app while installation is in progress\n• Grindr WILL crash on first launch after installation",
                isVisible = warningBannerVisible,
                isPulsating = isInstalling || isCloning,
                modifier = Modifier.fillMaxWidth(),
                type = BannerType.WARNING,
                onDismiss = { warningBannerVisible = false }
            )

            if (isLSPosed) {
                MessageBanner(
                    text = "We detected that you are using LSPosed. Only use this screen to create clones, not to install the modded Grindr.",
                    isVisible = lsposedBannerVisible,
                    isPulsating = true,
                    modifier = Modifier.fillMaxWidth(),
                    type = BannerType.ERROR,
                    onDismiss = { lsposedBannerVisible = false }
                )
            }

            val serverError = errorMessage
            if (serverError != null) {
                // The custom install below still works while the server is not answering.
                MessageBanner(
                    text = "Couldn't get the Grindr versions: $serverError",
                    modifier = Modifier.fillMaxWidth(),
                    type = BannerType.ERROR,
                )
                TextButton(
                    onClick = { viewModel.loadVersionData(appContext) },
                    enabled = !isInstalling && !isCloning,
                ) {
                    Text("Try again")
                }
            }

            if (!serverConfigured) {
                MessageBanner(
                    text = "Add your Grindr server in Settings to install from it",
                    isVisible = infoBannerVisible,
                    isPulsating = false,
                    modifier = Modifier.fillMaxWidth(),
                    type = BannerType.INFO,
                    onDismiss = { infoBannerVisible = false }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VersionSelector(
                    versions = if (useCustomFiles)
                        listOf(Data(customVersionName, "", "")) + versionData
                    else
                        versionData,
                    selectedVersion = if (useCustomFiles && customBundleUri != null)
                        Data(customVersionName, "", "")
                    else
                        selectedVersion,
                    onVersionSelected = { selected ->
                        if (selected.modVer == customVersionName && useCustomFiles) {
                        } else if (selected.modVer == "custom") {
                            showCustomFileDialog = true
                        } else {
                            selectedVersion = selected
                            useCustomFiles = false
                            addLog("Selected version ${selected.modVer}", LogType.INFO)
                        }
                    },
                    isEnabled = !isInstalling && !isCloning,
                    modifier = Modifier.fillMaxWidth(),
                    label = "Select a Grindr version",
                    customOption = "Use Custom Files..."
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            ConsoleOutput(
                logEntries = logEntries,
                modifier = Modifier.weight(0.5f),
                onClear = {
                    logEntries.clear()
                    addLog("Successfully cleared logs!", LogType.SUCCESS)
                }
            )

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OutlinedButton(
                    onClick = {
                        val keepVersion = selectedVersion?.entry?.versionCode?.toString()
                        ManagerProcess.scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    StorageUtils.cleanupOldInstallationFiles(
                                        appContext, true, keepVersion
                                    )
                                }
                                addLog(
                                    "Cleaned up old installation files",
                                    LogType.SUCCESS
                                )
                            } catch (e: Exception) {
                                addLog(
                                    "Failed to clean up: ${e.localizedMessage}",
                                    LogType.ERROR
                                )
                            }
                        }
                    },
                    enabled = !isInstalling && !isCloning,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = 0.38f
                        )
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        "Clean Up",
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Button(
                    onClick = {
                        if (installationSuccessful) {
                            launchGrindr(context)
                        } else {
                            if (useCustomFiles && customBundleUri != null) {
                                startCustomInstallation()
                            } else {
                                if (selectedVersion == null) {
                                    showToast(context, "Please select a version first")
                                    return@Button
                                }

                                startInstallation(
                                    selectedVersion!!,
                                    appContext,
                                    print
                                )
                            }
                        }
                    },
                    enabled = ((selectedVersion != null || (useCustomFiles && customBundleUri != null)) ||
                            installationSuccessful) && !isInstalling && !isCloning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = 0.12f
                        ),
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = 0.38f
                        )
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isInstalling) {
                            "Installing..."
                        } else if (installationSuccessful) {
                            "Open Grindr"
                        } else {
                            "Install"
                        },
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }

            if (isGrindrInstalled(context)) {
                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = { showCloneDialog = true },
                    enabled = !isInstalling && !isCloning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Clone",
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text(
                        text = if (isCloning) "Cloning..." else "Clone Grindr",
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun LoadingScreen() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                "Loading available versions...",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "If loading appears stuck, please force close the app and try again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun ErrorScreen(errorMessage: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Error: $errorMessage",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onRetry,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            Text("Retry")
        }
    }
}

/**
 * Builds an [Installation] off the main thread (it may create the signing key).
 * [entry] is the server version to install; `null` for the custom install.
 */
private suspend fun createInstallation(
    appContext: Context,
    version: String,
    entry: IndexEntry?,
): Installation = withContext(Dispatchers.IO) {
    val mapsApiKey = (Config.get("maps_api_key", "") as String).ifBlank { null }
    Installation(appContext, version, entry, mapsApiKey, onBundleRefused = {
        mainHandler.post { InstallJobState.versionListStale = true }
    })
}

private fun startInstallation(
    version: Data,
    appContext: Context,
    print: Print
) {
    InstallJobState.isInstalling = true

    addLog("Starting installation of ${version.modVer}...", LogType.INFO)

    ManagerProcess.scope.launch {
        try {
            val entry = version.entry
                ?: throw IOException("Pick a Grindr version from your server first")
            val installation = createInstallation(
                appContext,
                entry.versionCode.toString(),
                entry
            )

            withContext(Dispatchers.IO) {
                installation.install(
                    print = print
                )
            }

            addLog("Installation completed successfully!", LogType.SUCCESS)
            showToast(appContext, "Installation complete!")
            InstallJobState.installationSuccessful = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            handleInstallationError(e, appContext)
            InstallJobState.installationSuccessful = false
        } finally {
            InstallJobState.isInstalling = false
        }
    }
}

private suspend fun createTempFileFromUri(context: Context, uri: Uri, filename: String): File {
    return withContext(Dispatchers.IO) {
        val tempFile = File(context.filesDir, filename)
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            tempFile.outputStream().use { outputStream ->
                inputStream.copyTo(outputStream)
            }
        } ?: throw IOException("Failed to open input stream for URI: $uri")
        tempFile
    }
}

private fun handleInstallationError(e: Throwable, context: Context) {
    val errorMessage = "ERROR: ${e.localizedMessage ?: "Unknown error"}"
    addLog(errorMessage, LogType.ERROR)

    if (errorMessage.contains("INCOMPATIBLE") || e.message?.contains("INCOMPATIBLE") == true) {
        // Shared state: the current screen (even a recreated one) shows the dialog.
        mainHandler.post { MainActivity.showUninstallDialog.value = true }
    } else {
        showToast(context, "Installation failed: ${e.localizedMessage}")
    }

    ErrorHandler.logError(
        context,
        TAG,
        "Installation failed",
        e
    )
}

private fun addLog(message: String, type: LogType = LogType.INFO) {
    if (message.contains("<>:")) {
        val prefix = message.split("<>:")[0]

        logEntries.find { it.message.startsWith(prefix) }?.let {
            logEntries.remove(it)
        }
    }

    val logEntry = ConsoleLogger.log(message.replace("<>:", ":"), type)
    logEntries.add(logEntry)
}

private fun showToast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

private fun launchGrindr(context: Context) {
    try {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(GRINDR_PACKAGE_NAME)
        if (launchIntent != null) {
            context.startActivity(launchIntent)
        } else {
            showToast(context, "Could not launch Grindr. App may need to be opened manually.")
        }
    } catch (e: Exception) {
        showToast(context, "Error launching Grindr: ${e.localizedMessage}")
    }
}

private fun isGrindrInstalled(context: Context): Boolean {
    return try {
        context.packageManager.getPackageInfo(GRINDR_PACKAGE_NAME, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}

/**
 * One choice in the version list. [modVer] is the label shown ("Grindr 26.0.1", or "custom"
 * for the custom-install entry); [entry] is the server version behind it. [grindrUrl] and
 * [modUrl] are no longer used (kept so the version picker's "custom" entry still builds).
 */
data class Data(
    val modVer: String,
    val grindrUrl: String,
    val modUrl: String,
    val entry: IndexEntry? = null,
)