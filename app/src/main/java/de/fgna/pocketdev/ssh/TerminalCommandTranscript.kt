package de.fgna.pocketdev.ssh

/** Captures the echoed command and its output only when the shell confirms the boundaries. */
internal class TerminalCommandTranscript(username: String = "") {
    // Match account prompts such as user@host:~$ and fish's user@host ~/work> at the start of the echo.
    private val accountPrompt = username.takeIf(String::isNotBlank)?.let {
        Regex("""\A${Regex.escape(it)}@[^\s>$#%]*?(?: [^\s>$#%]+)?[:>$#%][ \t]""")
    }
    private var running = false
    private var command: String? = null

    var lastCompleted: String? = null
        private set

    fun onActivity(activity: ShellActivity, screen: TerminalScreen) {
        when (activity) {
            ShellActivity.RUNNING -> {
                screen.removeRedrawnCommand()
                command = screen.echoedCommand()?.let { echoed ->
                    accountPrompt?.find(echoed)?.let { echoed.substring(it.range.last + 1) } ?: echoed
                }?.trimEnd()?.takeIf(String::isNotBlank)
                screen.commandStarted()
                running = true
            }
            ShellActivity.READY -> {
                if (running) screen.commandFinished()
                command?.let { entered ->
                    val output = screen.copyableOutput(activity).trimEnd('\n')
                    lastCompleted = if (output.isEmpty()) entered else "$entered\n$output"
                }
                command = null
                running = false
                screen.markPrompt()
            }
            ShellActivity.UNKNOWN -> {
                running = false
                command = null
            }
        }
    }
}
