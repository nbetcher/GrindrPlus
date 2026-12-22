package com.grindrplus.manager.ui.components

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

private val VERSION_NAME = Regex("[A-Za-z0-9._-]{1,40}")

@Composable
fun FileDialog(
    context: Context,
    onDismiss: () -> Unit,
    onSelect: (versionName: String, bundleUri: Uri) -> Unit
) {
    // Kept when the phone is turned, also while the file picker is open.
    var customVersionName by rememberSaveable { mutableStateOf("custom") }
    var bundleUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val nameOk = VERSION_NAME.matches(customVersionName.trim())

    val bundleFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> uri?.let { bundleUri = it } }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Custom Installation",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(bottom = 16.dp)
                )

                OutlinedTextField(
                    value = customVersionName,
                    onValueChange = { customVersionName = it },
                    label = { Text("Version Name") },
                    singleLine = true,
                    isError = !nameOk,
                    supportingText = {
                        if (!nameOk) Text("Letters, numbers, dot, dash or _")
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedButton(
                    onClick = { bundleFilePicker.launch("*/*") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(bundleUri?.lastPathSegment ?: "Select Grindr Bundle")
                }


                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = {
                            if (bundleUri != null) {
                                onSelect(customVersionName.trim(), bundleUri!!)
                            }
                        },
                        enabled = bundleUri != null && nameOk
                    ) {
                        Text("Select Files")
                    }
                }
            }
        }
    }
}