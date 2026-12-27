package de.fgna.pocketdev.ssh

import de.fgna.pocketdev.project.ProjectCommandBuilder

/** Build the remote command while preserving original text and sudo stdin handling. */
internal object RemoteShellCommand {
    private const val POSIX = "exec sh -c "

    fun build(command: String, loginShell: Boolean, interactiveSudo: Boolean, fish: Boolean = false): String {
        // Brings its own shell along.
        if (!loginShell && command.startsWith(POSIX)) return command
        val script = if (interactiveSudo) SshjCommandExecutor.interactiveSudoPrelude() + "\n" + command else command
        // Without a login shell the account's own one reads the script. It may be fish, which does not know this syntax.
        if (!loginShell) return if (fish) "exec bash -c " + quote(script) else script
        // Quoted for the SSH server's shell before Bash parses the script.
        return "bash -lc " + quote(script)
    }

    /** Runs a script of PocketDev itself in sh, whatever the login shell of the account is. */
    fun posix(script: String, vararg arguments: String): String =
        POSIX + (listOf(script) + arguments).joinToString(" ", transform = ::quote)

    /** Quotes for sh, Bash, zsh and fish. Only fish gives a backslash a meaning between single quotes, so it stays outside of them. */
    fun quote(value: String): String = "'" + value.replace(Regex("""['\\\\]""")) { "'\\${it.value}'" } + "'"

    /**
     * Runs a typed command in fish, started from a Bash script with the sudo prelude. Like the Bash variant it reports the
     * folder in which the command ended after [marker].
     */
    fun fish(command: String, marker: String, loginShell: Boolean): String {
        val setup = """
            function sudo
              command sudo -S -p '${SudoPromptParser.MARKER}' -v <&3; or return
              command sudo -n ${'$'}argv
            end
            function __pocketdev_exit --on-event fish_exit
              printf '\n$marker%s\n' "${'$'}PWD"
            end
        """.trimIndent()
        return "command -v fish >/dev/null || { echo '$FISH_MISSING' >&2; exit 127; }\n" +
            "exec fish ${if (loginShell) "-l " else ""}-C ${ProjectCommandBuilder.shellQuote(setup)} -c ${ProjectCommandBuilder.shellQuote(command)}"
    }

    const val FISH_MISSING = "fish is not installed on this server. Install it, or choose Bash under More → Servers."
}
