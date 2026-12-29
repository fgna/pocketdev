package de.fgna.pocketdev.ssh

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

internal class SshRelay(private val target: Int) : AutoCloseable {
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()
    @Volatile var open = true
    val port get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                if (!open) { client.close(); continue }
                val remote = Socket("127.0.0.1", target)
                sockets += listOf(client, remote)
                for ((from, to) in listOf(client to remote, remote to client)) thread(isDaemon = true) {
                    runCatching { from.getInputStream().copyTo(to.getOutputStream()) }
                    runCatching { from.close() }
                    runCatching { to.close() }
                }
            }
        }
    }

    fun cut(stayDown: Boolean = false) {
        open = !stayDown
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
    }

    override fun close() { server.close(); cut(stayDown = true) }
}

