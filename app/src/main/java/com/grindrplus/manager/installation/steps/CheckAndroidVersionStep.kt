package com.grindrplus.manager.installation.steps

import android.content.Context
import android.os.Build
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.reandroid.apk.ApkModule
import java.io.File
import java.io.IOException

/**
 * Stops when the patched Grindr couldn't be installed on this phone's Android version, instead of letting
 * Android refuse it after minutes of patching. Runs twice: before the download without [unzipFolder] (what
 * patching itself needs), and once Grindr's files are there (what this Grindr version needs).
 * [patched] is false for a clone made without LSPatch.
 */
class CheckAndroidVersionStep(
    private val unzipFolder: File?,
    private val patched: Boolean,
) : BaseStep() {
    override val name = "Checking the Android version"

    override suspend fun doExecute(context: Context, print: Print) {
        val minSdk = unzipFolder?.let { minSdkOf(BakeNameTableStep.findBaseApk(it)) }
        problem(Build.VERSION.SDK_INT, minSdk, patched)?.let { throw IOException(it) }
    }

    companion object {
        /** LSPatch raises the lowest Android version of every app it patches to this one (Android 9). */
        private const val LSPATCH_MIN_SDK = 28

        /** The lowest Android SDK in an APK's manifest, or null when it has none. */
        fun minSdkOf(apk: File): Int? = ApkModule.loadApkFile(apk).use { it.androidManifest.minSdkVersion }

        /** Why this phone can't run it, in plain language, or null when it can. */
        fun problem(sdkInt: Int, minSdk: Int?, patched: Boolean): String? = when {
            patched && sdkInt < LSPATCH_MIN_SDK -> "GrindrPlus can only patch Grindr on Android 9 or newer."
            minSdk != null && sdkInt < minSdk ->
                "This Grindr needs Android ${androidName(minSdk)} or newer. " +
                    "This phone has Android ${androidName(sdkInt)}."
            else -> null
        }

        private fun androidName(sdk: Int): String = when {
            sdk >= 33 -> "${sdk - 20}"
            sdk == 32 -> "12L"
            sdk in 28..31 -> "${sdk - 19}"
            sdk == 27 -> "8.1"
            sdk == 26 -> "8.0"
            else -> "SDK $sdk"
        }
    }
}
