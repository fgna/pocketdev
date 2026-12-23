package de.fgna.pocketdev.ssh

import com.hierynomus.sshj.key.KeyAlgorithms
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultSecurityProviderConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

/** Shared command/tunnel trust and authentication boundary. Discovery never authenticates. */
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
                candidate.connect(target, profile.port)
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
            if (keepAlive) setKeepAliveProvider(KeepAliveProvider.KEEP_ALIVE)
        }).also { client ->
            // Without this an unreachable server blocks until the operating system gives up.
            client.connectTimeout = CONNECT_TIMEOUT_MS
            // SSHJ starts this thread in onConnect only when already enabled.
            if (keepAlive) client.connection.keepAlive.keepAliveInterval = 15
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

    fun authenticate(client: SSHClient, profile: SshProfile, secret: String) {
        require(profile.hostKeySha256.isNotBlank()) { "Trust this SSH host in PocketDev first." }
        when (profile.authMode) {
            AuthMode.PASSWORD -> client.authPassword(profile.username, secret)
            // SSHJ accepts key contents directly; no exported or temporary private-key file.
            AuthMode.PRIVATE_KEY -> {
                val keys = try {
                    client.loadKeys(secret, null, null)
                } catch (error: java.io.IOException) {
                    throw SshConnectException("The stored private key could not be read. Paste the complete key, " +
                        "including its BEGIN and END lines.", SshFailureKind.AUTHENTICATION, error)
                }
                client.authPublickey(profile.username, keys)
            }
        }
    }

    private const val CONNECT_TIMEOUT_MS = 15_000
}
