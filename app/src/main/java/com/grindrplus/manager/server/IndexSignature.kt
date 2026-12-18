package com.grindrplus.manager.server

import com.grindrplus.BuildConfig
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64

/** The server's version list did not pass the signature check. The message is plain and shown as is. */
class IndexNotVerified(message: String) : Exception(message)

/**
 * Checks `index.sig.json` against the exact bytes of `index.json`: a raw Ed25519 signature
 * made by CI with the key whose public half is built into this app.
 *
 * [publicKey] is the raw 32-byte Ed25519 public key, or `null` when this build has none
 * (then every check fails). Uses BouncyCastle's own Ed25519, not the platform's (API 33+ only).
 */
class IndexSignature(publicKey: ByteArray?) {
    private val key: ByteArray? = publicKey?.takeIf { it.size == KEY_SIZE && it.any { b -> b != 0.toByte() } }?.copyOf()

    /** First 16 hex characters of the SHA-256 of the raw key; `null` when there is no key. */
    val keyId: String? = key?.let { keyIdOf(it) }

    /**
     * Returns normally only when [signatureJson] is a schema-1 signature file for this key
     * and its signature matches [index] byte for byte. Anything else throws [IndexNotVerified].
     */
    fun verify(index: ByteArray, signatureJson: ByteArray) {
        val key = key ?: throw IndexNotVerified(NO_KEY)
        val sig = try {
            JSONObject(String(signatureJson, Charsets.UTF_8))
        } catch (e: JSONException) {
            throw IndexNotVerified(NOT_VERIFIED)
        }
        if (sig.optInt("schema", -1) != SIG_SCHEMA) throw IndexNotVerified(NOT_VERIFIED)
        val listedKeyId = sig.optString("keyId", "")
        if (!listedKeyId.equals(keyId, ignoreCase = true)) throw IndexNotVerified(NOT_VERIFIED)
        val signature = try {
            Base64.getDecoder().decode(sig.optString("signature", ""))
        } catch (e: IllegalArgumentException) {
            throw IndexNotVerified(NOT_VERIFIED)
        }
        if (signature.size != SIGNATURE_SIZE) throw IndexNotVerified(NOT_VERIFIED)

        val ok = try {
            Ed25519Signer().run {
                init(false, Ed25519PublicKeyParameters(key, 0))
                update(index, 0, index.size)
                verifySignature(signature)
            }
        } catch (e: RuntimeException) {
            false
        } catch (e: LinkageError) {
            // BouncyCastle missing from this build: refuse rather than crash.
            false
        }
        if (!ok) throw IndexNotVerified(NOT_VERIFIED)
    }

    companion object {
        const val NO_KEY = "This GrindrPlus build has no index key yet, so nothing is shown"
        const val NOT_VERIFIED = "The version list from the server couldn't be verified, so nothing is shown"

        private const val SIG_SCHEMA = 1
        private const val KEY_SIZE = 32
        private const val SIGNATURE_SIZE = 64

        /** DER header of an Ed25519 SubjectPublicKeyInfo (OID 1.3.101.112); the raw key follows. */
        private val SPKI_PREFIX = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        )

        /** The key built into this app from `tools/release/index-signing.pub.pem`. */
        val builtIn: IndexSignature by lazy { fromPem(BuildConfig.INDEX_SIGNING_KEY) }

        /**
         * Reads an Ed25519 public key from a PEM file's text or just its base64 body.
         * A missing, placeholder or non-Ed25519 key gives an [IndexSignature] that refuses everything.
         */
        fun fromPem(text: String): IndexSignature = IndexSignature(rawKeyFromPem(text))

        internal fun rawKeyFromPem(text: String): ByteArray? {
            val body = text
                .replace(Regex("-----(BEGIN|END) PUBLIC KEY-----"), "")
                .filterNot { it.isWhitespace() }
            if (body.isEmpty()) return null
            val der = try {
                Base64.getDecoder().decode(body)
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (der.size != SPKI_PREFIX.size + KEY_SIZE) return null
            if (!der.copyOfRange(0, SPKI_PREFIX.size).contentEquals(SPKI_PREFIX)) return null
            return der.copyOfRange(SPKI_PREFIX.size, der.size)
        }

        /** First 16 hex characters of the SHA-256 of a raw 32-byte public key. */
        fun keyIdOf(rawKey: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(rawKey)
                .joinToString("") { "%02x".format(it) }
                .take(16)
    }
}
