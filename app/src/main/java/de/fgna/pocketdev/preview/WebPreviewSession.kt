package de.fgna.pocketdev.preview

import com.google.gson.JsonParser
import de.fgna.pocketdev.ssh.PromptSockets
import de.fgna.pocketdev.ssh.SshConnectionFactory
import de.fgna.pocketdev.ssh.SshProfile
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.direct.Session
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Focused forwarding ownership recovered from #142. run/close execute off the Android main thread. */
internal class WebPreviewSession(
    private val localPort: Int = 0,
    private val onState: (WebPreviewState) -> Unit,
) : Closeable {
    private val lock = Any()
    private var started = false
    private var workerThread: Thread? = null
    @Volatile private var closed = false
    private var listener: OwnedListener? = null
    private var client: SSHClient? = null
    private var sshSocket: Socket? = null
    private var channel: Session? = null
    private var command: Session.Command? = null
    private var listenerThread: Thread? = null

    fun run(profile: SshProfile, secret: String, target: WebPreviewTarget) {
        synchronized(lock) {
            if (started || closed) return
            started = true
            workerThread = Thread.currentThread()
            onState(WebPreviewState(phase = PreviewPhase.STARTING))
        }
        var failure: String? = null
        try {
            require(profile.hostKeySha256.isNotBlank()) { "Trust this project's SSH host first." }
            require(secret.isNotBlank()) { "Store authentication for this project's SSH server first." }
            val socket = ownResource(OwnedListener()) { listener = it }
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), localPort))
            val ssh = SshConnectionFactory.connect(profile, keepAlive = true, onClient = { candidate ->
                own {
                    candidate.socketFactory = ownedSocketFactory
                    client = candidate
                }
            })
            own { check(ssh.isConnected) }
            SshConnectionFactory.authenticate(ssh, profile, secret)
            var remotePid: Long? = null
            val destination = when (target) {
                is WebPreviewTarget.Existing -> target
                is WebPreviewTarget.Static -> {
                    val session = ownResource(ssh.startSession()) { channel = it }
                    val process = ownResource(session.exec(StaticPreviewServer.command(target.directory))) { command = it }
                    // A broken Python startup cannot leave STARTING indefinitely.
                    val reader = Executors.newSingleThreadExecutor { runnable ->
                        Thread(runnable, "preview-startup").apply { isDaemon = true }
                    }
                    val line = try {
                        reader.submit<String> { process.inputStream.bufferedReader().readLine() }
                            .get(15, TimeUnit.SECONDS)
                    } finally { reader.shutdownNow() }
                    val report = JsonParser.parseString(line).asJsonObject
                    val port = report.get("port").asInt
                    remotePid = report.get("pid").asLong
                    check(port in 1..65535 && remotePid > 0)
                    WebPreviewTarget.Existing.parse("http://127.0.0.1:$port/")
                }
            }
            // localhost may name an IPv6-only dev server. Probe only literal loopback addresses;
            // never delegate destination validation to remote DNS or /etc/hosts.
            val remoteHost = if (destination.fallbackToIpv6) {
                try {
                    ssh.newDirectConnection("127.0.0.1", destination.port).use { }
                    "127.0.0.1"
                } catch (_: Exception) {
                    own { check(ssh.isConnected) }
                    "::1"
                }
            } else destination.host
            val exited = CountDownLatch(1)
            val thread = Thread({
                try {
                    ssh.newLocalPortForwarder(
                        Parameters("127.0.0.1", socket.localPort, remoteHost, destination.port), socket,
                    ).listen()
                } catch (_: Exception) {
                    // Exception messages can contain URL/token data; publish only fixed diagnostics.
                } finally { exited.countDown() }
            }, "pocketdev-web-preview").apply { isDaemon = true }
            own { listenerThread = thread; thread.start() }
            // Confirm an HTTP response through the actual forward before exposing the browser URL.
            Socket().use { probe ->
                probe.connect(InetSocketAddress("127.0.0.1", socket.localPort), 5000)
                probe.soTimeout = 5000
                probe.getOutputStream().write("HEAD / HTTP/1.0\r\nHost: localhost\r\n\r\n".toByteArray())
                check(probe.getInputStream().bufferedReader().readLine()?.startsWith("HTTP/") == true)
            }
            own {
                check(exited.count > 0 && ssh.isConnected && ssh.isAuthenticated)
                onState(WebPreviewState(
                    phase = PreviewPhase.READY, browserUrl = destination.browserUrl(socket.localPort),
                    remotePort = destination.port, remotePid = remotePid,
                ))
            }
            while (!closed && !exited.await(250, TimeUnit.MILLISECONDS)) {
                check(ssh.isConnected && ssh.isAuthenticated) { "disconnected" }
                check(command?.isOpen != false) { "server exited" }
            }
            if (!closed) failure = "Web preview connection ended. Start it again."
        } catch (_: Exception) {
            if (!closed) failure = "Web preview failed. Check SSH, Python 3, the selected directory or localhost server, then retry."
        } finally { finish(failure) }
    }

    /** Ownership is registered before blocking work, so Stop also cancels startup and authentication. */
    private inline fun own(block: () -> Unit) = synchronized(lock) {
        check(!closed) { "Preview stopped" }
        block()
    }

    private inline fun <T : Closeable> ownResource(resource: T, register: (T) -> Unit): T {
        try { own { register(resource) } }
        catch (error: Exception) { runCatching { resource.close() }; throw error }
        return resource
    }

    override fun close() = finish(null)

    fun fail(message: String) = finish(message)

    private fun finish(failure: String?) {
        synchronized(lock) {
            if (closed) return
            closed = true
            onState(WebPreviewState(phase = PreviewPhase.STOPPING))
        }
        if (workerThread !== Thread.currentThread()) workerThread?.interrupt()
        runCatching { listener?.close() }
        listenerThread?.interrupt()
        // This stdin belongs to precisely the Python process we started, never an existing dev server.
        runCatching { command?.outputStream?.close() }
        runCatching { command?.join(2, TimeUnit.SECONDS) }
        // Polite disconnect alone can leave a key exchange waiting for its timeout.
        runCatching { sshSocket?.close() }
        runCatching { client?.disconnect() }
        runCatching { client?.close() }
        runCatching { channel?.close() }
        if (listenerThread !== Thread.currentThread()) runCatching { listenerThread?.join(1000) }
        synchronized(lock) {
            listener = null
            command = null
            channel = null
            client = null
            sshSocket = null
            listenerThread = null
            workerThread = null
            onState(WebPreviewState(
                phase = if (failure == null) PreviewPhase.STOPPED else PreviewPhase.FAILED, error = failure,
            ))
        }
    }

    /** Register the socket before connect, including Stop just before SSHJ starts its handshake. */
    private val ownedSocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = ownResource(PromptSockets.createSocket()) { sshSocket = it }
        override fun createSocket(host: String, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = createSocket().apply {
            bind(InetSocketAddress(local, localPort)); connect(InetSocketAddress(host, port))
        }
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = createSocket().apply {
            bind(InetSocketAddress(local, localPort)); connect(InetSocketAddress(host, port))
        }
    }

    /** Also close accepted phone sockets; SSHJ's stream monitor can otherwise retain them briefly. */
    private class OwnedListener : ServerSocket() {
        private val peers = mutableListOf<Socket>()
        override fun accept(): Socket = super.accept().also { peer ->
            synchronized(peers) {
                if (isClosed) peer.close()
                else { peers.removeAll { it.isClosed }; peers += peer }
            }
        }
        override fun close() {
            super.close()
            synchronized(peers) { peers.toList().also { peers.clear() } }.forEach { runCatching { it.close() } }
        }
    }
}
