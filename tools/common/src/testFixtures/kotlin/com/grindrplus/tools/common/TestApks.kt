package com.grindrplus.tools.common

import com.android.apksig.ApkSigner
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Signing keys for test APKs. A plays "Grindr" in tests that pass its SHA-1 as the official one. */
enum class TestKey { A, B }

/** Builds tiny signed APKs for tests: a real binary manifest, optional assets and dex files. */
object TestApks {
    private class Signer(val key: PrivateKey, val cert: X509Certificate)

    private val signers = mutableMapOf<TestKey, Signer>()

    @Synchronized
    private fun signer(key: TestKey): Signer = signers.getOrPut(key) {
        val random = SecureRandom.getInstance("SHA1PRNG").apply { setSeed("grindrplus-test-${key.name}".toByteArray()) }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, random) }.generateKeyPair()
        val name = X500Name("CN=GrindrPlus test ${key.name}")
        val holder = JcaX509v3CertificateBuilder(
            name, BigInteger.valueOf(key.ordinal + 1L), Date(0L), Date(4102444800000L), name, pair.public,
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
        Signer(pair.private, JcaX509CertificateConverter().getCertificate(holder))
    }

    fun sha1(key: TestKey): String = ApkFacts.sha1Hex(signer(key).cert.encoded)

    fun build(
        dir: File,
        name: String,
        packageName: String = Grindr.PACKAGE,
        versionName: String = "26.0.1",
        versionCode: Long = 149389,
        split: String? = null,
        key: TestKey = TestKey.A,
        extraAssets: Map<String, ByteArray> = emptyMap(),
        dexFiles: List<ByteArray> = emptyList(),
        targetSdk: Int? = null,
    ): File {
        dir.mkdirs()
        val manifest = AndroidManifestBlock().apply {
            setPackageName(packageName)
            setVersionCode(versionCode.toInt())
            setVersionName(versionName)
            if (split != null) setSplit(split, true)
            if (targetSdk != null) setTargetSdkVersion(targetSdk)
            refreshFull()
        }
        val unsigned = File(dir, "$name.unsigned")
        ZipOutputStream(unsigned.outputStream()).use { zip ->
            fun put(entry: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(entry).apply { time = 315532800000L })
                zip.write(bytes)
                zip.closeEntry()
            }
            put("AndroidManifest.xml", manifest.bytes)
            dexFiles.forEachIndexed { i, dex -> put(if (i == 0) "classes.dex" else "classes${i + 1}.dex", dex) }
            extraAssets.toSortedMap().forEach { (path, bytes) -> put("assets/$path", bytes) }
        }
        val out = File(dir, name)
        val s = signer(key)
        // The older constructor on purpose: the app's tests also see LSPatch's own, older copy of apksig, which has
        // no KeyConfig (the newer constructor fails there with NoSuchMethodError).
        @Suppress("DEPRECATION")
        val config = ApkSigner.SignerConfig.Builder("test", s.key, listOf(s.cert)).build()
        ApkSigner.Builder(listOf(config))
            .setInputApk(unsigned)
            .setOutputApk(out)
            .setMinSdkVersion(24)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
        unsigned.delete()
        return out
    }
}
