package de.fgna.pocketdev.ssh

/** The first server. Projects saved before there could be several belong to it. */
const val DEFAULT_SERVER_ID = "default"

data class SshProfile(
    val host: String,
    val port: Int = 22,
    val username: String,
    val hostKeySha256: String = "",
    val authMode: AuthMode = AuthMode.PASSWORD,
    val loginShell: Boolean = true,
    /** Runs typed commands and the terminal in fish. PocketDev's own scripts and the actions of a project stay in Bash. */
    val fish: Boolean = false,
    val id: String = DEFAULT_SERVER_ID,
    val name: String = "",
) {
    val account: String get() = "$username@$host" + if (port == 22) "" else ":$port"
    val label: String get() = name.ifBlank { host }
    /** Name and account, without repeating the host for a server without a name. */
    val description: String get() = if (name.isBlank()) account else "$name · $account"

    fun sameAccount(other: SshProfile) = host == other.host && port == other.port && username == other.username
}

enum class AuthMode {
    PASSWORD,
    PRIVATE_KEY,
}

enum class OutputStreamKind {
    STDOUT,
    STDERR,
}

sealed interface CommandEvent {
    data object Connecting : CommandEvent
    data object Connected : CommandEvent
    data object SudoPasswordRequired : CommandEvent
    data class SudoPasswordSubmitted(val generation: Long) : CommandEvent
    data class HostKeyTrustRequired(val fingerprint: String) : CommandEvent
    data class Output(val stream: OutputStreamKind, val text: String) : CommandEvent
    /** [confirmed] is false after a Stop if the server did not report that the command is over. */
    data class Completed(val exitCode: Int, val confirmed: Boolean = true) : CommandEvent
    /** Attached again to a command that kept running. Its latest output follows once more. */
    data object Resumed : CommandEvent
    data class ConnectionFailed(
        val message: String,
        val kind: SshFailureKind = SshFailureKind.UNREACHABLE,
        val publicKeyFingerprint: String? = null,
    ) : CommandEvent
}

data class CommandUiState(
    /** Text of the command field, which may already hold the next command. */
    val command: String = "pwd",
    /** The command that the output and exit code belong to. */
    val executedCommand: String? = null,
    val running: Boolean = false,
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    val connectionError: String? = null,
    /** A command favorite that could not be saved (device storage); the list keeps its last saved state. */
    val favoriteError: String? = null,
    val awaitingSudoPassword: Boolean = false,
    val sudoPromptGeneration: Long = 0,
    val inputPrompt: String? = null,
    val inputPromptGeneration: Long = 0,
    val codexAction: String? = null,
    val codexNeedsInput: Boolean = false,
    val startedAtMs: Long? = null,
    val lastActivityAtMs: Long? = null,
    val pendingCodexLine: String = "",
    val remoteLogPrefix: String? = null,
    val outputTail: String? = null,
    val outputTruncated: Boolean = false,
    val discardingCodexLine: Boolean = false,
) {
    val combinedOutput: String
        get() = buildString {
            if (outputTruncated) append("[Earlier output omitted; showing retained tail.]\n")
            if (outputTail != null) {
                append(outputTail)
                return@buildString
            }
            append(stdout)
            if (stderr.isNotBlank()) {
                if (isNotEmpty() && !endsWith("\n")) append('\n')
                append(stderr)
            }
        }

    val succeeded: Boolean
        get() = !running && connectionError == null && exitCode == 0
}

/** Keep Android saved-state bundles small even when many tabs have produced output. */
internal fun CommandUiState.compactOutput(): CommandUiState {
    val limit = CommandStateReducer.MAX_OUTPUT_TAIL
    val tail = outputTail ?: buildString {
        append(stdout.takeLast(limit))
        if (stderr.isNotBlank()) {
            if (isNotEmpty() && !endsWith("\n")) append('\n')
            append(stderr.takeLast(limit))
        }
    }
    val legacyTruncated = outputTail == null && stdout.length.toLong() + stderr.length > limit

    val visible = CommandStateReducer.visibleTail(tail)
    return copy(
        stdout = stdout.takeLast(2048),
        stderr = stderr.takeLast(2048),
        outputTail = visible,
        outputTruncated = outputTruncated || legacyTruncated || tail.length > visible.length,
    )
}

object CommandStateReducer {
    fun reduce(current: CommandUiState, event: CommandEvent): CommandUiState = when (event) {
        CommandEvent.Connecting -> current.copy(running = true, connectionError = null, awaitingSudoPassword = false, sudoPromptGeneration = 0, inputPrompt = null, inputPromptGeneration = 0, startedAtMs = System.currentTimeMillis(), lastActivityAtMs = null, codexAction = if (CodexProgress.enabled(current.command)) "Connecting" else null, codexNeedsInput = false, pendingCodexLine = "", discardingCodexLine = false, remoteLogPrefix = null)
        CommandEvent.Connected -> current.copy(running = true)
        CommandEvent.Resumed -> current.copy(
            running = true, stdout = "", stderr = "", outputTail = null, outputTruncated = false,
            awaitingSudoPassword = false, sudoPromptGeneration = 0, inputPrompt = null,
        )
        CommandEvent.SudoPasswordRequired -> current.copy(running = true, awaitingSudoPassword = true, sudoPromptGeneration = current.sudoPromptGeneration + 1)
        is CommandEvent.SudoPasswordSubmitted -> if (event.generation == current.sudoPromptGeneration) current.copy(awaitingSudoPassword = false) else current
        is CommandEvent.HostKeyTrustRequired -> current.copy(running = false, awaitingSudoPassword = false, inputPrompt = null)
        is CommandEvent.Output -> appendOutput(current, event)
        is CommandEvent.Completed -> complete(current, event.exitCode)
        is CommandEvent.ConnectionFailed -> current.copy(running = false, connectionError = event.message, awaitingSudoPassword = false, inputPrompt = null)
    }

