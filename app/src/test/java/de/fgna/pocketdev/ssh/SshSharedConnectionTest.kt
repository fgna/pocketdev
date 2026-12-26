package de.fgna.pocketdev.ssh

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** What commands, terminals and transfers share. No Android device, server or real secrets. */
class SshSharedConnectionTest {
    private val profile = SshProfile("server.invalid", username = "user", hostKeySha256 = "SHA256:pinned")

    @Test fun keepaliveWaitsForAnswersAndIsOnlyUsedOnRequest() {
        SshConnectionFactory.createClient(keepAlive = true).use {
            assertEquals(15, it.connection.keepAlive.keepAliveInterval)
            assertTrue(it.connection.keepAlive is net.schmizz.keepalive.KeepAliveRunner)
            assertEquals(5, (it.connection.keepAlive as net.schmizz.keepalive.KeepAliveRunner).maxAliveCount)
        }
        SshConnectionFactory.createClient().use {
            assertEquals(0, it.connection.keepAlive.keepAliveInterval)
        }
    }

    private class SetupSocket : Socket() {
        var connectionTimeout: Int? = null
        var readTimeout: Int? = null
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            connectionTimeout = timeout
        }
        override fun setSoTimeout(timeout: Int) {
            super.setSoTimeout(timeout)
            readTimeout = timeout
        }
        override fun getInputStream(): InputStream = throw IOException("Stop before SSH handshake")
    }

    @Test fun socketReadsStayUnboundedWhileKeepaliveOwnsDeadPeerDetection() {
        val socket = SetupSocket()
        SshConnectionFactory.createClient(keepAlive = true).use { client ->
            client.socketFactory = object : SocketFactory() {
                override fun createSocket(): Socket = socket
                override fun createSocket(host: String, port: Int): Socket = error("Unexpected socket overload")
                override fun createSocket(host: InetAddress, port: Int): Socket = error("Unexpected socket overload")
                override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
                    error("Unexpected socket overload")
                override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
                    error("Unexpected socket overload")
            }
            // The real SocketClient.onConnect applies SO_TIMEOUT. Abort before key exchange; no SSH host or timing sleeps.
            assertThrows(SshConnectException::class.java) {
                SshConnectionFactory.connect(profile.copy(
                    host = "127.0.0.1",
                    hostKeySha256 = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                ), clientFactory = { client })
            }
            assertEquals(15_000, socket.connectionTimeout)
            assertEquals("An idle connection must not depend on socket read timeouts", 0, socket.readTimeout)
        }
        assertTrue(socket.isClosed)
    }

    private class AuthClient : net.schmizz.sshj.SSHClient() {
        var passwords = 0
        var keys = 0
        override fun authPassword(username: String, password: String) {
            assertEquals("user", username)
            assertEquals("protected-secret", password)
            passwords++
        }
        override fun authPublickey(username: String, vararg providers: net.schmizz.sshj.userauth.keyprovider.KeyProvider) {
            assertEquals("user", username)
            // Forces SSHJ to actually parse the in-memory key, without SSH or a key file.
            assertNotNull(providers.single().private)
            keys++
        }
    }

    @Test fun sharedAuthenticationRefusesUnpinnedHostAndSupportsPasswordAndInMemoryPrivateKey() {
        AuthClient().use { client ->
            assertThrows(IllegalArgumentException::class.java) {
                SshConnectionFactory.authenticate(client, profile.copy(hostKeySha256 = ""), "protected-secret")
            }
            assertEquals(0, client.passwords)
            SshConnectionFactory.authenticate(client, profile, "protected-secret")
            assertEquals(1, client.passwords)
            val key = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val encoded = java.util.Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(key.private.encoded)
            val pem = "-----BEGIN PRIVATE KEY-----\n" + encoded + "\n-----END PRIVATE KEY-----\n"
            SshConnectionFactory.authenticate(client, profile.copy(authMode = AuthMode.PRIVATE_KEY), pem)
            assertEquals(1, client.keys)
        }
    }

    @Test fun sharedCommandAuthenticationParsesOpenSshPrivateKeyFromMemory() {
        // Synthetic test-only key; never used for a server or any real account.
        val pem = checkNotNull(javaClass.getResourceAsStream("/issue89-test-only-openssh.key"))
            .bufferedReader().use { it.readText() }
        assertTrue(pem.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        AuthClient().use { client ->
            SshConnectionFactory.authenticate(client, profile.copy(authMode = AuthMode.PRIVATE_KEY), pem)
            assertEquals(1, client.keys)
        }
    }

}
