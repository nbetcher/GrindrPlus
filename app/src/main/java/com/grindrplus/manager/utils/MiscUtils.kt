package com.grindrplus.manager.utils

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

private const val UPLOAD_HOST = "termbin.com"
private const val UPLOAD_PORT = 9999
private const val UPLOAD_CONNECT_TIMEOUT_MS = 15_000
private const val UPLOAD_READ_TIMEOUT_MS = 30_000

/**
 * Posts [text] to a public paste site (plain TCP, no encryption) and opens the share sheet
 * with the link. Callers must ask the user first (see `UploadLogsDialog`).
 */
suspend fun uploadAndShare(text: String, context: Context) {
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

    val sendIntent = Intent().apply {
        action = Intent.ACTION_SEND
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, response)
    }

    val shareIntent =
        Intent.createChooser(sendIntent, "Share installation logs")
    withContext(Dispatchers.Main) {
        context.startActivity(shareIntent)
    }
}

fun isLSPosed(): Boolean {
    // This gets hooked by LSPosed, so if it
    // returns true, LSPosed is installed
    return false;
}
