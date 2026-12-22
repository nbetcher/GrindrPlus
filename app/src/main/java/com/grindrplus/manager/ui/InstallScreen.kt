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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.grindrplus.core.Config
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.Logger
import com.grindrplus.manager.MainActivity
import com.grindrplus.manager.ManagerProcess
import com.grindrplus.manager.TAG
import com.grindrplus.manager.installation.Installation
import com.grindrplus.manager.installation.Print
import com.grindrplus.manager.installation.steps.CheckStorageSpaceStep
import com.grindrplus.manager.installation.uninstallReasonFor
import com.grindrplus.manager.server.IndexEntry
import com.grindrplus.manager.server.NotEnoughSpace
import com.grindrplus.manager.server.isStorageFull
import com.grindrplus.manager.ui.components.BannerType
import com.grindrplus.manager.ui.components.CloneDialog
import com.grindrplus.manager.ui.components.MessageBanner
import com.grindrplus.manager.ui.components.VersionSelector
import com.grindrplus.manager.utils.AppCloneUtils
import com.grindrplus.manager.utils.ErrorHandler
import com.grindrplus.manager.utils.InstallPrompt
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
    var isCleaning by mutableStateOf(false)
    var installationSuccessful by mutableStateOf(false)

    /** Set when the server's download was refused: the version list is read again. */
    var versionListStale by mutableStateOf(false)

    /** Install, clone and clean-up all use the same files: only one may run at a time. */
    val isBusy get() = isInstalling || isCloning || isCleaning
}

internal fun isInstallOrCloneRunning(): Boolean =
    InstallJobState.isInstalling || InstallJobState.isCloning

/**
 * What the user picked on this page. It lives as long as the page's tab does, so looking at another
 * tab or turning the phone doesn't quietly go back to the first version.
 */
internal class InstallChoices : ViewModel() {
    var selectedVersion by mutableStateOf<Data?>(null)
    var useCustomFiles by mutableStateOf(false)
    var customVersionName by mutableStateOf("custom")
    var customBundleUri by mutableStateOf<Uri?>(null)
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
    val choices = viewModel<InstallChoices>()
    val selectedVersion = choices.selectedVersion
    val useCustomFiles = choices.useCustomFiles
    val customVersionName = choices.customVersionName
    val customBundleUri = choices.customBundleUri
    val isInstalling = InstallJobState.isInstalling
    val isCloning = InstallJobState.isCloning
    val isBusy = InstallJobState.isBusy
    val installationSuccessful = InstallJobState.installationSuccessful
    val isLSPosed = remember { isLSPosed() }
    var showCloneDialog by rememberSaveable { mutableStateOf(false) }
    var installation by remember { mutableStateOf<Installation?>(null) }
    var installationFailed by remember { mutableStateOf(false) }
    var warningBannerVisible by remember { mutableStateOf(true) }
    var lsposedBannerVisible by remember { mutableStateOf(isLSPosed) }
    var infoBannerVisible by remember { mutableStateOf(true) }
    var showCustomFileDialog by rememberSaveable { mutableStateOf(false) }

    // Set while asking whether to go on with a Grindr version that won't start; holds what to do then.
    var startAnyway by remember { mutableStateOf<(() -> Unit)?>(null) }

