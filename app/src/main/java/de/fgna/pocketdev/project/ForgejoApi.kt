package de.fgna.pocketdev.project

import java.io.InputStream
import java.net.Socket
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

enum class ForgejoCheck { OK, UNREACHABLE, UNTRUSTED, REJECTED, UNEXPECTED }

/**
 * One authenticated request to the configured instance. It reuses the instance's own trust settings, never
 * follows redirects, so the token cannot reach another host, and reads only the status and headers.
 */
internal object ForgejoApi {
    fun validToken(token: String) = token.matches(Regex("[\\x21-\\x7E]{1,512}"))

    fun check(config: ForgejoConfig, token: String): ForgejoCheck {
        require(validToken(token)) { "The access token contains invalid characters." }
        return try {
            when (ForgejoTls.open(config).use { request(it, config, token, "/api/v1/user") }.status) {
                200 -> ForgejoCheck.OK
                401, 403 -> ForgejoCheck.REJECTED
                else -> ForgejoCheck.UNEXPECTED
            }
        } catch (_: SSLException) {
            ForgejoCheck.UNTRUSTED
        } catch (_: CertificateException) {
            ForgejoCheck.UNTRUSTED
        } catch (_: java.io.IOException) {
            ForgejoCheck.UNREACHABLE
        }
    }

    /** The number of open "pulls" or "issues", or null if this instance or token does not tell. */
    fun openCount(config: ForgejoConfig, token: String?, repository: String, kind: String): Int? {
        require(RepositoryEndpoint.validName(repository) && kind in setOf("pulls", "issues"))
        val path = "/api/v1/repos/$repository/$kind?state=open&limit=1" + if (kind == "issues") "&type=issues" else ""
        val response = ForgejoTls.open(config).use { request(it, config, token, path) }
        return response.totalCount.takeIf { response.status == 200 }
    }

    private class Response(val status: Int?, val totalCount: Int?)

    private fun request(socket: Socket, config: ForgejoConfig, token: String?, path: String): Response {
        socket.getOutputStream().apply {
            write(
                ("GET ${config.uri.rawPath}$path HTTP/1.1\r\nHost: ${config.uri.rawAuthority}\r\n" +
                    (if (token == null) "" else "Authorization: token $token\r\n") + "Accept: application/json\r\nUser-Agent: PocketDev\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            flush()
        }
        val input = socket.getInputStream()
        val status = Regex("^HTTP/1\\.[01] (\\d{3})(?: .*)?$").find(line(input))?.groupValues?.get(1)?.toInt()
        var total: Int? = null
        if (status == 200) for (count in 1..MAX_HEADERS) {
            val header = line(input)
            if (header.isEmpty()) break
            if (header.substringBefore(':').equals("X-Total-Count", ignoreCase = true)) total = header.substringAfter(':').trim().toIntOrNull()
        }
        return Response(status, total)
    }

    private const val MAX_HEADERS = 100

    private fun line(input: InputStream): String = buildString {
        while (length < 4096) {
            val byte = input.read()
            if (byte < 0 || byte == '\n'.code) break
            if (byte != '\r'.code) append(byte.toChar())
        }
    }
}
