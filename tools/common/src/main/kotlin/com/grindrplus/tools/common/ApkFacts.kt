package com.grindrplus.tools.common

import com.android.apksig.ApkVerifier
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** What an APK says about itself: who it is, which version, which split, who signed it. */
data class ApkFacts(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val split: String?,
    val certSha1s: Set<String>,
) {
    companion object {
        /** Lowest Android version the signature is checked for (v2 signatures start here). */
        private const val MIN_CHECKED_SDK = 24

        fun of(apk: File): ApkFacts {
            val manifest = ZipFile(apk).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml")
                    ?: throw BundleRejected("${apk.name} is not an app file")
                zip.getInputStream(entry).use { AndroidManifestBlock.load(it) }
            }
            return ApkFacts(
                packageName = manifest.packageName.orEmpty(),
                versionName = manifest.versionName.orEmpty(),
                versionCode = manifest.versionCode?.toLong() ?: 0L,
                split = manifest.split?.takeIf { it.isNotEmpty() },
                certSha1s = signerSha1s(apk),
            )
        }

        /** SHA-1 of every signer certificate; empty when unsigned or the signature is broken. */
        fun signerSha1s(apk: File): Set<String> = try {
            val result = ApkVerifier.Builder(apk)
                .setMinCheckedPlatformVersion(MIN_CHECKED_SDK)
                .build()
                .verify()
            if (!result.isVerified) emptySet()
            else result.signerCertificates.map { sha1Hex(it.encoded) }.toSortedSet()
        } catch (e: Exception) {
            emptySet()
        }

        fun sha1Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-1").digest(bytes))

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return hex(digest.digest())
        }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}
