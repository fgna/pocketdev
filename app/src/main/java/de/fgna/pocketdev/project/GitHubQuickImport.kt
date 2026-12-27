package de.fgna.pocketdev.project

object GitHubQuickImport {
    fun parse(input: String) = RepositoryEndpoint().parse(input)
    fun command(repository: String) = QuickImport.command(RepositoryEndpoint(), parse(repository))
}

object QuickImport {
    const val GRADLE_MARKER = "POCKETDEV_IMPORT_GRADLE"
    private const val REPOSITORY = "POCKETDEV_IMPORT_REPOSITORY:"
    private const val NOT_FOUND = "Repository not found"

    fun command(endpoint: RepositoryEndpoint, repo: String): String {
        val ssh = ProjectCommandBuilder.shellQuote(endpoint.cloneUrl(repo))
        val name = repo.substringAfter('/')
        // Signed in with gh, the server also knows what the repository may be called instead.
        val others = if (endpoint.forgejo != null) "" else "if grep -q '$NOT_FOUND' \"@errors\" && command -v gh >/dev/null 2>&1; then " +
            "gh repo list ${ProjectCommandBuilder.shellQuote(repo.substringBefore('/'))} --limit 500 --json nameWithOwner -q '.[].nameWithOwner' </dev/null 2>/dev/null | sed 's/^/$REPOSITORY/'; fi"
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
              errors=${'$'}(mktemp) || exit 22
              if ! LC_ALL=C git clone $ssh "${'$'}target" 2>"${'$'}errors"; then
                cat "${'$'}errors" >&2
                ${others.replace('@', '$')}
                rm -f "${'$'}errors"; exit 23
              fi
              rm -f "${'$'}errors"
            fi
            printf 'POCKETDEV_IMPORT_OK:%s\n' "${'$'}target"
            gradle=${'$'}(cd "${'$'}target" && find . -maxdepth 4 \( -name gradlew -o -name settings.gradle -o -name settings.gradle.kts \) -not -path '*/.*/*' -not -path '*/node_modules/*' 2>/dev/null | head -n 1)
            [ -z "${'$'}gradle" ] || printf '$GRADLE_MARKER\n'
        """.trimIndent()
    }

    /** Why the clone of [repo] failed, from what [command] printed. */
    fun problem(provider: GitProvider, repo: String, output: String, errors: String): ImportProblem {
        fun said(text: String) = text in errors
        val reason = errors.lines().map(String::trim).firstOrNull { line -> line.isNotEmpty() && NOISE.none(line::startsWith) }.orEmpty()
        return when {
            said(NOT_FOUND) || said("Cannot find repository") -> {
                val known = output.lines().filter { it.startsWith(REPOSITORY) }.map { it.removePrefix(REPOSITORY).trim() }.filter(RepositoryEndpoint::validName)
                if (known.any { it.equals(repo, ignoreCase = true) }) ImportProblem("$repo exists, but the SSH key of this server has no access to it.", showKey = true)
                else similar(repo, known).let {
                    ImportProblem("$provider has no repository $repo, or the key of this server has no access to it." + if (it.isEmpty()) " Check the name." else " Did you mean:", it, showKey = it.isEmpty() && provider == GitProvider.GitHub)
                }
            }
            said("Permission denied (") || said("Host key verification failed") || said("REMOTE HOST IDENTIFICATION HAS CHANGED") ->
                if (provider == GitProvider.GitHub) ImportProblem("This server could not sign in to GitHub.", showKey = true, retry = true)
                else ImportProblem("This server could not sign in to $provider. " + if (said("Permission denied (")) "Unlock its Git key, or add the key to your account there."
                    else "Check the host key in ~/.ssh/known_hosts on the server.")
            listOf("Could not resolve hostname", "Connection timed out", "Connection refused", "Network is unreachable", "No route to host").any(::said) ->
                ImportProblem("This server could not reach $provider: $reason")
            else -> ImportProblem("Git clone failed: " + reason.ifEmpty { "Git gave no reason." })
        }
    }

    private val NOISE = listOf("Cloning into", "Warning: Permanently added", "fatal: Could not read from remote repository", "Please make sure you have", "and the repository exists")

    /** At most three names that a typing error or a mixed-up word may have missed, the closest first. */
    private fun similar(repo: String, known: List<String>): List<String> {
        val wanted = repo.lowercase()
        return known.map { it to distance(wanted, it.lowercase()) }.filter { it.second <= maxOf(2, repo.substringAfter('/').length / 3) }
            .sortedBy { it.second }.take(3).map { it.first }
    }

    /** How many letters have to be changed, added or removed. */
    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for (j in b.indices) next[j + 1] = minOf(row[j] + (if (a[i] == b[j]) 0 else 1), row[j + 1] + 1, next[j] + 1)
            row = next
        }
        return row[b.length]
    }
}

/** What to tell when a repository was not added, and what may solve it. */
data class ImportProblem(
    val message: String,
    /** Repositories that may be meant. */
    val suggestions: List<String> = emptyList(),
    /** The access of the server to GitHub is worth a look. */
    val showKey: Boolean = false,
    /** Try again as soon as the server can sign in. */
    val retry: Boolean = false,
)
