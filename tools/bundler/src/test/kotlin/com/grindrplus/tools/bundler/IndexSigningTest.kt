package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.BundleRejected
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64

class IndexSigningTest {
    @get:Rule val tmp = TemporaryFolder()

    private val savedEnv = readEnv

    @After fun restoreEnv() {
        readEnv = savedEnv
    }

    private class Result(val code: Int, val out: String, val err: String)

    private fun cli(vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = PrintStream(out, true, "UTF-8").use { o ->
            PrintStream(err, true, "UTF-8").use { e -> runCli(args.toList(), o, e) }
        }
        return Result(code, out.toString("UTF-8"), err.toString("UTF-8"))
    }

    private fun pem(label: String, der: ByteArray) =
        "-----BEGIN $label-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) +
            "\n-----END $label-----\n"

    private fun newKey(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private fun privatePem(k: KeyPair) = pem("PRIVATE KEY", k.private.encoded)
    private fun publicPem(k: KeyPair) = pem("PUBLIC KEY", k.public.encoded)

    private fun index(): File {
        val text = Index.add(null, IndexEntry("26.0.1", 149389, "grindr-149389-r1.zip", 1234, "a".repeat(64), 1))
        return File(tmp.root, "index.json").apply { writeText(text) }
    }

    private fun write(name: String, text: String) = File(tmp.root, name).apply { writeText(text) }

    private fun signWith(key: KeyPair, index: File): File {
        val sig = File(tmp.root, "index.sig.json")
        readEnv = { if (it == "INDEX_SIGNING_KEY") privatePem(key) else null }
        val r = cli("index-sign", "--index", index.path, "--key-env", "INDEX_SIGNING_KEY", "--out", sig.path)
        assertEquals(r.err, EXIT_OK, r.code)
        return sig
    }

    @Test
    fun signThenVerify() {
        val key = newKey()
        val index = index()
        val sig = signWith(key, index)
        val json = JSONObject(sig.readText())
        assertEquals(1, json.getInt("schema"))
        assertEquals(64, Base64.getDecoder().decode(json.getString("signature")).size)

        val pub = write("pub.pem", publicPem(key))
        val r = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", pub.path)
        assertEquals(r.err, EXIT_OK, r.code)
        assertEquals(json.getString("keyId"), JSONObject(r.out).getString("keyId"))
    }

    @Test
    fun tamperedIndexFails() {
        val key = newKey()
        val index = index()
        val sig = signWith(key, index)
        index.writeText(index.readText().replace("1234", "1235"))
        val r = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", write("pub.pem", publicPem(key)).path)
        assertEquals(EXIT_REFUSED, r.code)
        assertEquals("The index's signature doesn't match: it was changed or not signed by this project", r.err.trim())

        // One added byte at the end counts too: the signature covers the exact bytes.
        val again = index()
        val sig2 = signWith(key, again)
        again.appendText("\n")
        assertThrows(BundleRejected::class.java) {
            IndexSigning.verify(again.readBytes(), sig2.readText(), publicPem(key))
        }
    }

    @Test
    fun wrongKeyFails() {
        val index = index()
        val sig = signWith(newKey(), index)
        val other = newKey()
        val r = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", write("pub.pem", publicPem(other)).path)
        assertEquals(EXIT_REFUSED, r.code)
        assertEquals("The index was signed with a different key", r.err.trim())

        // Same key id claimed, but the signature is by another key.
        val forged = JSONObject(sig.readText())
        forged.put("keyId", IndexSigning.keyId(IndexSigning.rawPublicFromPem(publicPem(other))))
        val e = assertThrows(BundleRejected::class.java) {
            IndexSigning.verify(index.readBytes(), forged.toString(), publicPem(other))
        }
        assertTrue(e.message!!.startsWith("The index's signature doesn't match"))
    }

    /** RFC 8032 test 1: a fixed key, so the key id and the signature never change. */
    @Test
    fun keyIdAndSignatureAreStable() {
        val secret = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val public = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val privatePem = pem("PRIVATE KEY", hex("302e020100300506032b657004220420") + secret)
        val publicPem = pem("PUBLIC KEY", hex("302a300506032b6570032100") + public)

        assertEquals("21fe31dfa154a261", IndexSigning.keyId(public))
        assertEquals("21fe31dfa154a261", IndexSigning.keyId(IndexSigning.rawPublicFromPem(publicPem)))

        val sig = JSONObject(IndexSigning.sign(ByteArray(0), privatePem, "TEST_KEY"))
        assertEquals("21fe31dfa154a261", sig.getString("keyId"))
        assertEquals(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
            Base64.getDecoder().decode(sig.getString("signature")).joinToString("") { "%02x".format(it) },
        )
        IndexSigning.verify(ByteArray(0), sig.toString(), publicPem)
    }

    @Test
    fun placeholderPublicKeyIsRefusedPlainly() {
        val index = index()
        val sig = signWith(newKey(), index)
        val placeholders = listOf(
            "PLACEHOLDER: not added yet\n",
            "-----BEGIN PUBLIC KEY-----\nPLACEHOLDER\n-----END PUBLIC KEY-----\n",
        )
        for (text in placeholders) {
            val placeholder = write("placeholder.pem", text)
            val r = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", placeholder.path)
            assertEquals(EXIT_ERROR, r.code)
            assertEquals("The index-signing public key hasn't been added yet", r.err.trim())
        }
    }

    @Test
    fun missingOrBadKeyNeverShowsTheKey() {
        val index = index()
        val sig = File(tmp.root, "index.sig.json")

        readEnv = { null }
        val missing = cli("index-sign", "--index", index.path, "--key-env", "INDEX_SIGNING_KEY", "--out", sig.path)
        assertEquals(EXIT_ERROR, missing.code)
        assertEquals("INDEX_SIGNING_KEY is not set", missing.err.trim())

        val secretText = "-----BEGIN PRIVATE KEY-----\nTUFZQkVBU0VDUkVUVkFMVUU=\n-----END PRIVATE KEY-----\n"
        readEnv = { secretText }
        val bad = cli("index-sign", "--index", index.path, "--key-env", "INDEX_SIGNING_KEY", "--out", sig.path)
        assertEquals(EXIT_ERROR, bad.code)
        assertEquals("INDEX_SIGNING_KEY is not an Ed25519 private key (PEM)", bad.err.trim())
        assertFalse(bad.err.contains("TUFZQkVB"))
        assertFalse(bad.out.contains("TUFZQkVB"))
        assertFalse(sig.exists())

        // An RSA key is not accepted either.
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        readEnv = { pem("PRIVATE KEY", rsa.private.encoded) }
        val wrongType = cli("index-sign", "--index", index.path, "--key-env", "INDEX_SIGNING_KEY", "--out", sig.path)
        assertEquals(EXIT_ERROR, wrongType.code)
        assertEquals("INDEX_SIGNING_KEY is not an Ed25519 private key (PEM)", wrongType.err.trim())
    }

    @Test
    fun keyIsNeverAFileArgument() {
        val r = cli("index-sign", "--index", index().path, "--key", "key.pem", "--out", File(tmp.root, "s.json").path)
        assertEquals(EXIT_ERROR, r.code)
        assertTrue(r.err, r.err.startsWith("Unknown option: --key"))
    }

    @Test
    fun unreadableIndexIsNotSigned() {
        val key = newKey()
        readEnv = { privatePem(key) }
        val bad = write("index.json", "{ not json")
        val sig = File(tmp.root, "index.sig.json")
        val r = cli("index-sign", "--index", bad.path, "--key-env", "INDEX_SIGNING_KEY", "--out", sig.path)
        assertEquals(EXIT_ERROR, r.code)
        assertFalse(sig.exists())
    }

    @Test
    fun filesAreCheckedAgainstTheSignedIndex() {
        val key = newKey()
        val pub = write("pub.pem", publicPem(key))
        val zips = tmp.newFolder("zips")
        val zip = File(zips, "grindr-149389-r1.zip").apply { writeBytes(ByteArray(1234) { it.toByte() }) }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
        val index = File(tmp.root, "index.json").apply {
            writeText(Index.add(null, IndexEntry("26.0.1", 149389, zip.name, 1234, sha, 1)))
        }
        val sig = signWith(key, index)

        val ok = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", pub.path, "--files", zips.path)
        assertEquals(ok.err, EXIT_OK, ok.code)
        assertEquals(1, JSONObject(ok.out).getInt("files"))

        // A changed byte, same size.
        zip.writeBytes(ByteArray(1234) { if (it == 0) 9 else it.toByte() })
        val changed = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", pub.path, "--files", zips.path)
        assertEquals(EXIT_REFUSED, changed.code)
        assertEquals("grindr-149389-r1.zip doesn't match the SHA-256 in the signed index", changed.err.trim())

        // Another size.
        zip.writeBytes(ByteArray(10))
        val short = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", pub.path, "--files", zips.path)
        assertEquals(EXIT_REFUSED, short.code)
        assertEquals("grindr-149389-r1.zip is 10 bytes, but the signed index says 1234", short.err.trim())

        // A file the index doesn't list.
        zip.delete()
        File(zips, "grindr-1-r1.zip").writeBytes(ByteArray(3))
        val extra = cli("index-verify", "--index", index.path, "--sig", sig.path, "--pub", pub.path, "--files", zips.path)
        assertEquals(EXIT_REFUSED, extra.code)
        assertEquals("grindr-1-r1.zip is not listed in the signed index", extra.err.trim())
    }

    @Test
    fun keyIdIsTheFirst16HexOfTheRawKeysSha256() {
        val key = newKey()
        val raw = IndexSigning.rawPublicFromPem(publicPem(key))
        assertEquals(32, raw.size)
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(raw)
            .joinToString("") { "%02x".format(it) }.substring(0, 16)
        assertEquals(expected, IndexSigning.keyId(raw))
        val sig = JSONObject(IndexSigning.sign("x".toByteArray(), privatePem(key), "K"))
        assertEquals(expected, sig.getString("keyId"))
        assertEquals(setOf("keyId", "schema", "signature"), sig.keySet())
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
