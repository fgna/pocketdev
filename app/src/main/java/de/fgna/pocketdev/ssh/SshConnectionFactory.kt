package de.fgna.pocketdev.ssh

import com.hierynomus.sshj.key.KeyAlgorithms
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultSecurityProviderConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.Factory
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import net.schmizz.sshj.transport.NegotiatedAlgorithms
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

internal sealed interface SshProbeResult {
    data class HostKey(val fingerprint: String) : SshProbeResult
    data class Authenticated(val publicKeyFingerprint: String?) : SshProbeResult
}

/**
 * Sockets that send at once. Otherwise the system holds back small packets until the previous one is confirmed, and
 * signing in and starting a command each wait about 40 ms for nothing, even in the local network.
 */
internal object PromptSockets : SocketFactory() {
    private fun Socket.prompt() = apply { tcpNoDelay = true }
    override fun createSocket() = Socket().prompt()
    override fun createSocket(host: String, port: Int) = Socket(host, port).prompt()
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = Socket(host, port, localHost, localPort).prompt()
    override fun createSocket(host: InetAddress, port: Int) = Socket(host, port).prompt()
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) = Socket(address, port, localAddress, localPort).prompt()
}

/** Trust and sign-in for commands, terminals and transfers. Discovery never authenticates. */
internal object SshConnectionFactory {
    fun connect(
        profile: SshProfile,
        onClient: (SSHClient) -> Unit = {},
        onDiscoveredFingerprint: (String) -> Unit = {},
        keepAlive: Boolean = false,
        clientFactory: () -> SSHClient = { createClient(keepAlive) },
    ): SSHClient {
        val targets = InetAddress.getAllByName(profile.host).toList()
            .sortedByDescending { it is Inet4Address }.mapNotNull { it.hostAddress }.distinct()
            .ifEmpty { listOf(profile.host) }
        val failures = mutableListOf<String>()
        var hostKeyFailure: Exception? = null
        var lastFailure: Exception? = null
        for (target in targets) {
            val candidate = clientFactory()
            var agreed: NegotiatedAlgorithms? = null
            candidate.addAlgorithmsVerifier { agreed = it; true }
            try {
                // Register ownership before any blocking network operation, including connect.
                onClient(candidate)
                if (profile.hostKeySha256.isBlank()) {
                    candidate.addHostKeyVerifier(object : HostKeyVerifier {
                        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                            onDiscoveredFingerprint(sha256Fingerprint(key))
                            return true
                        }
                        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
                    })
                } else {
                    candidate.addHostKeyVerifier(profile.hostKeySha256.trim())
                }
                try {
                    candidate.connect(target, profile.port)
                } catch (error: IllegalStateException) {
                    // SSHJ says only "Not connected" if the handshake failed very quickly; join() throws the reason.
                    candidate.transport.join(1, TimeUnit.SECONDS)
                    throw error
                }
                if (profile.hostKeySha256.isNotBlank()) SshVersions.remember(profile, candidate, agreed)
                return candidate
            } catch (error: Exception) {
                lastFailure = error
                if (sshFailureKind(error) == SshFailureKind.HOST_KEY) hostKeyFailure = error
                failures += "$target:${profile.port} -> ${error.message ?: error::class.java.simpleName}"
                runCatching { candidate.disconnect() }
                runCatching { candidate.close() }
            }
        }
        // Report a changed host key even if another address was merely unreachable.
        val cause = hostKeyFailure ?: lastFailure
        throw SshConnectException(
            if (hostKeyFailure != null) "The host key of ${profile.host} does not match the trusted fingerprint. " +
                "Verify the server before trusting a new key."
            else "Could not connect to ${profile.host}:${profile.port}. Tried: ${failures.joinToString(" | ")}",
            cause?.let(::sshFailureKind) ?: SshFailureKind.UNREACHABLE, cause,
        )
    }

    /** The format that ssh-keygen -l prints, so users can compare it. Older MD5 pins remain verifiable. */
    internal fun sha256Fingerprint(key: PublicKey): String {
        val encoded = Buffer.PlainBuffer().putPublicKey(key).compactData
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(encoded))
    }

    internal fun createClient(keepAlive: Boolean = false): SSHClient {
        EdwardsProvider.install()
        return SSHClient(DefaultSecurityProviderConfig().apply {
            // RSA stays first: SSHJ negotiates by client preference, so fingerprints that users already
            // pinned remain valid on servers that also offer newer key types.
            setKeyAlgorithms(listOf(
                KeyAlgorithms.RSASHA512(), KeyAlgorithms.RSASHA256(), KeyAlgorithms.EdDSA25519(),
                KeyAlgorithms.ECDSASHANistp256(), KeyAlgorithms.ECDSASHANistp384(), KeyAlgorithms.ECDSASHANistp521(),
            ))
            // SSHJ also offers broken algorithms such as 3DES, RC4, SHA-1 key exchange and MD5 checksums.
            // Filtering keeps SSHJ's own removal of algorithms that the device does not support.
            keyExchangeFactories = keyExchangeFactories.allowed(KEY_EXCHANGES)
            cipherFactories = cipherFactories.allowed(CIPHERS)
            macFactories = macFactories.allowed(MACS)
            if (keepAlive) setKeepAliveProvider(KeepAliveProvider.KEEP_ALIVE)
        }).also { client ->
            client.socketFactory = PromptSockets
            // Without this an unreachable server blocks until the operating system gives up.
            client.connectTimeout = CONNECT_TIMEOUT_MS
            // SSHJ starts this thread in onConnect only when already enabled.
            if (keepAlive) client.connection.keepAlive.keepAliveInterval = 15
        }
    }

    /** Discover the server key or verify authentication without executing a remote command. */
    fun probe(profile: SshProfile, secret: String): SshProbeResult {
        var fingerprint: String? = null
        val client = connect(
            profile,
            onDiscoveredFingerprint = { fingerprint = it },
            clientFactory = { createClient().apply { timeout = CONNECT_TIMEOUT_MS } },
        )
        try {
            return if (profile.hostKeySha256.isBlank()) SshProbeResult.HostKey(checkNotNull(fingerprint))
                else SshProbeResult.Authenticated(authenticate(client, profile, secret))
        } finally {
            runCatching { client.disconnect() }
            runCatching { client.close() }
        }
    }

    /** Connect, authenticate, run and always close. Shared by APK retrieval and file transfer. */
    inline fun <T> withClient(profile: SshProfile, secret: String, block: (SSHClient) -> T): T {
        require(profile.hostKeySha256.isNotBlank()) { "Trust this SSH host in PocketDev first." }
        val client = connect(profile, keepAlive = true)
        try {
            authenticate(client, profile, secret)
            return block(client)
        } finally {
            runCatching { client.disconnect() }
            runCatching { client.close() }
        }
    }

    /**
     * SSHJ needs the public part of an RSA key, which Android's key factory does not hand out for "BEGIN PRIVATE KEY"
     * (PKCS#8). Such a file only wraps an "RSA PRIVATE KEY", which works everywhere. Other keys stay as they are.
     */
    private fun rsaWithoutWrapper(secret: String): String {
        if (!secret.trimStart().startsWith("-----BEGIN PRIVATE KEY-----")) return secret
        return runCatching {
            val content = secret.substringAfter("-----BEGIN PRIVATE KEY-----").substringBefore("-----END")
            val key = PrivateKeyInfo.getInstance(Base64.getMimeDecoder().decode(content))
            if (key.privateKeyAlgorithm.algorithm != PKCSObjectIdentifiers.rsaEncryption) return secret
            val rsa = Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte())).encodeToString(key.parsePrivateKey().toASN1Primitive().encoded)
            "-----BEGIN RSA PRIVATE KEY-----\n$rsa\n-----END RSA PRIVATE KEY-----\n"
        }.getOrDefault(secret)
    }

    /** Returns the fingerprint of the public half of the single key used for sign-in. */
    fun authenticate(client: SSHClient, profile: SshProfile, secret: String): String? {
        require(profile.hostKeySha256.isNotBlank()) { "Trust this SSH host in PocketDev first." }
        if (profile.authMode == AuthMode.PASSWORD) {
            client.authPassword(profile.username, secret)
            return null
        }

        val keys: KeyPairWrapper
        val fingerprint: String
        try {
            val text = secret.trim().replace("\r\n", "\n").replace('\r', '\n') + "\n"
            val provider = client.loadKeys(rsaWithoutWrapper(text), null, noPassphrase)
            // SSHJ loads key providers lazily. Read both halves here so a local key error cannot
            // be mistaken for a rejection by the server.
            keys = KeyPairWrapper(requireNotNull(provider.public), requireNotNull(provider.private))
            fingerprint = sha256Fingerprint(keys.public)
        } catch (error: PassphraseRequired) {
            throw SshConnectException(PROTECTED_PRIVATE_KEY, SshFailureKind.PASSPHRASE_REQUIRED, null)
        } catch (error: Exception) {
            throw SshConnectException(UNREADABLE_PRIVATE_KEY, SshFailureKind.INVALID_PRIVATE_KEY, null)
        }
        try {
            client.authPublickey(profile.username, keys)
        } catch (error: UserAuthException) {
            throw SshConnectException(
                "Public-key sign-in failed after loading the configured key ($fingerprint). " +
                    "Verify the username and the authorized key on the server.",
                SshFailureKind.AUTHENTICATION, null, fingerprint,
            )
        }
        return fingerprint
    }

    private class PassphraseRequired : IllegalStateException()

    private val noPassphrase = object : PasswordFinder {
        override fun reqPassword(resource: Resource<*>?): CharArray = throw PassphraseRequired()
        override fun shouldRetry(resource: Resource<*>?) = false
    }

    /** The available algorithms among [names], in that order of preference. */
    private fun <T> List<Factory.Named<T>>.allowed(names: List<String>): List<Factory.Named<T>> =
        names.mapNotNull { name -> firstOrNull { it.name == name } }

    // Supported by OpenSSH 6.7 (2014) and later. "ext-info-c" is a protocol marker, not a key exchange:
    // without it servers do not announce RSA signatures with SHA-2.
    private val KEY_EXCHANGES = listOf(
        "curve25519-sha256", "curve25519-sha256@libssh.org",
        "ecdh-sha2-nistp521", "ecdh-sha2-nistp384", "ecdh-sha2-nistp256",
        "diffie-hellman-group18-sha512", "diffie-hellman-group16-sha512",
        "diffie-hellman-group-exchange-sha256", "diffie-hellman-group14-sha256", "ext-info-c",
    )
    private val CIPHERS = listOf(
        "aes256-ctr", "aes192-ctr", "aes128-ctr",
        "aes256-gcm@openssh.com", "aes128-gcm@openssh.com", "chacha20-poly1305@openssh.com",
    )
    private val MACS = listOf(
        "hmac-sha2-256-etm@openssh.com", "hmac-sha2-512-etm@openssh.com", "hmac-sha2-256", "hmac-sha2-512",
    )
    private const val CONNECT_TIMEOUT_MS = 15_000
}
