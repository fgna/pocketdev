package de.fgna.pocketdev.project

import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/** Only the configured endpoint is dialled. No cookies, credentials, redirects or draft data. */
internal object ForgejoTls {
    fun parse(pem: String): X509Certificate {
        require(pem.matches(Regex("-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\s]+-----END CERTIFICATE-----"))) {
            "Paste one verified public PEM certificate, never a private key."
        }
        return (CertificateFactory.getInstance("X.509")
            .generateCertificate(pem.byteInputStream()) as X509Certificate).also { it.checkValidity() }
    }

    fun check(config: ForgejoConfig) {
        if (config.uri.scheme != "https") return // HTTP is handled exclusively by the browser.
        val anchor = config.certificate.takeIf { it.isNotEmpty() }?.let(::parse)
        val factory = if (anchor == null) SSLSocketFactory.getDefault() as SSLSocketFactory else {
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("forgejo", anchor)
            }
            val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            managers.init(store)
            SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }.socketFactory
        }
        val host = config.uri.host.removeSurrounding("[", "]")
        val port = config.uri.port.takeIf { it > 0 } ?: 443
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 8000)
            socket.soTimeout = 8000
            (factory.createSocket(socket, host, port, true) as SSLSocket).use { tls ->
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                val leaf = tls.session.peerCertificates.first() as X509Certificate
                leaf.checkValidity()
                if (anchor != null && anchor.basicConstraints < 0) require(leaf == anchor)
            }
        }
    }
}
