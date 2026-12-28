package de.fgna.pocketdev.ssh

import java.util.UUID

/** What the shell of a terminal has reported about itself. */
enum class ShellActivity {
    /** No evidence: still connecting, not connected, or a shell that does not report. */
    UNKNOWN,
    READY,
    RUNNING,
}

/**
 * Follows the foreground command of one terminal through the shell's own hooks for "before a command" and "before the
 * prompt". They print control strings that a terminal never shows. The random [token] keeps those of other sessions,
 * nested shells and arbitrary output from being taken for ours.
 *
 * It takes two steps, because only the shell itself can tell which one it is: the startup line reports its name, then the
 * matching hooks are typed into it.
 */
internal class ShellLifecycle(private val token: String = UUID.randomUUID().toString().take(8)) {
    var activity = ShellActivity.UNKNOWN
        private set
    /** Startup text stays private until the shell has read its initialization. */
    var initializing = true
        private set
    private var installing = false

    /** Reports the shell that reads this command. Understood by every login shell. */
    val report: String get() = "sh -c " + RemoteShellCommand.quote("printf \"" + mark("S;$(ps -o comm= -p \$PPID)") + "\"")

    /** The same for a shell that is known to be fish. */
    val reportFish: String get() = "printf '" + mark("S;fish") + "'"

    /**
     * Takes one control string of the terminal. [install] types the hooks into the shell and returns whether it did;
     * [reported] hides the startup line; [installed] is called once when the shell has read the hooks.
     */
    fun accept(control: String, install: (String) -> Boolean, installed: () -> Unit, reported: () -> Unit = {}): ShellActivity? {
        val prefix = "$CODE;$token;"
        if (!control.startsWith(prefix)) return null
        val event = control.removePrefix(prefix)
        return when {
            event.startsWith("S;") -> {
                if (!installing && activity == ShellActivity.UNKNOWN) {
                    reported()
                    installing = hooks(event.removePrefix("S;"))?.let(install) ?: false
                    initializing = installing
                }
                null
            }
            event == READY || event == UNSUPPORTED -> {
                initializing = false
                activity = if (event == READY) ShellActivity.READY else ShellActivity.UNKNOWN
                if (installing) {
                    installing = false
                    installed()
                }
                activity
            }
            // A shell that has never reported its prompt could not report the end of the command either.
            event == RUNNING && activity == ShellActivity.READY -> {
                activity = ShellActivity.RUNNING
                activity
            }
            else -> null
        }
    }

    /** One line for the named shell, or null if it has no usable hooks. The leading space keeps it out of most histories. */
    fun hooks(shell: String): String? = when (shell.trim().substringAfterLast('/').removePrefix("-")) {
        // PS0 exists since Bash 4.4. The process ID keeps an exported PROMPT_COMMAND from reporting for a nested Bash.
        // Appended, so that existing prompt commands still see the exit status.
        // Before 5.1, Bash does not ask by itself to have pasted text marked.
        "bash" -> " bind 'set enable-bracketed-paste on' 2>/dev/null; ((BASH_VERSINFO[0]*100+BASH_VERSINFO[1]>=404)) && { " +
            "PROMPT_COMMAND=\${PROMPT_COMMAND:+\$PROMPT_COMMAND\$'\\n'}\"[ \\\$\\\$ = \$\$ ] && printf '${mark(READY)}'\"; " +
            "PS0='${mark(RUNNING)}'\"\${PS0-}\"; } || printf '${mark(UNSUPPORTED)}'\n"
        "zsh" -> " __pd_ready(){ printf '${mark(READY)}'; }; __pd_run(){ printf '${mark(RUNNING)}'; }; " +
            "typeset -ga precmd_functions preexec_functions; precmd_functions+=(__pd_ready); preexec_functions+=(__pd_run)\n"
        // fish leaves the tabs out of a paste: 3 by its key bindings, 4 by a function that removes all control characters.
        "fish" -> " bind -M paste \\t 'commandline -i \\t' 2>/dev/null; " +
            "functions -q __fish_paste; and functions __fish_paste | string replace -a '[[:cntrl:]]' \"'[^\\t[:^cntrl:]]'\" | source; function __pd_ready --on-event fish_prompt; printf '${mark(READY)}'; end; " +
            "function __pd_run --on-event fish_preexec; printf '${mark(RUNNING)}'; end\n"
        else -> null
    }

    /** Escaped for printf and PS0. The typed text itself is therefore no control string when the terminal echoes it. */
    private fun mark(event: String) = "\\033]$CODE;$token;$event\\007"

    private companion object {
        const val CODE = "7203"
        const val READY = "R"
        const val RUNNING = "C"
        const val UNSUPPORTED = "U"
    }
}
