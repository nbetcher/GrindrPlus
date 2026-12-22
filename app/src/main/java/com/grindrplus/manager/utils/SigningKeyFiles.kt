package com.grindrplus.manager.utils

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale

/**
 * The file with the manager's signing key. A patched Grindr can only be updated with the key that signed it,
 * so an existing key file is never overwritten, and a damaged one is renamed and kept, not deleted. A new
 * file is written next to it, tried out, and only then renamed into place.
 *
 * Callers must hold one process-wide lock around every call.
 */
internal class SigningKeyFiles(private val filesDir: File, cacheDir: File) {
    // In filesDir, not cacheDir: Android or the user may empty the cache at any time, and a new
    // key makes every update of the installed Grindr fail and the manager refuse it.
    val file = File(filesDir, NAME)

    /** Where older versions kept the key. */
    private val oldFile = File(cacheDir, NAME)

    /**
     * Makes sure [file] holds a working key: the one that is there, else a copy of the old one in the cache
     * folder, else a new one. Returns true when a damaged key had to be replaced by a new one. Throws, and
     * leaves every key file as it is, when a file can't be read: that says nothing about the key in it.
     */
    fun openOrCreate(): Boolean {
        val exists = file.exists()
        if (exists && open(file) != null) return false

        val useOldFile = oldFile.exists() && open(oldFile) != null
        val temp = File(filesDir, "$NAME.tmp")
        var aside: File? = null
        try {
            filesDir.mkdirs()
            writeSynced(temp, if (useOldFile) oldFile.readBytes() else newKeyStore())
            if (open(temp) == null) throw IOException("The signing key couldn't be saved")
            if (exists) aside = setAside()
            if (file.exists() || !temp.renameTo(file)) throw IOException("The signing key couldn't be saved")
        } catch (e: Throwable) {
            temp.delete()
            // Back under its own name: the next try must still see that there was a key.
            if (!file.exists()) aside?.renameTo(file)
            throw e
        }
        // Its key is safely in the new place by now.
        if (useOldFile) oldFile.delete()
        return exists && !useOldFile
    }

    /** Moves a key that older versions kept in the cache folder, when there is no key in [file] yet. */
    fun moveOldKey() {
        if (!file.exists() && oldFile.exists() && open(oldFile) != null) openOrCreate()
    }

    /**
     * The key in [keyFile], tried out by signing something with it, or null when the file is damaged or holds
     * no key. Any other problem is thrown: the file can't be read, or it is intact and this phone can't use
     * the key in it. That key may still be the one Grindr was signed with, so it must not be replaced.
     */
    fun open(keyFile: File): KeySet? {
        val bytes = keyFile.readBytes()
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM)
        try {
            // Only with the password does Android check that the file is intact.
            store.load(bytes.inputStream(), PASSWORD.toCharArray())
        } catch (e: NoSuchAlgorithmException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return try {
            val alias = store.aliases().toList().firstOrNull() ?: return null
            val key = store.getKey(alias, PASSWORD.toCharArray()) as? PrivateKey ?: return null
            val certificate = store.getCertificate(alias) as? X509Certificate ?: return null

            val sample = ByteArray(32).also { SecureRandom().nextBytes(it) }
            signature.initSign(key)
            signature.update(sample)
            val signed = signature.sign()
            signature.initVerify(certificate.publicKey)
            signature.update(sample)
            if (signature.verify(signed)) KeySet(certificate, key) else null
        } catch (e: Exception) {
            throw IOException("The signing key can't be used on this phone right now (${e.javaClass.simpleName})", e)
        }
    }

    /** Renames the damaged [file] and returns it under its new name. */
    private fun setAside(): File {
        val kept = File(filesDir, "$NAME.damaged-${System.currentTimeMillis()}")
        if (kept.exists() || !file.renameTo(kept)) {
            throw IOException("The signing key on this phone is damaged and couldn't be set aside")
        }
        return kept
    }

    /** Writes [target] so that it is really on the storage afterwards, even after a sudden power loss. */
    private fun writeSynced(target: File, bytes: ByteArray) {
        FileOutputStream(target).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    /** A new key in a keystore, as the bytes of its file. */
    private fun newKeyStore(): ByteArray = try {
        val key = createKey()
        val out = ByteArrayOutputStream()
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, PASSWORD.toCharArray())
            setKeyEntry("alias", key.privateKey, PASSWORD.toCharArray(), arrayOf<Certificate>(key.publicKey))
            store(out, PASSWORD.toCharArray())
        }
        out.toByteArray()
    } catch (e: Exception) {
        throw IOException("Failed to create the signing key: ${e.localizedMessage}", e)
    }

    /** Creates a key pair with a self-signed certificate for signing APKs. */
    private fun createKey(): KeySet {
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

        val signer = JcaContentSignerBuilder(SIGNATURE_ALGORITHM).build(pair.private)

        return KeySet(
            JcaX509CertificateConverter().getCertificate(builder.build(signer)),
            pair.private
        )
    }

    companion object {
        private const val NAME = "keystore.jks"
        private const val SIGNATURE_ALGORITHM = "SHA256withRSA"
        const val PASSWORD = "password"
    }
}

/**
 * Data class to hold a key pair for APK signing
 */
class KeySet(val publicKey: X509Certificate, val privateKey: PrivateKey)
