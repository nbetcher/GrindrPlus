package com.grindrplus.manager.ui.components

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.grindrplus.manager.installation.steps.numberToWords
import com.grindrplus.manager.utils.AppCloneUtils

/** An installed clone, as it is now. */
private class ExistingClone(
    val packageName: String,
    val label: String,
    val debuggable: Boolean,
    val hasLSPatch: Boolean,
)

private fun existingClones(context: Context): List<ExistingClone> {
    val pm = context.packageManager
    return AppCloneUtils.getExistingClones(context).sorted().mapNotNull { packageName ->
        try {
            val info = pm.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
            ExistingClone(
                packageName = packageName,
                label = pm.getApplicationLabel(info).toString(),
                debuggable = info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
                // LSPatch writes this entry into every app it patches.
                hasLSPatch = info.metaData?.containsKey("lspatch") == true,
            )
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}

/**
 * Makes a new clone, or updates one that is there: same package name, so Android keeps its login and chats.
 */
@Composable
fun CloneDialog(
    context: Context,
    onDismiss: () -> Unit,
    onStartCloning: (packageName: String, appName: String, debuggable: Boolean, embedLSPatch: Boolean) -> Unit
) {
    val clones = remember { existingClones(context) }
    val canAddClone = clones.size < AppCloneUtils.MAX_CLONES
    // There is no next number once every clone is used.
    val nextCloneName = remember {
        if (canAddClone) numberToWords(AppCloneUtils.getNextCloneNumber(context)) else ""
    }
    val onlyClone = if (canAddClone) null else clones.first()

    /** The package name of the clone to update; null for a new clone. */
    var updating by rememberSaveable { mutableStateOf(onlyClone?.packageName) }
    var appName by rememberSaveable { mutableStateOf(onlyClone?.label ?: "Grindr $nextCloneName") }
    var debuggable by rememberSaveable { mutableStateOf(onlyClone?.debuggable ?: false) }
    var embedLSPatch by rememberSaveable { mutableStateOf(onlyClone?.hasLSPatch ?: true) }
    var isError by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }
    var nameError by remember { mutableStateOf(false) }

    val packagePrefix = AppCloneUtils.GRINDR_PACKAGE_PREFIX
    var packageSuffix by rememberSaveable { mutableStateOf(nextCloneName.lowercase()) }

    fun pick(clone: ExistingClone?) {
        updating = clone?.packageName
        appName = clone?.label ?: "Grindr $nextCloneName"
        debuggable = clone?.debuggable ?: false
        embedLSPatch = clone?.hasLSPatch ?: true
        isError = false
        nameError = false
    }

    val fullPackageName = "$packagePrefix$packageSuffix"

    val prefixVisualTransformation = VisualTransformation { text ->
        val prefixedText = buildAnnotatedString {
            withStyle(SpanStyle(color = Color.Gray)) {
                append(packagePrefix)
            }
            append(text)
        }

        val offsetMapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                return offset + packagePrefix.length
            }

            override fun transformedToOriginal(offset: Int): Int {
                return if (offset <= packagePrefix.length) 0 else offset - packagePrefix.length
            }
        }

        TransformedText(prefixedText, offsetMapping)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Clone Grindr",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Text(
                    text = "${clones.size}/${AppCloneUtils.MAX_CLONES} clones used" +
                            if (canAddClone) "" else ". You can only update one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                if (clones.isNotEmpty()) {
                    if (canAddClone) {
                        CloneChoice("New clone", selected = updating == null) { pick(null) }
                    }
                    clones.forEach { clone ->
                        CloneChoice(
                            "Update ${clone.label} (${clone.packageName.removePrefix(packagePrefix)})",
                            selected = updating == clone.packageName
                        ) { pick(clone) }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (updating == null) {
                    OutlinedTextField(
                        value = packageSuffix,
                        onValueChange = {
                            packageSuffix = it
                            isError = false
                        },
                        label = { Text("Package Name") },
                        modifier = Modifier.fillMaxWidth(),
                        isError = isError,
                        supportingText = {
                            if (isError) {
                                Text(errorText, color = MaterialTheme.colorScheme.error)
                            } else {
                                Text("Suffix must be unique and have no numbers in it")
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        singleLine = true,
                        visualTransformation = prefixVisualTransformation
                    )
                } else {
                    Text(
                        text = "Gets the Grindr version picked on the Install page and this GrindrPlus. " +
                                "Login and chats stay.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = appName,
                    onValueChange = {
                        appName = it
                        nameError = false
                    },
                    label = { Text("App Name") },
                    modifier = Modifier.fillMaxWidth(),
                    isError = nameError,
                    supportingText = {
                        if (nameError) Text("Enter a name")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Debuggable")
                    Switch(
                        checked = debuggable,
                        onCheckedChange = { debuggable = it }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Embed LSPatch")
                    Switch(
                        checked = embedLSPatch,
                        onCheckedChange = { embedLSPatch = it }
                    )
                }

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
                            val name = appName.trim()
                            if (name.isEmpty()) {
                                nameError = true
                                return@Button
                            }

                            val existing = updating
                            if (existing != null) {
                                onStartCloning(existing, name, debuggable, embedLSPatch)
                                return@Button
                            }

                            if (packageSuffix.isBlank()) {
                                isError = true
                                errorText = "Please enter a valid suffix"
                                return@Button
                            }

                            if (AppCloneUtils.getExistingClones(context)
                                    .contains(fullPackageName)
                            ) {
                                isError = true
                                errorText = "This clone exists. Pick it above to update it."
                                return@Button
                            }

                            if (packageSuffix.any { it.isDigit() }) {
                                isError = true
                                errorText = "Package name must not contain numbers"
                                return@Button
                            }

                            if (!AppCloneUtils.isValidPackageSuffix(packageSuffix)) {
                                isError = true
                                errorText = "Use only letters, \"_\" and dots between words"
                                return@Button
                            }

                            onStartCloning(fullPackageName, name, debuggable, embedLSPatch)
                        }
                    ) {
                        Text(if (updating != null) "Update" else "Clone")
                    }
                }
            }
        }
    }
}

@Composable
private fun CloneChoice(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
