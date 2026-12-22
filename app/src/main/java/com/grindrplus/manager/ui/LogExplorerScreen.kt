package com.grindrplus.manager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grindrplus.BuildConfig
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.SettingsSource
import com.grindrplus.manager.ManagerProcess
import com.grindrplus.manager.settings.settingChangedMessage
import com.grindrplus.manager.utils.FileOperationHandler
import com.grindrplus.manager.ui.components.UploadLogsDialog
import com.grindrplus.manager.utils.LogUpload
import com.grindrplus.manager.utils.openLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

enum class LogType {
    INFO, WARNING, ERROR, DEBUG, VERBOSE, SUCCESS
}

data class LogEntry(
    val timestamp: String?,
    val message: String,
    val type: LogType
)

/** How much of the log's end the page shows: about 5000 lines. */
private const val LOG_TAIL_BYTES = 512 * 1024

/**
 * The last lines of [file], at most [maxBytes] of them; a line cut at the start is left out.
 * Empty when there is no file, null when it couldn't be read.
 */
internal fun readLogTail(file: File, maxBytes: Int = LOG_TAIL_BYTES): List<String>? {
    if (!file.exists()) return emptyList()
    return try {
        RandomAccessFile(file, "r").use { input ->
            val start = (input.length() - maxBytes).coerceAtLeast(0)
            val bytes = ByteArray((input.length() - start).toInt())
            input.seek(start)
            input.readFully(bytes)
            var text = bytes.toString(Charsets.UTF_8)
            if (start > 0) text = text.substringAfter('\n')
            if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split('\n')
        }
    } catch (_: IOException) {
        null
    }
}

private val LOG_LINE_START = Regex("^([VIWES])/\\d")

