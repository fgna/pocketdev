package de.fgna.pocketdev.project

object GitHubQuickImport {
    fun parse(input: String) = RepositoryEndpoint().parse(input)
    fun command(repository: String) = QuickImport.command(RepositoryEndpoint(), parse(repository))
}

object QuickImport {
    const val GRADLE_MARKER = "POCKETDEV_IMPORT_GRADLE"

    fun command(endpoint: RepositoryEndpoint, repo: String): String {
        val ssh = ProjectCommandBuilder.shellQuote(endpoint.cloneUrl(repo))
        val name = repo.substringAfter('/')
        val origins = endpoint.origins(repo).joinToString("|", transform = ProjectCommandBuilder::shellQuote)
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
              git clone $ssh "${'$'}target" || exit 23
            fi
            printf 'POCKETDEV_IMPORT_OK:%s\n' "${'$'}target"
            gradle=${'$'}(cd "${'$'}target" && find . -maxdepth 4 \( -name gradlew -o -name settings.gradle -o -name settings.gradle.kts \) -not -path '*/.*/*' -not -path '*/node_modules/*' 2>/dev/null | head -n 1)
            [ -z "${'$'}gradle" ] || printf '$GRADLE_MARKER\n'
        """.trimIndent()
    }
}
