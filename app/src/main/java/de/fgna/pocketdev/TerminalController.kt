package de.fgna.pocketdev

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.InputPromptDetector
import de.fgna.pocketdev.ssh.PtyTerminalSession
import de.fgna.pocketdev.ssh.ShellActivity
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.TerminalDisplay
import de.fgna.pocketdev.ssh.TerminalScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PtyTerminalState(
    val output: String = "",
    /** Retained output between this shell's latest command markers; independent of the visible viewport. */
    val copyableOutput: String = "",
    val running: Boolean = false,
    val error: String? = null,
    /** The program appears to wait for a password, token or passphrase. */
    val secretPrompt: Boolean = false,
    /** The shell shows its prompt, or the program seems to take a whole line. */
    val takesLine: Boolean = true,
    /** Distinguishes successive sessions. */
    val session: Long = 0,
    /** Whether the shell itself reported a foreground command or its prompt. [running] only means the connection. */
    val activity: ShellActivity = ShellActivity.UNKNOWN,
    /** Text, colors and cursor of the live screen; null while there is none. */
    val display: TerminalDisplay? = null,
    val lastCommandAndOutput: String? = null,
) {
    internal fun acceptsOutput(token: Long) = running && session == token

    internal fun recentLines(count: Int): String =
        output.removeSuffix(TERMINAL_CLOSED).lines().takeLast(count).joinToString("\n")
}

private const val TERMINAL_CLOSED = "\n[SSH terminal closed]"

enum class TerminalKey(private val final: Char) {
    UP('A'), DOWN('B'), RIGHT('C'), LEFT('D');

    fun sequence(applicationMode: Boolean, modifier: Int = 1): String =
        if (modifier != 1) "\u001b[1;$modifier$final" else (if (applicationMode) "\u001bO" else "\u001b[") + final
}

