package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.value.ValueType
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Tells Android Auto that Grindr's notifications can be read aloud and answered by voice. Grindr doesn't say so
 * itself, and Android Auto ignores an app that doesn't.
 *
 * Runs before any signing step (LSPatch or the clone signer signs the changed file afterwards). A failure here is
 * reported and skipped; Grindr then works as before, only not in the car.
 */
class AndroidAutoStep(private val unzipFolder: File) : BaseStep() {
    override val name = "Adding Android Auto support"

    override suspend fun doExecute(context: Context, print: Print) {
        try {
            print(if (declare(unzipFolder)) "Grindr now tells Android Auto it can read messages" else "Already there")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            print("Couldn't add Android Auto support, going on without it: ${e.message}")
        }
    }

    companion object {
        const val META_DATA = "com.google.android.gms.car.application"
        const val RESOURCE_NAME = "automotive_app_desc"
        const val RESOURCE_PATH = "res/xml/$RESOURCE_NAME.xml"

        // Android's own, fixed ids for android:name and android:resource.
        private const val ATTR_NAME = 0x01010003
        private const val ATTR_RESOURCE = 0x01010025

        /** Adds the declaration to base.apk. False when Grindr already has one (nothing is written then). */
        fun declare(unzipFolder: File): Boolean {
            val baseApk = BakeNameTableStep.findBaseApk(unzipFolder)
            // Written next to the original, then renamed over it once the module is closed.
            val tempApk = File(baseApk.parentFile, "${baseApk.name}.car.tmp")
            try {
                tempApk.delete()
                ApkModule.loadApkFile(baseApk).use { apk ->
                    val application = apk.androidManifest.applicationElement
                        ?: throw IOException("no application in the manifest")
                    val declared = application.getElements { it.name == "meta-data" }.asSequence()
                        .any { it.searchAttributeByResourceId(ATTR_NAME)?.valueString == META_DATA }
                    if (declared) return false

                    val table = (if (apk.hasTableBlock()) apk.tableBlock else null)?.pickOne()
                        ?: throw IOException("no resources in ${baseApk.name}")
                    val entry = table.getOrCreate("", "xml", RESOURCE_NAME)
                    entry.setValueAsString(RESOURCE_PATH)

                    val description = ResXmlDocument()
                    description.getOrCreateElement("automotiveApp").createChildElement("uses")
                        .getOrCreateAttribute("name", 0).setValueAsString("notification")
                    description.refreshFull()
                    apk.add(ByteInputSource(description.bytes, RESOURCE_PATH))

                    application.createChildElement("meta-data").apply {
                        getOrCreateAndroidAttribute("name", ATTR_NAME).setValueAsString(META_DATA)
                        getOrCreateAndroidAttribute("resource", ATTR_RESOURCE)
                            .setTypeAndData(ValueType.REFERENCE, entry.resourceId)
                    }
                    apk.tableBlock.refresh()
                    apk.androidManifest.refresh()
                    apk.writeApk(tempApk)
                }
                // Replaces in one go: when it fails the original is still there, so the install can go on.
                Files.move(tempApk.toPath(), baseApk.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tempApk.delete()
            }
            return true
        }
    }
}
