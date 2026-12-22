package com.grindrplus.manager.installation.steps

import android.app.ActivityManager
import android.content.Context
import com.grindrplus.core.Logger
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.manager.server.NotEnoughSpace
import com.grindrplus.manager.utils.StorageUtils
import java.io.File
import java.io.IOException

// 1st (and again once the bundle is downloaded)
class CheckStorageSpaceStep(
    private val installFolder: File,
    private val bundleFile: File? = null,
) : BaseStep() {
    override val name = "Checking system resources"

    companion object {
        const val MIN_FREE_BYTES = 200L * 1024 * 1024

        /**
         * An install needs about four times the bundle at once: the bundle, the extracted
         * APKs, the patched APKs and the installer's copy. The bundle is already on disk
         * when its size is known, so three more times its size must be free.
         * Unknown size (not downloaded yet): just the minimum.
         */
        fun requiredFreeBytes(bundleBytes: Long?): Long {
            if (bundleBytes == null || bundleBytes <= 0) return MIN_FREE_BYTES
            val needed = if (bundleBytes > Long.MAX_VALUE / 3) Long.MAX_VALUE else bundleBytes * 3
            return maxOf(MIN_FREE_BYTES, needed)
        }

        /** Throws [NotEnoughSpace] when [folder] has no room to save a bundle of [bundleBytes] and install it. */
        fun requireSpaceFor(bundleBytes: Long, folder: File) {
            val needed = requiredFreeBytes(bundleBytes) + bundleBytes
            val available = StorageUtils.getAvailableSpace(folder)
            if (available < needed) {
                val missingMb = (needed - available + MB - 1) / MB
                throw NotEnoughSpace("Not enough free space. Free up about $missingMb MB and try again.")
            }
        }

        private const val MB = 1024L * 1024L
    }

    override suspend fun doExecute(
        context: Context,
        print: Print,
    ) {
        val bundleBytes = bundleFile?.takeIf { it.exists() }?.length()
        val required = requiredFreeBytes(bundleBytes)
        val availableStorage = StorageUtils.getAvailableSpace(installFolder)

        print("Available storage space: ${availableStorage / 1024 / 1024}MB")

        if (availableStorage < required) {
            throw IOException("Not enough storage space. Need ${required / 1024 / 1024}MB, but only ${availableStorage / 1024 / 1024}MB available.")
        }

        val availableRam = try {
            val activityManager =
                context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memoryInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memoryInfo)
            memoryInfo.availMem
        } catch (e: Exception) {
            Logger.e("Error getting available RAM: ${e.message}")
            0L
        }

        // Shown for troubleshooting only; patching streams files, so RAM is not a hard limit.
        print("Available RAM: ${availableRam / 1024 / 1024}MB")

        print("System resource checks passed")
    }
}
