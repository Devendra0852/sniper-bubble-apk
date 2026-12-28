package com.sniper.bubble

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class MitmCertManager private constructor(private val appCtx: Context) {

    private val storePass = "sniper123".toCharArray()
    private val caFile = File(appCtx.filesDir, "sniper_root_ca.p12")
    private val caKeyPair: KeyPair
    private val caCert: X509Certificate
    private val sharedLeafKeyPair: KeyPair
    private val hostCtxCache = ConcurrentHashMap<String, SSLContext>()
    private val rand = SecureRandom()

    init {
        val (kp, cert) = loadOrCreateCa()
        caKeyPair = kp
        caCert = cert
        sharedLeafKeyPair = genRsa2048()
    }

    companion object {
        @Volatile
        private var instance: MitmCertManager? = null

        fun getInstance(ctx: Context): MitmCertManager {
            return instance ?: synchronized(this) {
                instance ?: MitmCertManager(ctx.applicationContext).also { instance = it }
            }
        }
    }

    private fun genRsa2048(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, rand)
        return kpg.generateKeyPair()
    }

    private fun loadOrCreateCa(): Pair<KeyPair, X509Certificate> {
        if (caFile.exists()) {
            try {
                val ks = KeyStore.getInstance("PKCS12")
                FileInputStream(caFile).use { ks.load(it, storePass) }
                val priv = ks.getKey("ca", storePass) as PrivateKey
                val cert = ks.getCertificate("ca") as X509Certificate
                return KeyPair(cert.publicKey, priv) to cert
            } catch (_: Exception) {
                caFile.delete()
            }
        }

        val kp = genRsa2048()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 1825L * 86_400_000L) // 5 years
        val serial = BigInteger(128, rand).abs().max(BigInteger.ONE)
        val subject = X500Name("CN=SniperBubble Root CA, O=SniperBubble, C=IN")

        val builder = JcaX509v3CertificateBuilder(
            subject, serial, notBefore, notAfter, subject, kp.public
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))

        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry("ca", kp.private, storePass, arrayOf(cert))
        FileOutputStream(caFile).use { ks.store(it, storePass) }

        return kp to cert
    }

    fun getSslContextForHost(host: String): SSLContext {
        val cleanHost = host.lowercase().trim()
        return hostCtxCache.computeIfAbsent(cleanHost) { buildHostSslContext(it) }
    }

    private fun buildHostSslContext(host: String): SSLContext {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 300L * 86_400_000L) // < 398 days for Android 11-15
        val serial = BigInteger(128, rand).abs().max(BigInteger.ONE)
        val issuer = X500Name(caCert.subjectX500Principal.name)
        val subject = X500Name("CN=$host")

        val builder = JcaX509v3CertificateBuilder(
            issuer, serial, notBefore, notAfter, subject, sharedLeafKeyPair.public
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage, true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment)
        )
        builder.addExtension(
            Extension.extendedKeyUsage, false,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth)
        )

        val isIp = host.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$"))
        val sanType = if (isIp) GeneralName.iPAddress else GeneralName.dNSName
        builder.addExtension(
            Extension.subjectAlternativeName, false,
            GeneralNames(GeneralName(sanType, host))
        )

        val signer = JcaContentSignerBuilder("SHA256withRSA").build(caKeyPair.private)
        val leafCert = JcaX509CertificateConverter().getCertificate(builder.build(signer))

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry("leaf", sharedLeafKeyPair.private, storePass, arrayOf(leafCert, caCert))

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, storePass)

        val ctx = SSLContext.getInstance("TLS")
        ctx.init(kmf.keyManagers, null, rand)
        return ctx
    }

    fun exportCaCertToDownloads(): String {
        val b64 = Base64.encodeToString(caCert.encoded, Base64.DEFAULT)
        val pem = "-----BEGIN CERTIFICATE-----\n$b64-----END CERTIFICATE-----\n"
        val bytes = pem.toByteArray(Charsets.UTF_8)
        val fileName = "SniperCA.crt"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appCtx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-x509-ca-cert")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Downloads mein file nahi ban saki")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            "Downloads/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val f = File(dir, fileName)
            f.writeBytes(bytes)
            f.absolutePath
        }
    }
}
