package com.grindrplus.manager.server

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class IndexSignatureTest {
    private val random = SecureRandom()

    private class TestKeyPair(val private: Ed25519PrivateKeyParameters) {
        val publicRaw: ByteArray = private.generatePublicKey().encoded
        val keyId: String = IndexSignature.keyIdOf(publicRaw)

        fun sign(bytes: ByteArray): ByteArray = Ed25519Signer().run {
            init(true, private)
            update(bytes, 0, bytes.size)
            generateSignature()
        }
    }

    private fun newKey() = TestKeyPair(Ed25519PrivateKeyParameters(random))

    private val index = """{"schema":2,"versions":[]}""".toByteArray(Charsets.UTF_8)

    private fun sigJson(signature: ByteArray, keyId: String, schema: Int = 1): ByteArray =
        """{"keyId":"$keyId","schema":$schema,"signature":"${Base64.getEncoder().encodeToString(signature)}"}"""
            .toByteArray(Charsets.UTF_8)

    private fun pem(raw: ByteArray): String {
        val spki = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00) + raw
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(spki) + "\n-----END PUBLIC KEY-----\n"
    }

    private fun refusal(checker: IndexSignature, idx: ByteArray, sig: ByteArray): String =
        assertThrows(IndexNotVerified::class.java) { checker.verify(idx, sig) }.message.orEmpty()

    /**
     * The real pair: index.json and index.sig.json exactly as `bundler index-add` and `bundler index-sign` wrote
     * them (JDK Ed25519, the CI side), checked here with this app's BouncyCastle code and a test-only key.
     */
    @Test
    fun acceptsWhatTheBundlerSigned() {
        fun resource(name: String): ByteArray =
            javaClass.classLoader!!.getResourceAsStream("index-signature/$name")!!.use { it.readBytes() }
        val checker = IndexSignature.fromPem(String(resource("test-only.pub.pem"), Charsets.UTF_8))
        val signedIndex = resource("index.json")
        checker.verify(signedIndex, resource("index.sig.json"))
        // One changed byte and it is refused.
        val changed = signedIndex.copyOf().also { it[it.size - 2] = (it[it.size - 2] + 1).toByte() }
        assertThrows(IndexNotVerified::class.java) { checker.verify(changed, resource("index.sig.json")) }
    }

    @Test
    fun acceptsGoodSignature() {
        val key = newKey()
        IndexSignature(key.publicRaw).verify(index, sigJson(key.sign(index), key.keyId))
    }

    @Test
    fun refusesTamperedIndex() {
        val key = newKey()
        val sig = sigJson(key.sign(index), key.keyId)
        val tampered = index.copyOf().also { it[it.size - 2] = ' '.code.toByte() }
        assertEquals(IndexSignature.NOT_VERIFIED, refusal(IndexSignature(key.publicRaw), tampered, sig))
    }

    @Test
    fun refusesExtraByteAfterIndex() {
        val key = newKey()
        val sig = sigJson(key.sign(index), key.keyId)
        assertEquals(IndexSignature.NOT_VERIFIED, refusal(IndexSignature(key.publicRaw), index + '\n'.code.toByte(), sig))
    }

    @Test
    fun refusesSignatureFromOtherKey() {
        val trusted = newKey()
        val attacker = newKey()
        // The attacker even claims the trusted keyId.
        val sig = sigJson(attacker.sign(index), trusted.keyId)
        assertEquals(IndexSignature.NOT_VERIFIED, refusal(IndexSignature(trusted.publicRaw), index, sig))
    }

    @Test
    fun refusesWrongKeyId() {
        val key = newKey()
        val sig = sigJson(key.sign(index), "0123456789abcdef")
        assertEquals(IndexSignature.NOT_VERIFIED, refusal(IndexSignature(key.publicRaw), index, sig))
    }

    @Test
    fun refusesOtherSignatureSchema() {
        val key = newKey()
        val sig = sigJson(key.sign(index), key.keyId, schema = 2)
        assertEquals(IndexSignature.NOT_VERIFIED, refusal(IndexSignature(key.publicRaw), index, sig))
    }

    @Test
    fun refusesUnreadableSignatureFile() {
        val key = newKey()
        assertEquals(
            IndexSignature.NOT_VERIFIED,
            refusal(IndexSignature(key.publicRaw), index, "not json".toByteArray()),
        )
        assertEquals(
            IndexSignature.NOT_VERIFIED,
            refusal(
                IndexSignature(key.publicRaw), index,
                """{"keyId":"${key.keyId}","schema":1,"signature":"%%%"}""".toByteArray(),
            ),
        )
    }

    @Test
    fun keyIdIsFirst16HexOfSha256OfRawKey() {
        val raw = ByteArray(32) { it.toByte() }
        // sha256(00 01 02 ... 1f) = 630dcd2966c4336691125448bbb25b4ff412a49c732db2c8abc1b8581bd710dd
        assertEquals("630dcd2966c43366", IndexSignature.keyIdOf(raw))
    }

    @Test
    fun readsKeyFromPem() {
        val key = newKey()
        val checker = IndexSignature.fromPem(pem(key.publicRaw))
        assertEquals(key.keyId, checker.keyId)
        checker.verify(index, sigJson(key.sign(index), key.keyId))
    }

    @Test
    fun readsKeyFromPemBodyOnly() {
        val key = newKey()
        val body = pem(key.publicRaw).lines().filter { it.isNotBlank() && !it.startsWith("-----") }.joinToString("")
        assertEquals(key.keyId, IndexSignature.fromPem(body).keyId)
    }

    @Test
    fun placeholderKeyFailsClosed() {
        val key = newKey()
        val goodSig = sigJson(key.sign(index), key.keyId)
        val placeholders = listOf(
            "",
            "-----BEGIN PUBLIC KEY-----\nPLACEHOLDER\n-----END PUBLIC KEY-----\n",
            "PLACEHOLDER: replace with the real key",
            pem(ByteArray(32)), // all-zero key
            "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(ByteArray(44)) + "\n-----END PUBLIC KEY-----",
        )
        for (text in placeholders) {
            val checker = IndexSignature.fromPem(text)
            assertNull(text, checker.keyId)
            assertEquals(text, IndexSignature.NO_KEY, refusal(checker, index, goodSig))
        }
        assertEquals(IndexSignature.NO_KEY, refusal(IndexSignature(null), index, goodSig))
        assertTrue(IndexSignature.NO_KEY.startsWith("This GrindrPlus build has no index key yet"))
    }

    @Test
    fun builtInKeyLoads() {
        // Either the committed key or, while it is a placeholder, a checker that refuses everything.
        val builtIn = IndexSignature.builtIn
        assertNotNull(builtIn)
        if (builtIn.keyId == null) {
            assertEquals(IndexSignature.NO_KEY, refusal(builtIn, index, sigJson(ByteArray(64), "0".repeat(16))))
        }
    }
}
