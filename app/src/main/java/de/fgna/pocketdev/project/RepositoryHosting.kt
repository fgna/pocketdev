package de.fgna.pocketdev.project

import java.net.URI

enum class RepositoryProvider(val label: String) {
    GITHUB("GitHub"), FORGEJO("Forgejo")
}

data class RepositoryHosting(
    val forgejoUrl: String = "",
    val forgejoSshHost: String = "",
    val forgejoSshPort: Int = 22,
    val allowHttp: Boolean = false,
    val defaultProvider: RepositoryProvider = RepositoryProvider.GITHUB,
    val cloneOverWeb: Boolean = false,
    val forgejoCaPath: String = "",
) {
    val forgejoConfigured: Boolean
        get() = forgejoUrl.isNotBlank() && runCatching { forgejoBase() }.isSuccess

    val newProjectProvider: RepositoryProvider
        get() = if (forgejoConfigured) defaultProvider else RepositoryProvider.GITHUB

    fun forgejoBase(): String {
        val uri = runCatching { URI(forgejoUrl.trim().trimEnd('/')) }.getOrNull()
        require(uri != null && uri.host != null && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.port in -1..65535 && uri.port != 0 &&
            (uri.scheme == "https" || (uri.scheme == "http" && allowHttp)) &&
            uri.rawPath.orEmpty().matches(Regex("(/[A-Za-z0-9._~-]+)*")) &&
            uri.path.orEmpty().split('/').none { it == "." || it == ".." }) {
            "Enter a valid Forgejo URL (HTTP requires explicit permission)."
        }
        require(forgejoSshPort in 1..65535) { "Invalid Forgejo SSH port." }
        require(sshHost(uri).matches(Regex("[A-Za-z0-9.-]+|\\[[0-9A-Fa-f:]+\\]"))) { "Invalid Forgejo SSH host." }
        require(forgejoCaPath.isBlank() || (uri.scheme == "https" && forgejoCaPath.startsWith("/") &&
            forgejoCaPath.none { it.isISOControl() })) { "Use an absolute CA certificate path on the development server (HTTPS only)." }
        return uri.toASCIIString()
    }

    private fun sshHost(uri: URI): String = forgejoSshHost.trim().ifBlank { uri.host }

    fun base(provider: RepositoryProvider): String = when (provider) {
        RepositoryProvider.GITHUB -> "https://github.com"
        RepositoryProvider.FORGEJO -> forgejoBase()
    }

    fun parse(provider: RepositoryProvider, input: String): String {
        val value = input.trim().trimEnd('/')
        val repo = value.removePrefix(base(provider) + "/").removeSuffix(".git")
        require(validRepository(repo)) { "Enter owner/name or the configured ${provider.label} repository URL." }
        return repo
    }

    fun repositoryUrl(project: ProjectConfig): String {
        require(validRepository(project.githubRepository)) { "Configure a repository as owner/name first." }
        val url = base(project.repositoryProvider)
        require(project.repositoryProvider != RepositoryProvider.FORGEJO || project.forgejoInstance == url) {
            "Forgejo instance changed or is not configured. Review the project settings."
        }
        return "$url/${project.githubRepository}"
    }

    fun issueUrl(project: ProjectConfig): String = repositoryUrl(project) + "/issues/new"

    fun cloneUrl(provider: RepositoryProvider, repository: String): String {
        val repo = parse(provider, repository)
        if (provider == RepositoryProvider.GITHUB) return "git@github.com:$repo.git"
        if (cloneOverWeb) return "${forgejoBase()}/$repo.git"
        val uri = URI(forgejoBase())
        val host = sshHost(uri)
        return "ssh://git@$host:$forgejoSshPort/$repo.git"
    }

    fun origins(provider: RepositoryProvider, repository: String): List<String> {
        val repo = parse(provider, repository)
        val web = "${base(provider)}/$repo"
        if (provider == RepositoryProvider.GITHUB) return listOf(
            cloneUrl(provider, repo), web, "$web.git", "git://github.com/$repo.git", "ssh://git@github.com/$repo.git",
        )
        val host = sshHost(URI(forgejoBase()))
        return listOf("ssh://git@$host:$forgejoSshPort/$repo.git", web, "$web.git") +
            if (forgejoSshPort == 22) listOf("git@$host:$repo.git", "ssh://git@$host/$repo.git") else emptyList()
    }

    fun usesSsh(provider: RepositoryProvider): Boolean = provider == RepositoryProvider.GITHUB || !cloneOverWeb

    // URL-scoped Git configuration is applied on the development host and never changes
    // GitHub or system TLS settings. Git still verifies the hostname and the supplied CA.
    private fun webGitOptions(): List<String> {
        val base = forgejoBase()
        val prefix = "http.$base/."
        return listOf(prefix + "followRedirects=false") +
            if (base.startsWith("https://")) listOf(prefix + "sslVerify=true") +
                listOfNotNull(forgejoCaPath.takeIf { it.isNotBlank() }?.let { prefix + "sslCAInfo=" + it })
            else emptyList()
    }

    fun cloneCommand(provider: RepositoryProvider, repo: String, quotedTarget: String): String {
        val quote = ProjectCommandBuilder::shellQuote
        val url = cloneUrl(provider, repo)
        val options = if (provider == RepositoryProvider.FORGEJO && cloneOverWeb) webGitOptions() else emptyList()
        val flags = options.joinToString("") { " -c ${quote(it)}" }
        return "git$flags clone ${quote(url)} $quotedTarget"
    }

    fun commandEnvironment(project: ProjectConfig, command: String): String {
        if (project.repositoryProvider != RepositoryProvider.FORGEJO) return command
        require(project.forgejoInstance == forgejoBase()) { "Review Forgejo project settings." }
        val options = webGitOptions()
        val quote = ProjectCommandBuilder::shellQuote
        val config = options.mapIndexed { i, option ->
            "export GIT_CONFIG_KEY_$i=${quote(option.substringBefore('='))} GIT_CONFIG_VALUE_$i=${quote(option.substringAfter('='))}"
        }.joinToString("\n")
        return "export GIT_CONFIG_COUNT=${options.size}\n$config\n$command"
    }

    fun validate() {
        if (forgejoUrl.isNotBlank()) forgejoBase()
        require(defaultProvider != RepositoryProvider.FORGEJO || forgejoConfigured) { "Configure Forgejo before selecting it as default." }
    }

    companion object {
        fun validRepository(repo: String): Boolean =
            repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) &&
                repo.split('/').none { it == "." || it == ".." }
    }
}
