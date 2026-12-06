package com.cleanapk.patcher.pipeline

import android.content.Context
import com.android.apksig.ApkSigner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Manages a persistent PKCS12 keystore in `context.filesDir` and signs APKs with
 * Google's `apksig` (`ApkSigner`) using v1, v2, and v3 signatures.
 */
object ApkSignerManager {

    private const val KEYSTORE_FILE = "cleanapk_signing.p12"
    private const val KEY_ALIAS = "cleanapk"
    private val STORE_PASSWORD = "cleanapk_store_pass".toCharArray()

    fun getCleanApkCertSha256(context: Context): ByteArray {
        val signerConfig = loadOrCreateSignerConfig(context)
        val cert = signerConfig.certificates.first()
        return java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
    }

    fun signApk(
        context: Context,
        inputApk: File,
        outputApk: File,
        minSdkVersion: Int = 26
    ) {
        val signerConfig = loadOrCreateSignerConfig(context)
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(outputApk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(minSdkVersion)
            .build()
            .sign()
    }

    @Synchronized
    private fun loadOrCreateSignerConfig(context: Context): ApkSigner.SignerConfig {
        val ksFile = File(context.filesDir, KEYSTORE_FILE)
        val ks = KeyStore.getInstance("PKCS12")

        if (ksFile.exists()) {
            FileInputStream(ksFile).use { ks.load(it, STORE_PASSWORD) }
            val privateKey = ks.getKey(KEY_ALIAS, STORE_PASSWORD) as PrivateKey
            val cert = ks.getCertificate(KEY_ALIAS) as X509Certificate
            return ApkSigner.SignerConfig.Builder(KEY_ALIAS, privateKey, listOf(cert)).build()
        }

        ks.load(null, null)
        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }.generateKeyPair()

        val cert = generateSelfSignedX509(keyPair)
        ks.setKeyEntry(KEY_ALIAS, keyPair.private, STORE_PASSWORD, arrayOf(cert))
        FileOutputStream(ksFile).use { ks.store(it, STORE_PASSWORD) }

        return ApkSigner.SignerConfig.Builder(KEY_ALIAS, keyPair.private, listOf(cert)).build()
    }

    /**
     * Pure-Kotlin DER X.509 v3 self-signed certificate generator (no BouncyCastle/sun.security needed).
     */
    private fun generateSelfSignedX509(keyPair: KeyPair): X509Certificate {
        // OID 1.2.840.113549.1.1.11 = sha256WithRSAEncryption
        val sha256RsaAlgId = derSeq(
            derOid(byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b)),
            byteArrayOf(0x05, 0x00) // NULL
        )

        // Name: CN=CleanApk Patcher
        val cnAttr = derSeq(
            derOid(byteArrayOf(0x55, 0x04, 0x03)), // commonName
            derUtf8String("CleanApk Patcher")
        )
        val name = derSeq(derSet(cnAttr))

        val serial = BigInteger(63, SecureRandom()).abs().max(BigInteger.ONE)
        val validity = derSeq(
            derUtcTime("250101000000Z"),
            derUtcTime("491231235959Z")
        )

        val version = derTag(0xa0, derInteger(BigInteger.valueOf(2))) // v3 = 2
        val tbsCert = derSeq(
            version,
            derInteger(serial),
            sha256RsaAlgId,
            name,
            validity,
            name,
            keyPair.public.encoded
        )

        val sigBytes = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbsCert)
            sign()
        }

        val fullCert = derSeq(
            tbsCert,
            sha256RsaAlgId,
            derBitString(sigBytes)
        )

        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(ByteArrayInputStream(fullCert)) as X509Certificate
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write(len shr 8)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write(len shr 16)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val buf = ByteArrayOutputStream()
        items.forEach { buf.write(it) }
        return derTag(0x30, buf.toByteArray())
    }

    private fun derSet(vararg items: ByteArray): ByteArray {
        val buf = ByteArrayOutputStream()
        items.forEach { buf.write(it) }
        return derTag(0x31, buf.toByteArray())
    }

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derOid(encodedOidBytes: ByteArray): ByteArray = derTag(0x06, encodedOidBytes)

    private fun derUtf8String(text: String): ByteArray =
        derTag(0x0c, text.toByteArray(StandardCharsets.UTF_8))

    private fun derUtcTime(time: String): ByteArray =
        derTag(0x17, time.toByteArray(StandardCharsets.US_ASCII))

    private fun derBitString(bytes: ByteArray): ByteArray {
        val padded = ByteArray(bytes.size + 1)
        padded[0] = 0x00 // 0 unused bits
        System.arraycopy(bytes, 0, padded, 1, bytes.size)
        return derTag(0x03, padded)
    }
}