/** Turns log lines into entries. A line without its own mark (a stack trace) belongs to the one above. */
internal fun parseLogLines(lines: List<String>): List<LogEntry> {
    var type = LogType.INFO
    return lines.map { line ->
        when (LOG_LINE_START.find(line)?.groupValues?.get(1)) {
            "V" -> type = LogType.VERBOSE
            "I" -> type = LogType.INFO
            "W" -> type = LogType.WARNING
            "E" -> type = LogType.ERROR
            "S" -> type = LogType.SUCCESS
        }
        LogEntry(timestamp = null, message = line, type = type)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugLogsScreen(
    onBack: () -> Unit,
) {
    var logs by remember { mutableStateOf(emptyList<LogEntry>()) }
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var onlyLatestPart by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showUploadConfirm by remember { mutableStateOf(false) }

    var debugModeEnabled by remember {
        mutableStateOf(Config.get("debug_mode", false) as Boolean)
    }

    val isDebugBuild = BuildConfig.DEBUG

    BackHandler(onBack = onBack)

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        // Only while the page is visible: the log also grows while Grindr is in front.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.IO) {
                val log = File(context.getExternalFilesDir(null), "grindrplus.log")
                var lastSeen: Pair<Long, Long>? = null
                while (isActive) {
                    val current = log.length() to log.lastModified()
                    if (current != lastSeen) {
                        // null: the file was being replaced. Keep the lines, try again.
                        readLogTail(log)?.let { lines ->
                            logs = parseLogLines(lines)
                            onlyLatestPart = current.first > LOG_TAIL_BYTES
                            lastSeen = current
                        }
                    }
                    delay(1000)
                }
            }
        }
    }

    if (showExportDialog) {
        ExportLogsDialog(
            onDismissRequest = { showExportDialog = false },
            onZipExport = {
                showExportDialog = false
                if (!exporting) {
                    exporting = true
                    val appContext = context.applicationContext
                    // Not tied to this screen: it may be rebuilt before the ZIP is ready.
                    ManagerProcess.scope.launch {
                        val zipFile = FileOperationHandler.createLogsZip(appContext)
                        exporting = false
                        if (zipFile == null) {
                            Toast.makeText(appContext, "Failed to create logs package", Toast.LENGTH_LONG).show()
                        } else {
                            FileOperationHandler.exportZipFile("grindrplus_logs.zip", zipFile) { saved ->
                                Toast.makeText(
                                    appContext, if (saved) "Saved" else "Not saved", Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            },
            onUrlExport = {
                showExportDialog = false
                showUploadConfirm = true
            }
        )
    }

    if (showUploadConfirm) {
        UploadLogsDialog(
            onDismiss = { showUploadConfirm = false },
            onConfirm = {
                showUploadConfirm = false
                val log = File(context.getExternalFilesDir(null), "grindrplus.log")
                LogUpload.start(context) { withContext(Dispatchers.IO) { log.readText() } }
            }
        )
    }

    if (showReportDialog) {
        ReportIssueDialog(
            onDismiss = { showReportDialog = false },
            onOpenGitHub = {
                openLink(context, "${com.grindrplus.core.Constants.REPO_URL}/issues")
                showReportDialog = false
            }
        )
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 80.dp)
            )
        },
        topBar = {
            TopAppBar(
                title = { Text("Logs") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Back",
                            modifier = Modifier.rotate(180f)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (!isDebugBuild) {
                                val newState = !debugModeEnabled
                                debugModeEnabled = newState
                                Config.put("debug_mode", newState)
                                val saved = Config.lastChangeSaved
                                val message = when {
                                    Config.source != SettingsSource.LIVE || !saved ->
                                        settingChangedMessage(Config.source, saved, usedByGrindr = true)
                                    newState -> "Verbose logging on. Restart Grindr to include it there."
                                    else -> "Verbose logging off. Restart Grindr to turn it off there too."
                                }
                                scope.launch { snackbarHostState.showSnackbar(message) }
                            }
                        },
                        enabled = !isDebugBuild
                    ) {
                        Box {
                            Icon(
                                imageVector = Icons.Default.Code,
                                contentDescription = "Toggle Verbose Logging",
                                tint = if (isDebugBuild || debugModeEnabled)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                            if (isDebugBuild) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                        .align(Alignment.TopEnd)
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            if (onlyLatestPart) {
                Text(
                    text = "Showing the latest part. Export has everything.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }

            LogsViewer(
                logs = logs,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Button(
                    onClick = { showExportDialog = true },
                    enabled = !exporting,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (exporting) "Preparing..." else "Export Logs")
                }

                Spacer(modifier = Modifier.padding(horizontal = 8.dp))

                Button(
                    onClick = {
                        logs = emptyList()
                        Logger.clearLogs()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Text("Clear Logs")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = { showReportDialog = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            ) {
                Text("Report an Issue")
            }

            Spacer(modifier = Modifier.height(90.dp))
        }
    }
}

@Composable
fun LogsViewer(
    logs: List<LogEntry>,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    val followEnd by rememberFollowEnd(listState)
    LaunchedEffect(logs) {
        if (followEnd && logs.isNotEmpty()) {
            listState.scrollToItem(logs.size - 1)
        }
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
        ) {
            if (logs.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "No logs available",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    state = listState
                ) {
                    items(logs) { logEntry ->
                        LogEntryItem(logEntry)

                        if (logEntry != logs.last()) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ExportLogsDialog(
    onDismissRequest: () -> Unit,
    onZipExport: () -> Unit,
    onUrlExport: () -> Unit
) {
    Dialog(onDismissRequest = onDismissRequest) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(16.dp),
            shape = MaterialTheme.shapes.large
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Export Logs",
                    style = MaterialTheme.typography.headlineSmall
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Choose how you would like to export the logs:",
                    style = MaterialTheme.typography.bodyMedium
                )

                Spacer(modifier = Modifier.height(24.dp))

                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onZipExport,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            "Generate ZIP",
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onUrlExport,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    ) {
                        Text(
                            "Generate URL",
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onDismissRequest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}

@Composable
fun ReportIssueDialog(
    onDismiss: () -> Unit,
    onOpenGitHub: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(16.dp),
            shape = MaterialTheme.shapes.large
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close dialog",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Report an Issue",
                        style = MaterialTheme.typography.headlineSmall
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = "To help the developer fix issues, you can report it on GitHub by using the \"New Issue\" button and then using the \"Bug Report\" template.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(24.dp))

                    Button(
                        onClick = onOpenGitHub,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text("Open GitHub")
                    }
                }
            }
        }
    }
}