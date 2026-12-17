package com.grindrplus.manager.utils

import android.annotation.SuppressLint
import android.content.Context
import android.widget.Toast
import com.android.apksig.ApkSigner
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale

class KeyStoreUtils(context: Context) {
    private val keyStoreFile = File(context.cacheDir, "keystore.jks")

    // Lives in filesDir (not cacheDir) so the record survives the user clearing the manager's
    // cache, which deletes the keystore and makes a new key on the next install.
    private val knownKeysFile = File(context.filesDir, "known_signing_keys.txt")

    /**
     * SHA-1s of every signing key this manager has used, current one included. Grindr installs
     * signed with an older key stay trusted after the keystore is recreated.
     */
    @Synchronized
    fun knownCertificateSha1s(): Set<String> {
        val known = try {
            if (knownKeysFile.exists()) {
                knownKeysFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
            } else {
                mutableSetOf()
            }
        } catch (_: Exception) {
            mutableSetOf()
        }
        val current = certificateSha1()
        if (current != null && known.add(current)) {
            try {
                knownKeysFile.writeText(known.joinToString("\n", postfix = "\n"))
            } catch (_: Exception) {
                // Still trusted for this call; recorded next time.
            }
        }
        return known
    }

    val keyStore by lazy {
        keyStoreFile.also {
            if (!it.exists()) {
                try {
                    newKeystore(it)
                } catch (e: Exception) {
                    Toast.makeText(context, "Failed to create keystore: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                    throw e
                }
            }
        }
    }

    private val signerConfig: ApkSigner.SignerConfig by lazy {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())

        this.keyStore.inputStream().use { stream ->
            keyStore.load(stream, null)
        }

        val alias = keyStore.aliases().nextElement()
        val certificate = keyStore.getCertificate(alias) as X509Certificate

        ApkSigner.SignerConfig.Builder(
            "GrindrPlus",
            keyStore.getKey(alias, "password".toCharArray()) as PrivateKey,
            listOf(certificate)
        ).build()
    }

    /**
     * SHA-1 of the signing certificate (lowercase hex, no colons), or `null` when no keystore
     * exists yet. Never creates a keystore.
     */
    fun certificateSha1(): String? {
        if (!keyStoreFile.exists()) return null
        return try {
            val store = KeyStore.getInstance(KeyStore.getDefaultType())
            keyStoreFile.inputStream().use { stream -> store.load(stream, null) }
            val alias = store.aliases().toList().firstOrNull() ?: return null
            val certificate = store.getCertificate(alias) ?: return null
            MessageDigest.getInstance("SHA-1").digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Creates a new keystore file with a self-signed certificate for APK signing
     *
     * @param out The output keystore file
     * @throws Exception If keystore creation fails
     */

    @SuppressLint("NewApi")
    fun newKeystore(out: File) {
        try {
            val key = createKey()

            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, "password".toCharArray())
                setKeyEntry(
                    "alias",
                    key.privateKey,
                    "password".toCharArray(),
                    arrayOf<Certificate>(key.publicKey)
                )
                store(out.outputStream(), "password".toCharArray())
            }
        } catch (e: Exception) {
            if (out.exists()) out.delete()
            throw IOException("Failed to create keystore: ${e.localizedMessage}", e)
        }
    }

    /**
     * Creates a key pair for signing APKs
     */
    private fun createKey(): KeySet {
        try {
            var serialNumber: BigInteger

            do serialNumber = SecureRandom().nextInt().toBigInteger()
            while (serialNumber < BigInteger.ZERO)

            val x500Name = X500Name("CN=GrindrPlus")
            val pair = KeyPairGenerator.getInstance("RSA").run {
                initialize(2048)
                generateKeyPair()
            }

            // Valid for 30 years
            val notBefore = Date(System.currentTimeMillis() - 1000L * 60L * 60L * 24L * 30L)
            val notAfter = Date(System.currentTimeMillis() + 1000L * 60L * 60L * 24L * 366L * 30L)

            val builder = X509v3CertificateBuilder(
                x500Name,
                serialNumber,
                notBefore,
                notAfter,
                Locale.ENGLISH,
                x500Name,
                SubjectPublicKeyInfo.getInstance(pair.public.encoded)
            )

            val signer = JcaContentSignerBuilder("SHA256withRSA").build(pair.private)

            return KeySet(
                JcaX509CertificateConverter().getCertificate(builder.build(signer)),
                pair.private
            )
        } catch (e: Exception) {
            throw IOException("Failed to create signing key: ${e.localizedMessage}", e)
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
}

/**
 * Data class to hold a key pair for APK signing
 */
class KeySet(val publicKey: X509Certificate, val privateKey: PrivateKey)