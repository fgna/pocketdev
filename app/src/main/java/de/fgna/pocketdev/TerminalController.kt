package de.fgna.pocketdev

import android.app.Application
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.InputPromptDetector
import de.fgna.pocketdev.ssh.PtyTerminalSession
import de.fgna.pocketdev.ssh.ShellActivity
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.TerminalScreen
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PtyTerminalState(
    val output: String = "",
    val running: Boolean = false,
    val error: String? = null,
    /** The program appears to wait for a password, token or passphrase. */
    val secretPrompt: Boolean = false,
    /** Distinguishes successive sessions, so input drafted for one never reaches the next. */
    val session: Long = 0,
    /** Whether the shell itself reported a foreground command or its prompt. [running] only means the connection. */
    val activity: ShellActivity = ShellActivity.UNKNOWN,
)

enum class TerminalKey(private val final: Char) {
    UP('A'), DOWN('B'), RIGHT('C'), LEFT('D');

    fun sequence(applicationMode: Boolean): String = (if (applicationMode) "\u001bO" else "\u001b[") + final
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
    private data class Target(val profile: SshProfile, val directory: String)
    private var target: Target? = null
    @Volatile private var viewport = 80 to 24
    private var resizeJob: Job? = null
    /** The unsent reply. Kept in memory only, and never passed on to the next session. */
    val draft = mutableStateOf("")

    fun start(profile: SshProfile, directory: String) {
        if (target != null) return
        target = Target(profile, directory)
        connect()
    }

    fun reconnect() {
        val previous = target ?: return
        if (_state.value.running) return
        // The server may have been edited since.
        val profile = SshProfileRepository(application).find(previous.profile.id)
            ?: return _state.update { it.copy(error = "This server is no longer in PocketDev.") }
        target = previous.copy(profile = profile)
        connect()
    }

    private fun connect() {
        val (profile, directory) = target ?: return
        val previous = session
        // Closing an SSH socket may block; never perform it from a Compose callback.
        cleanupScope.launch { previous.close() }
        val current = PtyTerminalSession()
        val currentScreen = TerminalScreen(viewport.first, viewport.second)
        current.watch(currentScreen)
        session = current
        screen = currentScreen
        val token = ++generation
        draft.value = ""
        _state.value = PtyTerminalState(running = true, session = token)
        scope.launch {
            try {
                val secret = withContext(Dispatchers.IO) {
                    SshProfileRepository(application).loadSecret(profile.id)
                } ?: error("No SSH credentials stored")
                if (token != generation) return@launch
                current.run(profile, secret, directory, size = { viewport }) { chunk ->
                    currentScreen.accept(chunk)
                    currentScreen.takeReplies().takeIf(String::isNotEmpty)?.let { current.reply(it) }
                    val rendered = currentScreen.renderWithScrollback()
                    val secretPrompt = InputPromptDetector.asksForSecret(currentScreen.textBeforeCursor())
                    val activity = current.activity
                    _state.update { if (it.session == token) it.copy(output = rendered, secretPrompt = secretPrompt, activity = activity) else it }
                }
                finish(token, null)
            } catch (error: Exception) {
                finish(token, error.message ?: "SSH terminal failed")
            }
        }
    }

    private fun finish(token: Long, error: String?) = _state.update {
        if (it.session != token || !it.running) it
        else it.copy(running = false, secretPrompt = false, activity = ShellActivity.UNKNOWN, error = error, output = it.output + "\n[SSH terminal closed]")
    }

    /** All SSH output-stream operations execute away from Compose's main thread. */
    fun send(text: String) = write { it.send(text) }

    /**
     * Submit a line. Enter is a carriage return, as on a real keyboard: programs in raw mode, such as
     * Claude Code, read a line feed as "insert a new line" instead of "submit".
     */
    fun sendLine(text: String, onSent: () -> Unit = {}) {
        val current = screen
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

    fun press(key: TerminalKey) = send(key.sequence(screen.applicationCursorKeys))

    fun interrupt() = send("\u0003")

    private fun write(onSent: () -> Unit = {}, block: (PtyTerminalSession) -> Boolean) {
        val current = session
        val token = generation
        scope.launch {
            val accepted = withContext(writes) { block(current) }
            if (token != generation) return@launch
            if (accepted) {
                _state.update { it.copy(error = null) }
                onSent()
            } else _state.update { it.copy(error = "Terminal input was not sent. Check the SSH connection.") }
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
                current.resize(width, height)
                currentScreen.resize(width, height)
            }
            if (token == generation && _state.value.running) {
                _state.update { it.copy(output = currentScreen.renderWithScrollback()) }
            }
        }
    }

    fun close() {
        generation++
        val closing = session
        target = null
        _state.update { it.copy(running = false, secretPrompt = false, activity = ShellActivity.UNKNOWN, session = generation) }
        cleanupScope.launch { closing.close() }
    }

    private companion object {
        const val ENTER = "\r"
        const val PASTE_GAP_MS = 60L
        const val PASTE_WAITS = 15
        const val RESIZE_SETTLE_MS = 150L
    }
}
