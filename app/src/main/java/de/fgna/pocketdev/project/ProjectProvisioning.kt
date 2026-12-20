package de.fgna.pocketdev.project

object ProjectProvisioning {
    const val EXISTS_MARKER = "POCKETDEV_PROJECT_EXISTS"
    const val MISSING_MARKER = "POCKETDEV_PROJECT_MISSING"
    const val CREATED_MARKER = "POCKETDEV_PROJECT_CREATED"

    fun checkCommand(project: ProjectConfig, hosting: RepositoryHosting = RepositoryHosting()): String {
        val path = validatedPath(project)
        val quoted = ProjectCommandBuilder.shellQuote(path)
        if (project.repositoryProvider == RepositoryProvider.FORGEJO && project.githubRepository.isNotBlank()) {
            hosting.repositoryUrl(project)
            val origins = hosting.origins(project.repositoryProvider, project.githubRepository)
                .joinToString("|", transform = ProjectCommandBuilder::shellQuote)
            return """
                if [ -d $quoted ]; then
                  origin=${'$'}(git -C $quoted remote get-url origin 2>/dev/null) || exit 21
                  case "${'$'}origin" in
                    $origins) printf '$EXISTS_MARKER\n' ;;
                    *) printf 'Configured Forgejo repository does not match the checkout origin.\n' >&2; exit 20 ;;
                  esac
                else printf '$MISSING_MARKER\n'; fi
            """.trimIndent()
        }
        return "if [ -d $quoted ]; then printf '$EXISTS_MARKER\\n'; else printf '$MISSING_MARKER\\n'; fi"
    }

    fun createCommand(project: ProjectConfig, hosting: RepositoryHosting = RepositoryHosting()): String {
        val path = validatedPath(project)
        val quotedPath = ProjectCommandBuilder.shellQuote(path)
        val parent = path.substringBeforeLast('/', missingDelimiterValue = "/").ifBlank { "/" }
        val repo = project.githubRepository.trim()
        val create = if (repo.isBlank()) {
            "mkdir -p $quotedPath"
        } else {
            require(Regex("^[^/\\s]+/[^/\\s]+$").matches(repo)) {
                "Repository must use owner/name format."
            }
            if (project.repositoryProvider == RepositoryProvider.FORGEJO) hosting.repositoryUrl(project)
            "mkdir -p ${ProjectCommandBuilder.shellQuote(parent)} && ${hosting.cloneCommand(project.repositoryProvider, repo, quotedPath)}"
        }
        return "$create && test -d $quotedPath && printf '$CREATED_MARKER %s\\n' $quotedPath"
    }

    private fun validatedPath(project: ProjectConfig): String {
        val path = project.remotePath.trim()
        require(path.startsWith("/")) { "Project path must be absolute." }
        require(path != "/") { "Project path cannot be the filesystem root." }
        return path
    }
}
