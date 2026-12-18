package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.json.JSONException
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.EdECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Signs and checks `grindr/index.json`. The signature file `grindr/index.sig.json` is
 * `{ "keyId": "<id>", "schema": 1, "signature": "<base64>" }`: a raw Ed25519 signature over the exact bytes of
 * `index.json`. `keyId` is the first 16 hex characters of the SHA-256 of the raw 32-byte public key.
 *
 * Key texts are never put into a message: every failure about a key names only where it came from.
 */
object IndexSigning {
    const val SIG_SCHEMA = 1
    const val NO_PUBLIC_KEY = "The index-signing public key hasn't been added yet"

    /** DER header of an Ed25519 public key (SubjectPublicKeyInfo); the raw 32-byte key follows it. */
    private val SPKI_PREFIX = hex("302a300506032b6570032100")

    /** Signs [index] with the PEM private key [privatePem]; [source] names where the key came from, for messages. */
    fun sign(index: ByteArray, privatePem: String, source: String): String {
        val private = privateKey(privatePem, source)
        val rawPublic = publicFromPrivate(private, source)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(private)
            update(index)
            sign()
        }
        // Check our own work with the public half before anyone relies on it.
        check(verifies(index, signature, publicKey(rawPublic))) { "The new signature doesn't check out" }
        return CanonicalJson.write(mapOf(
            "keyId" to keyId(rawPublic),
            "schema" to SIG_SCHEMA,
            "signature" to Base64.getEncoder().encodeToString(signature),
        ))
    }

    /** Refuses ([BundleRejected]) unless [sigJson] is a good signature over [index] by the key in [publicPem]. */
    fun verify(index: ByteArray, sigJson: String, publicPem: String) {
        val rawPublic = rawPublicFromPem(publicPem)
        val (keyId, signature) = try {
            val json = JSONObject(sigJson)
            if (json.getInt("schema") != SIG_SCHEMA) throw BundleRejected("The index signature has an unknown format")
            json.getString("keyId") to json.getString("signature")
        } catch (e: JSONException) {
            throw BundleRejected("The index signature can't be read")
        }
        if (keyId != keyId(rawPublic)) throw BundleRejected("The index was signed with a different key")
        val bytes = try {
            Base64.getDecoder().decode(signature)
        } catch (e: IllegalArgumentException) {
            throw BundleRejected("The index signature can't be read")
        }
        if (bytes.size != 64 || !verifies(index, bytes, publicKey(rawPublic))) {
            throw BundleRejected("The index's signature doesn't match: it was changed or not signed by this project")
        }
    }

    /** First 16 hex characters of the SHA-256 of the raw 32-byte public key. */
    fun keyId(rawPublic: ByteArray): String {
        require(rawPublic.size == 32) { "An Ed25519 public key is 32 bytes" }
        return MessageDigest.getInstance("SHA-256").digest(rawPublic).joinToString("") { "%02x".format(it) }.take(16)
    }

    /** The raw 32-byte key in a `-----BEGIN PUBLIC KEY-----` PEM. A placeholder file is refused with [NO_PUBLIC_KEY]. */
    fun rawPublicFromPem(pem: String): ByteArray {
        if (pem.contains("PLACEHOLDER") || !pem.contains("-----BEGIN PUBLIC KEY-----")) throw IllegalStateException(NO_PUBLIC_KEY)
        val der = try {
            pemBody(pem, "PUBLIC KEY")
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("The index-signing public key file can't be read")
        }
        if (der.size != SPKI_PREFIX.size + 32 || !der.copyOfRange(0, SPKI_PREFIX.size).contentEquals(SPKI_PREFIX)) {
            throw IllegalStateException("The index-signing public key file is not an Ed25519 public key")
        }
        return der.copyOfRange(SPKI_PREFIX.size, der.size)
    }

    private fun publicKey(raw: ByteArray): PublicKey =
        KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(SPKI_PREFIX + raw))

    private fun verifies(index: ByteArray, signature: ByteArray, key: PublicKey): Boolean = try {
        Signature.getInstance("Ed25519").run {
            initVerify(key)
            update(index)
            verify(signature)
        }
    } catch (e: java.security.SignatureException) {
        false
    }

    private fun privateKey(pem: String, source: String): EdECPrivateKey {
        val unusable = IllegalStateException("$source is not an Ed25519 private key (PEM)")
        val key: PrivateKey = try {
            KeyFactory.getInstance("Ed25519").generatePrivate(PKCS8EncodedKeySpec(pemBody(pem, "PRIVATE KEY")))
        } catch (e: Exception) {
            throw unusable
        }
        return key as? EdECPrivateKey ?: throw unusable
    }

    private fun publicFromPrivate(key: EdECPrivateKey, source: String): ByteArray {
        val raw = key.bytes.orElseThrow { IllegalStateException("$source is not an Ed25519 private key (PEM)") }
        try {
            return Ed25519PrivateKeyParameters(raw, 0).generatePublicKey().encoded
        } finally {
            raw.fill(0)
        }
    }

    /** The DER bytes between `-----BEGIN <label>-----` and `-----END <label>-----`. */
    private fun pemBody(pem: String, label: String): ByteArray {
        val begin = "-----BEGIN $label-----"
        val end = "-----END $label-----"
        val start = pem.indexOf(begin)
        val stop = pem.indexOf(end)
        require(start >= 0 && stop > start) { "No $label block" }
        val body = pem.substring(start + begin.length, stop).filterNot { it.isWhitespace() }
        return Base64.getDecoder().decode(body)
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
