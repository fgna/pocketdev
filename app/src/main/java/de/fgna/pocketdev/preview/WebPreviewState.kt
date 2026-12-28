package de.fgna.pocketdev.preview

import java.net.URI

enum class PreviewPhase { STOPPED, STARTING, READY, STOPPING, FAILED }

data class WebPreviewState(
    val phase: PreviewPhase = PreviewPhase.STOPPED,
    val projectId: String? = null,
    val projectName: String = "",
    val serverId: String? = null,
    val browserUrl: String? = null,
    val remotePort: Int? = null,
    val remotePid: Long? = null,
    val error: String? = null,
) {
    val busy: Boolean get() = phase in setOf(PreviewPhase.STARTING, PreviewPhase.READY, PreviewPhase.STOPPING)
    // URLs can carry development-server tokens. Never include them in diagnostics.
    override fun toString() = "WebPreviewState(phase=$phase, error=$error)"
}

internal sealed interface WebPreviewTarget {
    class Static(val directory: String) : WebPreviewTarget {
        init {
            require(directory.startsWith('/') && directory.trimEnd('/').isNotEmpty() && directory.none { it.isISOControl() }) {
                "Select an absolute website directory."
            }
        }
    }

    class Existing private constructor(val host: String, val port: Int, private val suffix: String, val fallbackToIpv6: Boolean) : WebPreviewTarget {
        fun browserUrl(localPort: Int) = "http://127.0.0.1:$localPort$suffix"
        override fun toString() = "Existing localhost HTTP preview"

        companion object {
            fun parse(value: String): Existing {
                val invalid = "Select an HTTP localhost URL with a valid port."
                require(value.none { it.isISOControl() }) { invalid }
                val uri = try { URI(value) } catch (_: Exception) { throw IllegalArgumentException(invalid) }
                require(uri.scheme.equals("http", ignoreCase = true) && uri.rawUserInfo == null) { invalid }
                val host = when (uri.host?.lowercase()) {
                    "localhost", "127.0.0.1" -> "127.0.0.1"
                    "[::1]", "::1" -> "::1"
                    else -> throw IllegalArgumentException(invalid)
                }
                // Reject malformed/empty ports instead of silently turning them into port 80.
                val authority = uri.rawAuthority ?: throw IllegalArgumentException(invalid)
                val base = if (host == "::1") "[::1]" else uri.host
                require(authority.equals(base, true) || authority.substringAfterLast(':').let { port ->
                    authority.substringBeforeLast(':').equals(base, true) && port.isNotEmpty() && port.all(Char::isDigit)
                }) { invalid }
                val port = if (uri.port == -1) 80 else uri.port
                require(port in 1..65535) { invalid }
                val suffix = uri.rawPath.orEmpty().ifEmpty { "/" } +
                    (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: "")
                return Existing(host, port, suffix, uri.host.equals("localhost", ignoreCase = true))
            }
        }
    }
}

/** Candidates are inert until the user explicitly selects one. */
internal fun previewOutputUrls(output: String): List<String> =
    Regex("""http://[^\s\p{Cntrl}<>\"']+""", RegexOption.IGNORE_CASE).findAll(output).map { it.value }
        .filter { runCatching { WebPreviewTarget.Existing.parse(it) }.isSuccess }.distinct().toList()
