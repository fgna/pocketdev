package de.fgna.pocketdev.project

import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.Base64
import javax.net.ssl.*
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class ForgejoTlsTest {
    @Test fun trustsOnlyTheConfiguredCertificateAndChecksHostname() {
        val dir = Files.createTempDirectory("forgejo-tls").toFile()
        val password = "test-only"
        fun generate(name: String): KeyStore {
            val file = File(dir, "$name.p12")
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").absolutePath, "-genkeypair",
                "-storetype", "PKCS12", "-keystore", file.absolutePath, "-storepass", password,
                "-alias", "tls", "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost",
            ).redirectErrorStream(true).start()
            val log = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { log }
            return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password.toCharArray()) } }
        }
        try {
            val original = SSLSocketFactory.getDefault()
            val key = generate("first")
            val pem = "-----BEGIN CERTIFICATE-----\n" +
                Base64.getEncoder().encodeToString(key.getCertificate("tls").encoded) + "\n-----END CERTIFICATE-----"
            fun connect(keys: KeyStore, certificate: String, host: String = "localhost") {
                val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                km.init(keys, password.toCharArray())
                val context = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }
                context.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
                    server.soTimeout = 5000
                    val worker = thread(isDaemon = true) {
                        runCatching { (server.accept() as SSLSocket).use { it.startHandshake() } }
                    }
                    try {
                        ForgejoTls.check(ForgejoConfig("https://$host:${server.localPort}", certificate = certificate))
                    } finally {
                        worker.join(5000)
                    }
                }
            }
            connect(key, pem)
            assertThrows(SSLException::class.java) { connect(key, "") }
            assertThrows(SSLException::class.java) { connect(key, pem, "127.0.0.1") }
            val changed = generate("second")
            assertThrows(SSLException::class.java) { connect(changed, pem) }
            assertEquals(original.javaClass, SSLSocketFactory.getDefault().javaClass)
        } finally {
            dir.deleteRecursively()
        }
    }
}
