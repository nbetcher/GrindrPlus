package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.reandroid.apk.ApkModule
import java.io.File
import java.io.IOException

/**
 * Lowers Grindr's target Android version to [MAX_TARGET_SDK] when it is higher, before patching.
 *
 * Android 17 refuses reflective writes to `static final` fields in apps that target it (API 37). LSPatch's signature
 * bypass replaces `PackageInfo.CREATOR`, a `static final` field, while the app starts, so a patched Grindr that
 * targets 37 crashes at launch (IllegalAccessError in SigBypass.proxyPackageInfoCreator). Newer LSPatch builds crash
 * there too (JingMatrix/LSPatch#134). Targeting 36 keeps Android's older rule for that field; Grindr runs in
 * Android's compatibility mode for 36, which every Android 17 phone supports.
 *
 * Runs before any signing step (LSPatch or the clone signer signs the changed file afterwards).
 */
class CapTargetSdkStep(private val unzipFolder: File) : BaseStep() {
    override val name = "Checking Grindr's target Android version"

    override suspend fun doExecute(context: Context, print: Print) {
        val before = cap(unzipFolder)
        if (before != null) print("Grindr targets Android SDK $before; patched to target $MAX_TARGET_SDK so it starts")
    }

    companion object {
        /** The newest target where LSPatch's signature bypass still works. */
        const val MAX_TARGET_SDK = 36

        /** The target SDK in an APK's manifest, or null when it has none. */
        fun targetSdkOf(apk: File): Int? = ApkModule.loadApkFile(apk).use { it.androidManifest.targetSdkVersion }

        /**
         * Lowers base.apk's target SDK to [MAX_TARGET_SDK] when it is higher. Returns the old target when it was
         * changed, else null (nothing is written). Written next to the original, then renamed over it.
         */
        fun cap(unzipFolder: File): Int? {
            val baseApk = BakeNameTableStep.findBaseApk(unzipFolder)
            val tempApk = File(baseApk.parentFile, "${baseApk.name}.sdk.tmp")
            var before: Int? = null
            try {
                tempApk.delete()
                ApkModule.loadApkFile(baseApk).use { apkModule ->
                    val manifest = apkModule.androidManifest
                    val target = manifest.targetSdkVersion ?: return null
                    if (target <= MAX_TARGET_SDK) return null
                    before = target
                    manifest.setTargetSdkVersion(MAX_TARGET_SDK)
                    manifest.refresh()
                    apkModule.writeApk(tempApk)
                }
                if (!tempApk.renameTo(baseApk)) {
                    // renameTo can't replace on every file system: delete, then rename.
                    if (!baseApk.delete() || !tempApk.renameTo(baseApk)) {
                        throw IOException("Could not replace ${baseApk.name}")
                    }
                }
            } finally {
                tempApk.delete()
            }
            return before
        }
    }
}
