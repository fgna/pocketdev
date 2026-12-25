package de.fgna.pocketdev.project

import java.net.URI

enum class GitProvider { GitHub, Forgejo }

data class ForgejoConfig(
    val base: String,
    val sshPort: Int = 22,
    val allowHttp: Boolean = false,
    val certificate: String = "",
) {
    val uri = runCatching { URI(base) }.getOrNull()
        ?: throw IllegalArgumentException("Enter a valid Forgejo base URL.")

    init {
        require(uri.host != null && '%' !in uri.host && uri.host.trimEnd('.').lowercase() != "github.com" &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            !uri.rawAuthority.endsWith(':') && (uri.port == -1 || uri.port in 1..65535) &&
            (uri.rawPath.isEmpty() || uri.rawPath.drop(1).split('/').all {
                it.matches(Regex("[A-Za-z0-9._~-]+")) && it != "." && it != ".."
            })) { "Use a Forgejo host and optional path without credentials, query or trailing slash." }
        require(uri.scheme == "https" || (uri.scheme == "http" && allowHttp && certificate.isEmpty())) {
            "Use HTTPS or explicitly allow unencrypted HTTP without a certificate."
        }
        require(sshPort in 1..65535) { "SSH port must be 1–65535." }
        if (certificate.isNotEmpty()) ForgejoTls.parse(certificate)
    }
}

data class RepositorySettings(
    val forgejo: ForgejoConfig? = null,
    val defaultProvider: GitProvider = GitProvider.GitHub,
) {
    init { require(defaultProvider == GitProvider.GitHub || forgejo != null) { MISSING } }

    fun endpoint(provider: GitProvider): RepositoryEndpoint = when (provider) {
        GitProvider.GitHub -> RepositoryEndpoint()
        GitProvider.Forgejo -> RepositoryEndpoint(requireNotNull(forgejo) { MISSING })
    }

    companion object {
        const val MISSING = "Configure Forgejo under More → Git hosting to use this project’s repository."
    }
}

class RepositoryEndpoint(val forgejo: ForgejoConfig? = null) {
    val base = forgejo?.base ?: "https://github.com"
    private val host = forgejo?.uri?.host ?: "github.com"
    private val port = forgejo?.sshPort ?: 22

    fun parse(input: String): String {
        val repo = input.trim().removeSuffix("/").removePrefix("$base/").removeSuffix(".git")
        require(validName(repo)) { "Enter owner/name or $base/owner/name" }
        return repo
    }

    fun web(repo: String): String {
        require(validName(repo)) { "Configure a repository as owner/name first." }
        return "$base/$repo"
    }

    fun issueUrl(repo: String) = "${web(repo)}/issues/new"

    fun cloneUrl(repo: String): String {
        require(validName(repo)) { "Use owner/name format." }
        return if (forgejo == null) "git@github.com:$repo.git" else "ssh://git@$host:$port/$repo.git"
    }

    fun origins(repo: String): List<String> = buildList {
        add(web(repo))
        add("${web(repo)}.git")
        add("ssh://git@$host:$port/$repo.git")
        if (port == 22) {
            add("git@$host:$repo.git")
            add("ssh://git@$host/$repo.git")
        }
        if (forgejo == null) add("git://github.com/$repo.git")
    }

    companion object {
        fun validName(value: String) = value.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) &&
            value.split('/').none { it == "." || it == ".." }
    }
}
