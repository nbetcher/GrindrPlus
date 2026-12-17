package com.grindrplus.tools.bundler.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The host-key check, with generated keys; no server needed. */
class PinnedHostKeyTest {
    companion object {
        private fun rsaKey(): PublicKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public
        private val pinned = rsaKey()
        private val other = rsaKey()
    }

    /** The key as known_hosts writes it: base64 of the SSH wire form (string "ssh-rsa", mpint e, mpint n). */
    private fun keyText(key: PublicKey): String {
        val rsa = key as RSAPublicKey
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun put(b: ByteArray) { out.writeInt(b.size); out.write(b) }
            put("ssh-rsa".toByteArray(Charsets.US_ASCII))
            put(rsa.publicExponent.toByteArray())
            put(rsa.modulus.toByteArray())
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    private fun line(key: PublicKey, host: String = "sftp.example.net") = "$host ssh-rsa ${keyText(key)}"

    /** A hashed host field as `ssh-keygen -H` writes it: |1|base64(salt)|base64(HMAC-SHA1(salt, host)). */
    private fun hashedHost(host: String): String {
        val salt = ByteArray(20) { (it * 7 + 3).toByte() }
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(salt, "HmacSHA1")) }
        val b64 = Base64.getEncoder()
        return "|1|${b64.encodeToString(salt)}|${b64.encodeToString(mac.doFinal(host.toByteArray()))}"
    }

    @Test
    fun acceptsOnlyThePinnedKey() {
        val verifier = PinnedHostKey(line(pinned))
        assertTrue(verifier.verify("sftp.example.net", 22, pinned))
        assertFalse(verifier.refused)

        assertFalse(verifier.verify("sftp.example.net", 22, other))
        assertFalse(verifier.verify("sftp.example.net", 22, null))
        assertTrue(verifier.refused)
        assertEquals(listOf("ssh-rsa"), verifier.findExistingAlgorithms("sftp.example.net", 22))
    }

    @Test
    fun hostNameAndPortDoNotWidenOrNarrowTheCheck() {
        val verifier = PinnedHostKey(line(pinned, host = "[sftp.example.net]:2222"))
        assertTrue(verifier.verify("other.example.org", 22, pinned))
        assertFalse(verifier.verify("sftp.example.net", 2222, other))
    }

    @Test
    fun hashedHostLineStillMatches() {
        val verifier = PinnedHostKey(line(pinned, host = hashedHost("sftp.example.net")))
        assertTrue(verifier.verify("sftp.example.net", 22, pinned))
        assertFalse(verifier.verify("sftp.example.net", 22, other))
    }

    @Test
    fun severalLinesTrustEachPinnedKey() {
        val verifier = PinnedHostKey(line(pinned) + "\n" + line(other))
        assertTrue(verifier.verify("sftp.example.net", 22, pinned))
        assertTrue(verifier.verify("sftp.example.net", 22, other))
        assertFalse(verifier.verify("sftp.example.net", 22, rsaKey()))
    }

    @Test
    fun revokedCertAuthorityAndCommentLinesAreNeverTrusted() {
        val text = listOf(
            "@revoked ${line(other)}",
            "@cert-authority ${line(other)}",
            "# ${line(other)}",
            line(pinned),
        ).joinToString("\n")
        val verifier = PinnedHostKey(text)
        assertFalse(verifier.verify("sftp.example.net", 22, other))
        assertTrue(verifier.verify("sftp.example.net", 22, pinned))
    }

    @Test
    fun malformedLinesAreNeverTrusted() {
        val malformed = listOf(
            "",
            "garbage",
            "sftp.example.net",
            "sftp.example.net ssh-rsa",
            "sftp.example.net ssh-rsa not*base64*at*all",
            "sftp.example.net ssh-rsa ${keyText(other).dropLast(12)}",
            "sftp.example.net no-such-type ${keyText(other)}",
            "@revoked ${line(pinned)}",
            "# ${line(pinned)}",
        )
        for (text in malformed) {
            val e = assertThrows(text, IllegalStateException::class.java) { PinnedHostKey(text) }
            assertEquals("GRINDR_SFTP_KNOWN_HOSTS has no usable host key line", e.message)
            assertFalse(e.message!!.contains(keyText(pinned)))
        }

        // A broken line next to a good one: only the good one counts.
        val verifier = PinnedHostKey((malformed + line(pinned)).joinToString("\n"))
        assertTrue(verifier.verify("sftp.example.net", 22, pinned))
        assertFalse(verifier.verify("sftp.example.net", 22, other))
    }
}