    private fun complete(current: CommandUiState, exitCode: Int): CommandUiState {
        val finished = if (exitCode == 127) appendOutput(current, CommandEvent.Output(OutputStreamKind.STDERR,
            "\nPocketDev hint: command not found. Check SSH profile > Login shell and the server PATH (~/.profile, ~/.local/bin).\n")) else current
        return finished.copy(
            running = false,
            exitCode = exitCode,
            awaitingSudoPassword = false,
            inputPrompt = null,
        )
    }
    // Per-stream compatibility buffers are bounded, independently of the much smaller
    // chronological tail used for Compose, Copy and saved state.
    private const val MAX_VISIBLE_OUTPUT = 128 * 1024
    private const val MAX_GENERIC_OUTPUT = 160 * 1024
    const val MAX_OUTPUT_TAIL = 16 * 1024

    private fun tailAppend(previous: String, text: String, limit: Int): String =
        if (text.length >= limit) text.takeLast(limit)
        else previous.takeLast(limit - text.length) + text
    internal fun visibleTail(value: String): String {
        val tail = value.takeLast(MAX_OUTPUT_TAIL)
        // Bound very short lines too: thousands of blank lines are expensive to lay out.
        var lineCount = 0
        for (index in tail.lastIndex downTo 0) {
            if (tail[index] == '\n' && ++lineCount > 200) return tail.substring(index + 1)
        }
        return tail
    }

    private const val MAX_PENDING_LINE = 64 * 1024
    private fun appendOutput(current: CommandUiState, event: CommandEvent.Output): CommandUiState {
        val now = System.currentTimeMillis()
        val prefix = "POCKETDEV_JOB_LOG:"
        val text = event.text
        val isCodex = CodexProgress.enabled(current.command)
        val streamLimit = if (isCodex) MAX_VISIBLE_OUTPUT else MAX_GENERIC_OUTPUT
        val previousTail = current.outputTail ?: current.combinedOutput
        val characterTail = tailAppend(previousTail, text, MAX_OUTPUT_TAIL)
        val tail = visibleTail(characterTail)
        val updated = when (event.stream) {
            OutputStreamKind.STDOUT -> current.copy(stdout = tailAppend(current.stdout, text, streamLimit))
            OutputStreamKind.STDERR -> current.copy(stderr = tailAppend(current.stderr, text, streamLimit))
        }.copy(
            lastActivityAtMs = now,
            outputTail = tail,
            outputTruncated = current.outputTruncated || previousTail.length.toLong() + text.length > tail.length,
        )
        val previousStream = when (event.stream) {
            OutputStreamKind.STDOUT -> current.stdout
            OutputStreamKind.STDERR -> current.stderr
        }
        val prompt = if (current.running && !current.awaitingSudoPassword) InputPromptDetector.detect(when (event.stream) {
            OutputStreamKind.STDOUT -> updated.stdout
            OutputStreamKind.STDERR -> updated.stderr
        }) else null
        // A warning suffix can arrive in pieces after the password dialog opened.
        val warningContinuation = prompt == current.inputPrompt && prompt != null &&
            previousStream.takeLast(256).contains(prompt) &&
            (previousStream.takeLast(256).substringAfterLast(prompt) + text.take(128)).trimStart().startsWith("[WARNING:")
        val newPromptLine = text.indexOfAny(charArrayOf('\n', '\r')) >= 0 ||
            InputPromptDetector.detect(previousStream) != prompt
        val prompted = if (prompt != null && !warningContinuation && (prompt != current.inputPrompt || newPromptLine)) {
            updated.copy(inputPrompt = prompt, inputPromptGeneration = current.inputPromptGeneration + 1)
        } else updated
        if (event.stream != OutputStreamKind.STDOUT || !isCodex) return prompted
        var pending = current.pendingCodexLine
        var discarding = current.discardingCodexLine
        var action = updated.codexAction
        var input = updated.codexNeedsInput
        var log = updated.remoteLogPrefix
        var start = 0
        while (start < text.length) {
            val newline = text.indexOf('\n', start)
            val end = if (newline < 0) text.length else newline
            if (!discarding && pending.length + end - start <= MAX_PENDING_LINE) {
                pending += text.substring(start, end)
            } else {
                pending = ""
                discarding = true
            }
            if (newline < 0) break
            if (!discarding) {
                if (pending.startsWith(prefix)) log = pending.removePrefix(prefix).trim()
                CodexProgress.parse(pending.trim())?.let { update ->
                    action = update.action
                    input = update.needsInput
                }
            }
            pending = ""
            discarding = false
            start = end + 1
        }
        return prompted.copy(codexAction = action, codexNeedsInput = input, pendingCodexLine = pending, discardingCodexLine = discarding, remoteLogPrefix = log)
    }
}
