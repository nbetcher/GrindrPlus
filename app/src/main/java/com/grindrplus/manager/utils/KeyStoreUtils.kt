package com.grindrplus.manager.utils

import android.content.Context
import com.android.apksig.ApkSigner
import com.grindrplus.core.connections.writeFileAtomically
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest

class KeyStoreUtils(context: Context) {
    private val keyFiles = SigningKeyFiles(context.filesDir, context.cacheDir)

    // Lives in filesDir so the record survives the user clearing the manager's cache.
    private val knownKeysFile = File(context.filesDir, "known_signing_keys.txt")

    init {
        moveOldKey()
    }

    /** Moves a keystore left in the cache folder by older versions (once). */
    private fun moveOldKey() {
        synchronized(fileLock) {
            if (keyFiles.file.exists()) return
            try {
                keyFiles.moveOldKey()
            } catch (e: Exception) {
                // Left in place; tried again next time.
                Timber.tag(TAG).w("Couldn't move the old signing key: ${e.javaClass.simpleName}")
                return
            }
        }
        recordCurrentKey()
    }

    /**
     * SHA-1s of every signing key this manager has used, current one included. Grindr installs
     * signed with an older key stay trusted after the keystore is recreated.
     */
    fun knownCertificateSha1s(): Set<String> {
        recordCurrentKey()
        return readKnown().orEmpty()
    }

    private fun recordCurrentKey() {
        certificateSha1()?.let { recordCertificateSha1s(listOf(it)) }
    }

    /** Adds [sha1s] (lowercase hex, no colons) to the record of trusted signing certificates. */
    fun recordCertificateSha1s(sha1s: Collection<String>) {
        synchronized(fileLock) {
            // Can't be read right now: writing would drop every key recorded before.
            val known = (readKnown() ?: return).toMutableSet()
            val added = sha1s.map { it.trim().lowercase() }.filter { it.isNotEmpty() && known.add(it) }
            if (added.isEmpty()) return
            try {
                writeFileAtomically(knownKeysFile, known.joinToString("\n", postfix = "\n"), sync = true)
            } catch (_: Exception) {
                // Still trusted for this call; recorded next time.
            }
        }
    }

    /** The recorded keys; null when the file is there but can't be read. */
    private fun readKnown(): Set<String>? = synchronized(fileLock) {
        try {
            if (knownKeysFile.exists()) {
                knownKeysFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            } else {
                emptySet()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Makes sure there is a working signing key, making one when there is none yet. Slow then: not for the
     * main thread. Returns true when a damaged key had to be replaced by a new one (the damaged file is kept).
     */
    fun openOrCreateKey(): Boolean {
        val replaced = synchronized(fileLock) { keyFiles.openOrCreate() }
        // Record the key whenever it is created or used, not only when Grindr first calls in.
        recordCurrentKey()
        return replaced
    }

    /** The file with a working signing key, see [openOrCreateKey]. */
    val keyStore: File
        get() {
            openOrCreateKey()
            return keyFiles.file
        }

    private val signerConfig: ApkSigner.SignerConfig by lazy {
        val key = synchronized(fileLock) { keyFiles.open(keyStore) }
            ?: throw IOException("The signing key can't be used")

        ApkSigner.SignerConfig.Builder(
            "GrindrPlus",
            key.privateKey,
            listOf(key.publicKey)
        ).build()
    }

    /**
     * SHA-1 of the signing certificate (lowercase hex, no colons), or `null` when no usable keystore
     * exists yet. Never creates a keystore.
     */
    fun certificateSha1(): String? {
        if (!keyFiles.file.exists()) return null
        return try {
            val store = KeyStore.getInstance(KeyStore.getDefaultType())
            keyFiles.file.inputStream().use { stream ->
                store.load(stream, SigningKeyFiles.PASSWORD.toCharArray())
            }
            val alias = store.aliases().toList().firstOrNull() ?: return null
            val certificate = store.getCertificate(alias) ?: return null
            MessageDigest.getInstance("SHA-1").digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun signApk(apkFile: File, output: File) {
        ApkSigner.Builder(listOf(signerConfig))
            .setV1SigningEnabled(false) // TODO: enable so api <24 devices can work, however zip-alignment breaks
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setInputApk(apkFile)
            .setOutputApk(output)
            .build()
            .sign()
    }

    private companion object {
        const val TAG = "KeyStoreUtils"
    }
}

private val fileLock = Any()
