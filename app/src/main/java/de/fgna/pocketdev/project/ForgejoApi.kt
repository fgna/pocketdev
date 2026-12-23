package de.fgna.pocketdev.project

import java.io.InputStream
import java.net.Socket
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

enum class ForgejoCheck { OK, UNREACHABLE, UNTRUSTED, REJECTED, UNEXPECTED }

/**
 * One authenticated request to the configured instance. It reuses the instance's own trust settings, never
 * follows redirects, so the token cannot reach another host, and reads only the response status.
 */
internal object ForgejoApi {
    fun validToken(token: String) = token.matches(Regex("[\\x21-\\x7E]{1,512}"))

    fun check(config: ForgejoConfig, token: String): ForgejoCheck {
        require(validToken(token)) { "The access token contains invalid characters." }
        return try {
            when (ForgejoTls.open(config).use { request(it, config, token) }) {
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

    private fun request(socket: Socket, config: ForgejoConfig, token: String): Int? {
        socket.getOutputStream().apply {
            write(
                ("GET ${config.uri.rawPath}/api/v1/user HTTP/1.1\r\nHost: ${config.uri.rawAuthority}\r\n" +
                    "Authorization: token $token\r\nAccept: application/json\r\nUser-Agent: PocketDev\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            flush()
        }
        return Regex("^HTTP/1\\.[01] (\\d{3})(?: .*)?$").find(statusLine(socket.getInputStream()))
            ?.groupValues?.get(1)?.toInt()
    }

    private fun statusLine(input: InputStream): String = buildString {
        while (length < 256) {
            val byte = input.read()
            if (byte < 0 || byte == '\n'.code) break
            if (byte != '\r'.code) append(byte.toChar())
        }
    }
}
