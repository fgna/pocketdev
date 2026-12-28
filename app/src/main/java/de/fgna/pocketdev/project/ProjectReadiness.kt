package de.fgna.pocketdev.project

enum class Capability { READY, MISSING, NO_GIT, WRONG_REPOSITORY, UNAUTHENTICATED, UNAVAILABLE }

/** Read-only prerequisites, independent of the SSH connection and of optional Nightshift setup. */
data class ProjectReadiness(
    val checkout: Capability = Capability.UNAVAILABLE,
    val gitAccess: Capability = Capability.UNAVAILABLE,
    val githubCli: Capability = Capability.UNAVAILABLE,
    val checking: Boolean = false,
) {
    companion object {
        fun command(project: ProjectConfig): String {
            require(project.provider == GitProvider.GitHub)
            val origins = RepositoryEndpoint().origins(project.githubRepository).joinToString("|", transform = ProjectCommandBuilder::shellQuote)
            val path = ProjectCommandBuilder.shellQuote(project.remotePath)
            // Reuse an existing PocketDev SSH agent without starting one or loading keys.
            return """
                if [ -S "${'$'}HOME/.cache/pocketdev/ssh-agent.sock" ]; then
                  export SSH_AUTH_SOCK="${'$'}HOME/.cache/pocketdev/ssh-agent.sock"
                fi
                export GIT_TERMINAL_PROMPT=0 GCM_INTERACTIVE=never SSH_ASKPASS_REQUIRE=never GH_PROMPT_DISABLED=1
                checkout=UNAVAILABLE
                access=UNAVAILABLE
                if ! command -v git >/dev/null 2>&1; then
                  checkout=NO_GIT
                elif [ "${'$'}(git -C $path rev-parse --is-inside-work-tree 2>/dev/null)" != true ]; then
                  checkout=MISSING
                else
                  origin=${'$'}(git -C $path config --get remote.origin.url 2>/dev/null)
                  case "${'$'}origin" in
                    $origins)
                      checkout=READY
                      ssh_command=${'$'}{GIT_SSH_COMMAND:-${'$'}(git -C $path config --get core.sshCommand 2>/dev/null)}
                      export GIT_SSH_COMMAND="${'$'}{ssh_command:-ssh} -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=10"
                      if git -C $path -c http.lowSpeedLimit=1 -c http.lowSpeedTime=10 ls-remote origin </dev/null >/dev/null 2>&1; then access=READY; fi ;;
                    *) checkout=WRONG_REPOSITORY ;;
                  esac
                fi
                cli=MISSING
                if command -v gh >/dev/null 2>&1; then
                  gh auth status --hostname github.com </dev/null >/dev/null 2>&1
                  case ${'$'}? in
                    0) cli=READY ;;
                    1) cli=UNAUTHENTICATED ;;
                    *) cli=UNAVAILABLE ;;
                  esac
                fi
                printf 'POCKETDEV_READY_CHECKOUT:%s\nPOCKETDEV_READY_ACCESS:%s\nPOCKETDEV_READY_GH:%s\n' "${'$'}checkout" "${'$'}access" "${'$'}cli"
            """.trimIndent()
        }

        fun parse(output: String): ProjectReadiness {
            fun capability(name: String): Capability = output.lineSequence()
                .firstOrNull { it.startsWith("POCKETDEV_READY_$name:") }?.substringAfter(':')
                ?.let { runCatching { Capability.valueOf(it) }.getOrNull() } ?: Capability.UNAVAILABLE
            return ProjectReadiness(capability("CHECKOUT"), capability("ACCESS"), capability("GH"))
        }
    }
}
