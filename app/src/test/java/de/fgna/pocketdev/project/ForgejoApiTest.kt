package de.fgna.pocketdev.project

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class ForgejoApiTest {
    private fun check(response: String, path: String = ""): Pair<ForgejoCheck, String> =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            var request = ""
            val worker = thread(isDaemon = true) {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    request = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.joinToString("\n")
                    socket.getOutputStream().write(response.toByteArray())
                }
            }
            val result = ForgejoApi.check(ForgejoConfig("http://127.0.0.1:${server.localPort}$path", allowHttp = true), "secret")
            worker.join(5000)
            result to request
        }

    @Test fun sendsTokenToTheConfiguredPath() {
        val (result, request) = check("HTTP/1.1 200 OK\r\n\r\n{}", "/git")
        assertEquals(ForgejoCheck.OK, result)
        assertTrue(request, request.startsWith("GET /git/api/v1/user HTTP/1.1\nHost: 127.0.0.1:"))
        assertTrue(request, request.contains("Authorization: token secret"))
    }

    @Test fun distinguishesRejectionFromOtherAnswers() {
        assertEquals(ForgejoCheck.REJECTED, check("HTTP/1.1 401 Unauthorized\r\n\r\n").first)
        assertEquals(ForgejoCheck.REJECTED, check("HTTP/1.1 403 Forbidden\r\n\r\n").first)
        assertEquals(ForgejoCheck.UNEXPECTED, check("HTTP/1.1 404 Not Found\r\n\r\n").first)
        assertEquals(ForgejoCheck.UNEXPECTED, check("SSH-2.0-OpenSSH_9.6\r\n").first)
        // A redirect is not followed, so the token stays with the configured host.
        assertEquals(ForgejoCheck.UNEXPECTED, check("HTTP/1.1 302 Found\r\nLocation: http://example.org/\r\n\r\n").first)
    }

    @Test fun reportsUnreachableServer() {
        val port = ServerSocket(0).use { it.localPort }
        assertEquals(ForgejoCheck.UNREACHABLE,
            ForgejoApi.check(ForgejoConfig("http://127.0.0.1:$port", allowHttp = true), "secret"))
    }

    @Test fun refusesTokensThatCouldAlterTheRequest() {
        for (token in listOf("", "a b", "a\r\nHost: other")) {
            assertThrows(IllegalArgumentException::class.java) {
                ForgejoApi.check(ForgejoConfig("http://127.0.0.1:1", allowHttp = true), token)
            }
        }
    }
}
