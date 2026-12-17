package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.reandroid.apk.ApkModule
import com.reandroid.xml.StyleDocument
import java.io.File

/**
 * Puts the user's Google Maps key into base.apk. Runs before any signing step, so the
 * edited APK is always signed afterwards (by the clone signer or by LSPatch).
 * A failure here is reported and skipped; the install goes on with Grindr's own key.
 */
class ApplyMapsApiKeyStep(
    private val unzipFolder: File,
    private val customMapsApiKey: String?,
) : BaseStep() {
    override val name = "Applying Maps API key"

    private companion object {
        const val MAPS_API_KEY_NAME = "com.google.android.geo.API_KEY"
    }

    override suspend fun doExecute(context: Context, print: Print) {
        if (customMapsApiKey == null) {
            print("No custom Maps API key set, skipping")
            return
        }

        val apkFiles = unzipFolder.listFiles()
            ?.filter { it.name.endsWith(".apk") && it.exists() && it.length() > 0 }
            .orEmpty()
        if (apkFiles.isEmpty()) {
            print("No APK files found, skipping Maps API key")
            return
        }

        val baseApk = apkFiles.find {
            it.name == "base.apk" || it.name.startsWith("base.apk-")
        } ?: apkFiles.first()

        // Written next to the original, then renamed over it once the module is closed,
        // so the original file is never edited while it is still open.
        val tempApk = File(baseApk.parentFile, "${baseApk.name}.maps.tmp")

        try {
            print("Attempting to apply custom Maps API key...")
            print("Using ${baseApk.name} for Maps API key modification")

            val found = ApkModule.loadApkFile(baseApk).use { apkModule ->
                val metaElements = apkModule.androidManifest.applicationElement.getElements { element ->
                    element.name == "meta-data"
                }

                var replaced = false
                while (metaElements.hasNext() && !replaced) {
                    val element = metaElements.next()
                    val nameAttr = element.searchAttributeByName("name")

                    if (nameAttr != null && nameAttr.valueString == MAPS_API_KEY_NAME) {
                        val valueAttr = element.searchAttributeByName("value")
                        if (valueAttr != null) {
                            print("Found Maps API key element, replacing with custom key")
                            valueAttr.setValueAsString(StyleDocument.parseStyledString(customMapsApiKey))
                            replaced = true
                        }
                    }
                }

                if (replaced) {
                    print("Successfully replaced Maps API key, saving APK")
                    tempApk.delete()
                    apkModule.writeApk(tempApk)
                }
                replaced
            }

            if (!found) {
                print("Maps API key element not found in manifest, skipping replacement")
                return
            }

            if (!tempApk.renameTo(baseApk)) {
                // renameTo can't replace on every file system: delete, then rename.
                if (!baseApk.delete() || !tempApk.renameTo(baseApk)) {
                    throw java.io.IOException("Could not replace ${baseApk.name}")
                }
            }
        } catch (e: Exception) {
            print("Error applying Maps API key: ${e.message}")
        } finally {
            tempApk.delete()
        }
    }
}
