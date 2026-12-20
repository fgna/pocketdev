package de.fgna.pocketdev.project

object RepositoryQuickImport {
    fun command(repository: String, provider: RepositoryProvider, hosting: RepositoryHosting): String {
        if (provider == RepositoryProvider.GITHUB) return GitHubQuickImport.command(repository)
        val repo = hosting.parse(provider, repository)
        val name = repo.substringAfter('/')
        val quote = ProjectCommandBuilder::shellQuote
        val origins = hosting.origins(provider, repo).joinToString("|", transform = quote)
        val clone = hosting.cloneCommand(provider, repo, "\"\$target\"")
        return """
            target="${'$'}HOME/Projects/$name"
            if [ -e "${'$'}target" ] || [ -L "${'$'}target" ]; then
              if [ -L "${'$'}target" ] || { [ ! -d "${'$'}target/.git" ] && [ ! -f "${'$'}target/.git" ]; }; then
                printf 'POCKETDEV_IMPORT_CONFLICT\n'; exit 20
              fi
              origin=${'$'}(git -C "${'$'}target" remote get-url origin 2>/dev/null) || exit 21
              case "${'$'}origin" in
                $origins) ;;
                *) printf 'POCKETDEV_IMPORT_CONFLICT\n'; exit 20 ;;
              esac
            else
              mkdir -p "${'$'}HOME/Projects" || exit 22
              $clone || exit 23
            fi
            printf 'POCKETDEV_IMPORT_OK:%s\n' "${'$'}target"
        """.trimIndent()
    }
}
