package de.fgna.pocketdev.ssh

/** Captures the echoed command and its output only when the shell confirms the boundaries. */
internal class TerminalCommandTranscript {
    private var prompt: TerminalScreen.Position? = null
    private var running = false
    private var command: String? = null

    var lastCompleted: String? = null
        private set

    fun onActivity(activity: ShellActivity, screen: TerminalScreen) {
        when (activity) {
            ShellActivity.RUNNING -> {
                command = prompt?.let(screen::textSince)?.trimEnd()?.takeIf(String::isNotBlank)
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
                prompt = screen.position()
            }
            ShellActivity.UNKNOWN -> {
                prompt = null
                running = false
                command = null
            }
        }
    }
}