/** One terminal: its live PTY and screen, and what is typed into it. */
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalController(private val application: Application, private val scope: CoroutineScope) {
    // Cleanup must outlive the cancellation of [scope] during Activity teardown.
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // One writer at a time, in the order of the taps. Independent IO coroutines could swap keystrokes.
    private val writes = Dispatchers.IO.limitedParallelism(1)
    private var session = PtyTerminalSession()
    private var screen = TerminalScreen()
    @Volatile private var generation = 0L
    private val _state = MutableStateFlow(PtyTerminalState())
    val state = _state.asStateFlow()
    /** The unsent reply. Kept in memory only. It waits for a new connection, but is never sent by itself. */
    val draft = mutableStateOf("")
    /** The user said that nothing secret is asked for. Holds until the line is sent. */
    @Volatile private var noSecret = false
    private var target: SshProfile? = null
    @Volatile private var viewport = 80 to 24
    private var resizeJob: Job? = null

    fun start(profile: SshProfile) {
        if (target != null) return
        target = profile
        connect()
    }

    fun reconnect() {
        val previous = target ?: return
        if (_state.value.running) return
        // The server may have been edited since.
        val profile = SshProfileRepository(application).find(previous.id)
            ?: return _state.update { it.copy(error = "This server is no longer in PocketDev.") }
        target = profile
        connect()
    }

    private fun connect() {
        val profile = target ?: return
        val previous = session
        // Closing an SSH socket may block; never perform it from a Compose callback.
        cleanupScope.launch { previous.close() }
        val current = PtyTerminalSession(profile.username)
        val currentScreen = TerminalScreen(viewport.first, viewport.second)
        // A new shell knows nothing of the lost one, but what that one said stays readable above it.
        val earlier = _state.value.output
        if (earlier.isNotEmpty()) currentScreen.consume(earlier.replace("\n", "\r\n") + "\r\n\r\n")
        current.watch(currentScreen)
        session = current
        screen = currentScreen
        val token = ++generation
        noSecret = false
        _state.value = PtyTerminalState(
            output = earlier, copyableOutput = earlier, running = true, session = token, lastCommandAndOutput = _state.value.lastCommandAndOutput,
        )
        fun show() {
            val display = currentScreen.display()
            val line = currentScreen.textBeforeCursor()
            val asked = InputPromptDetector.asksForSecret(line)
            val activity = current.activity
            _state.update {
                // At the shell's own prompt the question can only be part of what is being typed.
                if (it.acceptsOutput(token)) it.copy(
                    output = display.text.trimEnd(), display = display, activity = activity,
                    copyableOutput = currentScreen.copyableOutput(activity),
                    lastCommandAndOutput = current.lastCommandAndOutput ?: it.lastCommandAndOutput,
                    secretPrompt = asked && !noSecret && activity != ShellActivity.READY,
                    // Programs that ask for marked pastes edit lines themselves, such as Claude Code or a shell in tmux.
                    takesLine = activity != ShellActivity.RUNNING || currentScreen.bracketedPaste || InputPromptDetector.asksForLine(line),
                ) else it
            }
        }
        scope.launch {
            // Shows a drawing that the program does not finish. The lock keeps the order between the two threads.
            var overdue: Job? = null
            fun showUnfinished() = synchronized(currentScreen) {
                if (currentScreen.updating) {
                    currentScreen.endUpdate()
                    if (!current.initializing) show()
                }
            }
            try {
                val secret = withContext(Dispatchers.IO) {
                    SshProfileRepository(application).loadSecret(profile.id)
                } ?: error("No SSH credentials stored")
                if (token != generation) return@launch
                current.run(profile, secret, size = { viewport }) { chunk ->
                    synchronized(currentScreen) {
                        currentScreen.consume(chunk) {
                            // The next drawing gets its own time.
                            overdue?.cancel()
                            overdue = null
                            if (!current.initializing) show()
                        }
                    }
                    currentScreen.takeReplies().takeIf(String::isNotEmpty)?.let { current.reply(it) }
                    synchronized(currentScreen) {
                        if (!currentScreen.updating) {
                            overdue?.cancel()
                            overdue = null
                            if (!current.initializing) show()
                        } else if (overdue?.isActive != true) overdue = scope.launch(Dispatchers.Default) {
                            delay(UPDATE_LIMIT_MS)
                            // It may have been cancelled while it waited for the lock.
                            synchronized(currentScreen) { if (isActive) showUnfinished() }
                        }
                    }
                }
                showUnfinished()
                if (current.initializing) {
                    // A failed startup has no shell report, but its diagnostic still belongs on screen.
                    val output = currentScreen.display().text.trimEnd()
                    _state.update { if (it.acceptsOutput(token)) it.copy(output = output, copyableOutput = output) else it }
                }
                finish(token, null)
            } catch (error: Exception) {
                showUnfinished()
                finish(token, if (_state.value.display != null) LOST else error.message ?: "SSH terminal failed")
            }
        }
    }

    private fun finish(token: Long, error: String?) = _state.update {
        if (it.session != token || !it.running) it
        else it.copy(running = false, secretPrompt = false, display = null, activity = ShellActivity.UNKNOWN, error = error, output = it.output.removeSuffix(TERMINAL_CLOSED) + TERMINAL_CLOSED)
    }

    /** All SSH output-stream operations execute away from Compose's main thread. */
    fun send(text: String) = write { it.send(text) }

    fun press(key: TerminalKey, modifier: Int = 1) = send(key.sequence(screen.applicationCursorKeys, modifier))

    /** Keys typed straight into the program. They never answer a question for a secret that has just appeared. */
    fun sendLive(text: String) {
        if (text.any { it == '\r' || it == '\u0003' }) noSecret = false
        write(live = true) { it.send(text) }
    }

    fun pressLive(key: TerminalKey, modifier: Int = 1) = sendLive(key.sequence(screen.applicationCursorKeys, modifier))

    /** Text from the keyboard or the clipboard. Its line breaks are the Enter key unless the program takes pastes. */
    fun typeLive(text: String) {
        val current = screen
        write(live = true) { it.send(typed(text, current).replace("\r\n", "\r").replace('\n', '\r')) }
    }

    fun continueTyping() {
        noSecret = true
        _state.update { it.copy(secretPrompt = false) }
    }

    /**
     * Submit a line. Enter is a carriage return, as on a real keyboard: programs in raw mode, such as
     * Claude Code, read a line feed as "insert a new line" instead of "submit".
     */
    fun sendLine(text: String, onSent: () -> Unit = {}) {
        val current = screen
        noSecret = false
        write(onSent) {
            if (text.isEmpty()) it.send(ENTER)
            // Full-screen programs treat text and Enter arriving together as a paste and do not submit it.
            else it.send(typed(text, current)) && run { Thread.sleep(PASTE_GAP_MS); it.send(ENTER) }
        }
    }

    /** A shell reports its prompt a moment before it asks for marked pastes. A paste in between would lose its tabs. */
    private fun typed(text: String, screen: TerminalScreen): String {
        var waits = PASTE_WAITS
        while (screen.needsMarking(text) && !screen.bracketedPaste && _state.value.activity == ShellActivity.READY && waits-- > 0) Thread.sleep(PASTE_GAP_MS)
        return screen.typed(text)
    }

    fun interrupt() = send("\u0003")

    private fun write(onSent: () -> Unit = {}, live: Boolean = false, block: (PtyTerminalSession) -> Boolean) {
        val current = session
        val token = generation
        scope.launch {
            val accepted = withContext(writes) {
                val status = _state.value
                if (live && (token != generation || !status.running || status.secretPrompt || status.display == null)) null
                else block(current)
            }
            if (token != generation || accepted == null) return@launch
            if (accepted) {
                _state.update { it.copy(error = null) }
                onSent()
            } else if (_state.value.display == null) _state.update { it.copy(error = "Not sent, the terminal is still connecting.") }
            else {
                // Android can miss that a connection was lost while the phone was idle. This is the first sign of it.
                finish(token, LOST)
                cleanupScope.launch { current.close() }
            }
        }
    }

    /** Called by the measured viewport, including after rotation and while the keyboard animates. */
    fun resizeToViewport(columns: Int, rows: Int) {
        val size = columns.coerceIn(20, 160) to rows.coerceIn(5, 100)
        if (viewport == size) return
        viewport = size
        resizeJob?.cancel()
        resizeJob = scope.launch {
            delay(RESIZE_SETTLE_MS)
            val current = session
            val currentScreen = screen
            val token = generation
            withContext(writes) {
                val (width, height) = viewport
                // Still connecting: the PTY is allocated with the latest viewport.
                currentScreen.resize(width, height)
                current.resize(width, height)
            }
            if (token == generation && _state.value.running && !currentScreen.updating) {
                val display = currentScreen.display()
                val copyable = currentScreen.copyableOutput(current.activity)
                _state.update { if (it.display == null) it else it.copy(output = display.text.trimEnd(), display = display, copyableOutput = copyable) }
            }
        }
    }

    fun close() {
        generation++
        val closing = session
        target = null
        _state.update { it.copy(running = false, secretPrompt = false, display = null, activity = ShellActivity.UNKNOWN, session = generation) }
        cleanupScope.launch { closing.close() }
    }

    private companion object {
        const val ENTER = "\r"
        const val LOST = "The SSH connection was lost, and this shell with it. Reconnect opens a new one in the same folder."
        const val PASTE_GAP_MS = 60L
        const val PASTE_WAITS = 15
        const val RESIZE_SETTLE_MS = 150L
        const val UPDATE_LIMIT_MS = 1_000L
    }
}
