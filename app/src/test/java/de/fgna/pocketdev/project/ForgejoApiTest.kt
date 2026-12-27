package de.fgna.pocketdev.project

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class ForgejoApiTest {
    private fun check(response: String, path: String = "") = exchange(response, path) { ForgejoApi.check(it, "secret") }

    private fun <T> exchange(response: String, path: String = "", call: (ForgejoConfig) -> T): Pair<T, String> =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            var request = ""
            val worker = thread(isDaemon = true) {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    request = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.joinToString("\n")
                    socket.getOutputStream().write(response.toByteArray())
                }
            }
            val result = call(ForgejoConfig("http://127.0.0.1:${server.localPort}$path", allowHttp = true))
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

    @Test fun countsComeFromTheHeaderAndAreNeverGuessed() {
        fun count(response: String, token: String? = "secret") = exchange(response, "/git") { ForgejoApi.openCount(it, token, "me/app", "issues") }
        val (seven, request) = count("HTTP/1.1 200 OK\r\nServer: x\r\nx-total-count: 7\r\n\r\n[]")
        assertEquals(7, seven)
        assertTrue(request, request.startsWith("GET /git/api/v1/repos/me/app/issues?state=open&limit=1&type=issues HTTP/1.1"))
        assertEquals(0, count("HTTP/1.1 200 OK\r\nX-Total-Count: 0\r\n\r\n[]").first)
        assertNull(count("HTTP/1.1 200 OK\r\n\r\nX-Total-Count: 9").first)
        assertNull(count("HTTP/1.1 404 Not Found\r\nX-Total-Count: 9\r\n\r\n").first)
        assertFalse(count("HTTP/1.1 200 OK\r\n\r\n", null).second.contains("Authorization"))
    }
}
