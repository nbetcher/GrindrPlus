package com.grindrplus.manager.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.grindrplus.core.Logger
import com.grindrplus.manager.ManagerProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

private const val UPLOAD_HOST = "termbin.com"
private const val UPLOAD_PORT = 9999
private const val UPLOAD_CONNECT_TIMEOUT_MS = 15_000
private const val UPLOAD_READ_TIMEOUT_MS = 30_000

/**
 * The log upload, for the whole process: once started it can't be taken back, so it must also
 * finish and hand over its link when the screen is closed or rebuilt meanwhile.
 */
internal object LogUpload {
    var isRunning by mutableStateOf(false)
        private set

    /**
     * Uploads what [readText] gives and opens the share sheet. Does nothing while one is running.
     * Callers must ask the user first (see `UploadLogsDialog`).
     */
    fun start(context: Context, readText: suspend () -> String) {
        if (isRunning) return
        isRunning = true
        val appContext = context.applicationContext
        ManagerProcess.scope.launch {
            try {
                Toast.makeText(appContext, "Uploading logs...", Toast.LENGTH_SHORT).show()
                uploadAndShare(readText(), appContext)
                delay(1000) // Prevent from spamming upload button
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Toast.makeText(
                    appContext,
                    "Couldn't upload logs: ${e.message ?: "no connection"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                isRunning = false
            }
        }
    }
}

/** Opens [url] in the browser, or says that there is none. */
fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Posts [text] to a public paste site (plain TCP, no encryption) and opens the share sheet
 * with the link.
 */
private suspend fun uploadAndShare(text: String, context: Context) {
    val response = withContext(Dispatchers.IO) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(UPLOAD_HOST, UPLOAD_PORT), UPLOAD_CONNECT_TIMEOUT_MS)
            socket.soTimeout = UPLOAD_READ_TIMEOUT_MS
            socket.getOutputStream().write(text.toByteArray())
            socket.getInputStream().bufferedReader().readText()
        }.trim().replace("\n", "")
    }

    if (!response.startsWith("http")) {
        throw IOException("Upload failed")
    }

    // Android may not open the share sheet when the app is in the background by now.
    Logger.i("Log posted at $response")

    val sendIntent = Intent().apply {
        action = Intent.ACTION_SEND
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, response)
    }

    val shareIntent =
        Intent.createChooser(sendIntent, "Share installation logs")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // needed without an activity
    withContext(Dispatchers.Main) {
        context.startActivity(shareIntent)
    }
}

fun isLSPosed(): Boolean {
    // This gets hooked by LSPosed, so if it
    // returns true, LSPosed is installed
    return false;
}
