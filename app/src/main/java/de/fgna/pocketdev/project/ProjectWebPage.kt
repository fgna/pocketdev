package de.fgna.pocketdev.project

import java.net.URI

/** The optional web page of a project, such as a dashboard served by the development server. */
object ProjectWebPage {
    private val PORT_AND_PATH = Regex(":?(\\d{1,5})([/?#].*)?")

    /**
     * The address to open. A port such as `8790` or `8790/path` means the project's SSH host.
     * Returns null when no page is configured and throws when the value cannot be opened.
     */
    fun resolve(value: String, sshHost: String): String? {
        val text = value.trim()
        if (text.isEmpty()) return null
        val host = if (':' in sshHost && !sshHost.startsWith('[')) "[$sshHost]" else sshHost
        val url = PORT_AND_PATH.matchEntire(text)?.let { match ->
            "http://$host:${match.groupValues[1]}${match.groupValues[2].ifEmpty { "/" }}"
        } ?: text
        val uri = runCatching { URI(url) }.getOrNull()
        require(
            uri != null && uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && (uri.port == -1 || uri.port in 1..65_535),
        ) { "Web page must be a port such as 8790 or an http(s) address" }
        return url
    }

    fun validateOptional(value: String) {
        resolve(value, "localhost")
    }
}
