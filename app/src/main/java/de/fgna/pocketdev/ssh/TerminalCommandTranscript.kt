package de.fgna.pocketdev.ssh

/** Captures the echoed command and its output only when the shell confirms the boundaries. */
internal class TerminalCommandTranscript {
    private var prompt: TerminalScreen.Position? = null
    private var outputStart: TerminalScreen.Position? = null
    private var command: String? = null

    var lastCompleted: String? = null
        private set

    fun onActivity(activity: ShellActivity, screen: TerminalScreen) {
        when (activity) {
            ShellActivity.RUNNING -> {
                command = prompt?.let(screen::textSince)?.trimEnd()?.takeIf(String::isNotBlank)
                outputStart = screen.position()
            }
            ShellActivity.READY -> {
                command?.let { entered ->
                    val output = outputStart?.let(screen::textSince)?.trimEnd().orEmpty()
                    lastCompleted = if (output.isEmpty()) entered else "$entered\n$output"
                }
                command = null
                outputStart = null
                prompt = screen.position()
            }
            ShellActivity.UNKNOWN -> {
                prompt = null
                outputStart = null
                command = null
            }
        }
    }
}
