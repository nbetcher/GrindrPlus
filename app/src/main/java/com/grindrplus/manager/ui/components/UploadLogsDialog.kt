package com.grindrplus.manager.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * Asks before logs are posted to the public paste site. Must be shown before every
 * call to [com.grindrplus.manager.utils.LogUpload.start].
 */
@Composable
fun UploadLogsDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Post logs publicly?") },
        text = {
            Text(
                "The log will be posted to termbin.com, a public site, and sent without " +
                    "encryption. Anyone with the link can read it. It may show what you did in Grindr."
            )
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text("Post")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
