package com.mobilemail.testing

import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer

/**
 * Generates a self-signed localhost TLS certificate once per test JVM using JDK `keytool`
 * so MockWebServer integration tests exercise real HTTPS origins without production bypasses.
 */
object TestTls {
    private const val STORE_PASSWORD = "changeit"
    private const val KEY_ALIAS = "test-localhost"

    private val keyStore: KeyStore by lazy {
        val keystoreFile = File.createTempFile("mobilemail-test-tls-", ".p12")
        keystoreFile.delete()
        try {
            val process = ProcessBuilder(
                "keytool",
                "-genkeypair",
                "-alias", KEY_ALIAS,
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-storetype", "PKCS12",
                "-keystore", keystoreFile.absolutePath,
                "-storepass", STORE_PASSWORD,
                "-keypass", STORE_PASSWORD,
                "-dname", "CN=localhost",
                "-ext", "SAN=DNS:localhost,IP:127.0.0.1",
                "-validity", "1"
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "keytool failed: $output" }
            KeyStore.getInstance("PKCS12").apply {
                keystoreFile.inputStream().use { load(it, STORE_PASSWORD.toCharArray()) }
            }
        } finally {
            keystoreFile.delete()
        }
    }

    val trustManager: X509TrustManager by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        factory.trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    val serverSocketFactory: SSLSocketFactory by lazy {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, STORE_PASSWORD.toCharArray())
        val context = SSLContext.getInstance("TLS")
        context.init(kmf.keyManagers, null, SecureRandom())
        context.socketFactory
    }

    val clientSocketFactory: SSLSocketFactory by lazy {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager), SecureRandom())
        context.socketFactory
    }

    fun httpsServer(): MockWebServer = MockWebServer().apply {
        useHttps(this@TestTls.serverSocketFactory, false)
    }

    fun trustedClient(): OkHttpClient = OkHttpClient.Builder()
        .sslSocketFactory(clientSocketFactory, trustManager)
        .build()
}