    // 3. Side Effects
    LaunchedEffect(Unit) {
        InstallPrompt.watch(context)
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

    // Each new list: keep the same Grindr version picked (with its new details), else the
    // newest one that starts when patched.
    LaunchedEffect(listGeneration) {
        if (versionData.isEmpty()) return@LaunchedEffect
        val previousCode = choices.selectedVersion?.entry?.versionCode
        val match = versionData.firstOrNull { it.entry?.versionCode == previousCode }
        if (match != null) {
            choices.selectedVersion = match
        } else {
            val entry = IndexEntry.preselect(versionData.mapNotNull { it.entry })
            val picked = versionData.firstOrNull { it.entry == entry } ?: versionData.first()
            choices.selectedVersion = picked
            addLog("Auto-selected version: ${picked.modVer}", LogType.INFO)
        }
    }

    LaunchedEffect(selectedVersion) {
        val entry = selectedVersion?.entry ?: return@LaunchedEffect
        installation = null
        installationFailed = false

        // Building it reads and makes files, and it can fail. Not on the main thread.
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
        if (InstallJobState.isBusy) return
        val bundleUri = customBundleUri
        if (bundleUri == null) {
            showToast(context, "Please pick a Grindr bundle first")
            return
        }
        val versionName = customVersionName

        InstallJobState.isInstalling = true
        InstallJobState.installationSuccessful = false
        addLog("Starting custom installation with version name: $versionName...", LogType.INFO)

        ManagerProcess.scope.launch {
            var bundleFile: File? = null
            try {
                bundleFile = copyCustomBundle(appContext, bundleUri)

                val customInstallation = createInstallation(appContext, "custom", null)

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
                // The copy is only needed for this install.
                withContext(NonCancellable + Dispatchers.IO) {
                    bundleFile?.delete()
                }
                InstallJobState.isInstalling = false
            }
        }
    }

    fun startCloning(
        cloneInstallation: Installation,
        packageName: String,
        appName: String,
        debuggable: Boolean,
        embedLSPatch: Boolean
    ) {
        if (InstallJobState.isBusy) return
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
                addLog("Grindr clone installed successfully!", LogType.SUCCESS)
            } else {
                addLog("Failed to clone Grindr", LogType.ERROR)
            }
        }
    }

    /** Runs [start], after asking when [version] is known not to start once it is patched. */
    fun startOrAsk(version: Data?, start: () -> Unit) {
        if (version?.entry?.startsWhenPatched == false) startAnyway = start else start()
    }

    startAnyway?.let { start ->
        AlertDialog(
            onDismissRequest = { startAnyway = null },
            title = { Text("Can't start when patched") },
            text = {
                Text(
                    "This Grindr version closes right after it opens once it is patched. " +
                            "If you install it over a Grindr that works, the only way back is to uninstall " +
                            "Grindr, which deletes its data on this phone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    startAnyway = null
                    start()
                }) {
                    Text("Go on anyway")
                }
            },
            dismissButton = {
                Button(onClick = { startAnyway = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showCloneDialog) {
        CloneDialog(
            context = context,
            onDismiss = { showCloneDialog = false },
            onStartCloning = { packageName, appName, debuggable, embedLSPatch ->
                showCloneDialog = false
                if (InstallJobState.isBusy) return@CloneDialog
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
                val version = selectedVersion
                val installedCode = installedVersionCode(context, packageName)
                val newCode = version?.entry?.versionCode
                if (installedCode != null && newCode != null && installedCode > newCode) {
                    showToast(context, "This clone has a newer Grindr. Pick a newer version first.")
                    return@CloneDialog
                }
                startOrAsk(version) {
                    startCloning(cloneInstallation, packageName, appName, debuggable, embedLSPatch)
                }
            }
        )
    }

    if (showCustomFileDialog) {
        FileDialog(
            context = context,
            onDismiss = { showCustomFileDialog = false },
            onSelect = { versionName, bundleUri ->
                choices.customVersionName = versionName
                choices.customBundleUri = bundleUri
                choices.useCustomFiles = true
                showCustomFileDialog = false
                addLog("Custom files selected. Version: $versionName", LogType.INFO)
                addLog("Bundle: ${bundleUri.lastPathSegment}", LogType.INFO)
            }
        )
    }

    if (isLoading && versionData.isEmpty() && !isBusy) {
        Box(modifier = Modifier.padding(innerPadding)) { LoadingScreen() }
        return
    }

    BoxWithConstraints(
        modifier = Modifier
            .padding(innerPadding)
            .fillMaxSize()
    ) {
        // In landscape or a small window the buttons don't fit below the log: the page scrolls then.
        val scrolls = maxHeight < 560.dp
        val scrollState = rememberScrollState()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (scrolls) Modifier.verticalScroll(scrollState) else Modifier)
                .padding(16.dp)
        ) {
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
                    enabled = !isBusy && !isLoading,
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

            if (isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VersionSelector(
                    versions = if (useCustomFiles)
                        listOf(Data(customVersionName, "", "")) + versionData.map { it.forPicker() }
                    else
                        versionData.map { it.forPicker() },
                    selectedVersion = if (useCustomFiles && customBundleUri != null)
                        Data(customVersionName, "", "")
                    else
                        selectedVersion?.forPicker(),
                    onVersionSelected = { selected ->
                        if (selected.modVer == "custom") {
                            // Also when a bundle is already picked: this is the way to change it.
                            showCustomFileDialog = true
                        } else if (selected.entry != null) {
                            val picked = versionData.firstOrNull { it.entry == selected.entry } ?: selected
                            choices.selectedVersion = picked
                            choices.useCustomFiles = false
                            addLog("Selected version ${picked.modVer}", LogType.INFO)
                        }
                        // Else it is the custom bundle that is already in use.
                    },
                    isEnabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    label = "Select a Grindr version",
                    customOption = "Use Custom Files..."
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            ConsoleOutput(
                logEntries = logEntries,
                // A list inside a scrolling page needs a fixed height.
                modifier = if (scrolls) Modifier.height(200.dp) else Modifier.weight(0.5f),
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
                    onClick = { startCleanUp(appContext, selectedVersion) },
                    enabled = !isBusy,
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
                        if (InstallJobState.isBusy) return@Button
                        if (useCustomFiles && customBundleUri != null) {
                            startCustomInstallation()
                        } else if (selectedVersion == null) {
                            showToast(context, "Please select a version first")
                        } else {
                            startOrAsk(selectedVersion) {
                                startInstallation(selectedVersion, appContext, print)
                            }
                        }
                    },
                    enabled = (selectedVersion != null || (useCustomFiles && customBundleUri != null)) &&
                            !isBusy,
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
                        text = if (isInstalling) "Installing..." else "Install",
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }

            if (AppCloneUtils.isGrindrInstalled(context)) {
                if (installationSuccessful && !isInstalling) {
                    Spacer(modifier = Modifier.height(8.dp))

                    Button(
                        onClick = { launchGrindr(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Open Grindr",
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = { showCloneDialog = true },
                    enabled = !isBusy,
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

/** The entry as the version picker shows it: versions that won't start once patched say so. */
private fun Data.forPicker(): Data =
    if (entry?.startsWhenPatched == false) copy(modVer = "$modVer (Can't start when patched)") else this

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
 * Builds an [Installation] off the main thread (it reads and makes files).
 * [entry] is the server version to install; `null` for the custom install.
 */
private suspend fun createInstallation(
    appContext: Context,
    version: String,
    entry: IndexEntry?,
): Installation = withContext(Dispatchers.IO) {
    val mapsApiKey = (Config.get("maps_api_key", "") as String).trim().ifBlank { null }
    Installation(appContext, version, entry, mapsApiKey, onBundleRefused = {
        mainHandler.post { InstallJobState.versionListStale = true }
    })
}

private fun startInstallation(
    version: Data,
    appContext: Context,
    print: Print
) {
    if (InstallJobState.isBusy) return
    InstallJobState.isInstalling = true
    InstallJobState.installationSuccessful = false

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
        } finally {
            InstallJobState.isInstalling = false
        }
    }
}

private fun startCleanUp(appContext: Context, selectedVersion: Data?) {
    if (InstallJobState.isBusy) return
    InstallJobState.isCleaning = true

    // The picked version stays: installing it again then needs no new download.
    val keep = selectedVersion?.entry
    ManagerProcess.scope.launch {
        try {
            val (freed, kept) = withContext(Dispatchers.IO) {
                val code = keep?.versionCode?.toString()
                val freed = StorageUtils.cleanupOldInstallationFiles(appContext, code)
                freed to (code != null && File(StorageUtils.installFolder(appContext), "grindr-$code.zip").isFile)
            }
            val result = if (freed > 0) "Freed ${maxOf(1L, freed / (1024 * 1024))} MB" else "Nothing to clean up"
            addLog(result, LogType.SUCCESS)
            if (kept) addLog("Kept the Grindr ${keep?.versionName} download", LogType.INFO)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("Failed to clean up: ${e.localizedMessage}", LogType.ERROR)
        } finally {
            InstallJobState.isCleaning = false
        }
    }
}

/**
 * Copies the picked bundle into the install folder, which is never backed up: a big file in the normal
 * folder would keep Android from backing up the signing key next to it.
 */
private suspend fun copyCustomBundle(context: Context, uri: Uri): File = withContext(Dispatchers.IO) {
    // Leftovers of an install that was cut off would count as used space.
    StorageUtils.clearWorkFiles(context)
    val folder = StorageUtils.installFolder(context)
    val copy = File(folder, "grindr-custom.zip")
    copy.delete()

    val size = try {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (_: Exception) {
        -1L // Not every file app can tell.
    }
    if (size > 0) CheckStorageSpaceStep.requireSpaceFor(size, folder)

    try {
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            copy.outputStream().use { outputStream ->
                inputStream.copyTo(outputStream)
            }
        } ?: throw IOException("Couldn't open the picked file")
    } catch (e: Throwable) {
        copy.delete()
        throw if (isStorageFull(e)) NotEnoughSpace() else e
    }
    copy
}

private fun handleInstallationError(e: Throwable, context: Context) {
    val errorMessage = "ERROR: ${e.localizedMessage ?: "Unknown error"}"
    addLog(errorMessage, LogType.ERROR)

    val uninstallReason = uninstallReasonFor(errorMessage)
    if (uninstallReason != null) {
        // Shared state: the current screen (even a recreated one) shows the dialog.
        mainHandler.post { MainActivity.uninstallReason.value = uninstallReason }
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

/** The version code of [packageName] on this phone, or null when it isn't installed. */
private fun installedVersionCode(context: Context, packageName: String): Long? = try {
    PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(packageName, 0))
} catch (_: PackageManager.NameNotFoundException) {
    null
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