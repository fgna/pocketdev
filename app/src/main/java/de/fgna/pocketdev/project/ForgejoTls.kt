package de.fgna.pocketdev.project

import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/** Dials only the configured endpoint, with only the trust configured for it. */
internal object ForgejoTls {
    fun parse(pem: String): X509Certificate {
        require(pem.matches(Regex("-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\s]+-----END CERTIFICATE-----"))) {
            "Paste one verified public PEM certificate, never a private key."
        }
        // Validity is checked when connecting: an expired certificate must not make the settings unreadable.
        return (CertificateFactory.getInstance("X.509")
            .generateCertificate(pem.byteInputStream()) as X509Certificate)
    }

    fun check(config: ForgejoConfig) {
        if (config.uri.scheme != "https") return // HTTP has no certificate to verify.
        open(config).close()
    }

    /** A connected socket to the instance: TLS with hostname verification, or plain only for consented HTTP. */
    fun open(config: ForgejoConfig): Socket {
        val https = config.uri.scheme == "https"
        val anchor = config.certificate.takeIf { it.isNotEmpty() }?.let(::parse)?.also { it.checkValidity() }
        val host = config.uri.host.removeSurrounding("[", "]")
        val port = config.uri.port.takeIf { it > 0 } ?: if (https) 443 else 80
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            if (!https) return socket
            val tls = factory(anchor).createSocket(socket, host, port, true) as SSLSocket
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.startHandshake()
            val leaf = tls.session.peerCertificates.first() as X509Certificate
            leaf.checkValidity()
            if (anchor != null && anchor.basicConstraints < 0 && leaf != anchor) {
                throw SSLPeerUnverifiedException("The server certificate is not the trusted one.")
            }
            return tls
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
    }

    private fun factory(anchor: X509Certificate?): SSLSocketFactory {
        if (anchor == null) return SSLSocketFactory.getDefault() as SSLSocketFactory
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("forgejo", anchor)
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        managers.init(store)
        return SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }.socketFactory
    }

    private const val TIMEOUT_MS = 8_000
}
