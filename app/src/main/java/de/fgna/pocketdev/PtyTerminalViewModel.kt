package de.fgna.pocketdev

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.InputPromptDetector
import de.fgna.pocketdev.ssh.PtyTerminalSession
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.TerminalScreen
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
)

enum class TerminalKey(private val final: Char) {
    UP('A'), DOWN('B'), RIGHT('C'), LEFT('D');

    fun sequence(applicationMode: Boolean): String = (if (applicationMode) "\u001bO" else "\u001b[") + final
}

/** Retains a tab's live PTY and screen through Android Activity recreation. */
@OptIn(ExperimentalCoroutinesApi::class)
class PtyTerminalViewModel(application: Application) : AndroidViewModel(application) {
    // Cleanup must outlive viewModelScope cancellation during Activity teardown.
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // One writer at a time, in the order of the taps. Independent IO coroutines could swap keystrokes.
    private val writes = Dispatchers.IO.limitedParallelism(1)
    private var session = PtyTerminalSession()
    private var screen = TerminalScreen()
    @Volatile private var generation = 0L
    private val _state = MutableStateFlow(PtyTerminalState())
    val state = _state.asStateFlow()
    private data class Target(val profile: SshProfile, val directory: String, val startCommand: String?)
    private var target: Target? = null
    @Volatile private var viewport = 80 to 24
    private var resizeJob: Job? = null

    fun start(profile: SshProfile, directory: String, startCommand: String? = null) {
        // The login shell setting does not affect a terminal; everything else identifies the connection.
        val requested = Target(profile.copy(loginShell = true, name = ""), directory, startCommand)
        if (target == requested) return
        target = requested
        connect()
    }

    fun reconnect() {
        if (!_state.value.running) connect()
    }

    private fun connect() {
        val (profile, directory, startCommand) = target ?: return
        val previous = session
        // Closing an SSH socket may block; never perform it from a Compose callback.
        cleanupScope.launch { previous.close() }
        val current = PtyTerminalSession()
        val currentScreen = TerminalScreen(viewport.first, viewport.second)
        session = current
        screen = currentScreen
        val token = ++generation
        _state.value = PtyTerminalState(running = true, session = token)
        viewModelScope.launch {
            try {
                val secret = withContext(Dispatchers.IO) {
                    SshProfileRepository(getApplication()).loadSecret(profile.id)
                } ?: error("No SSH credentials stored")
                if (token != generation) return@launch
                current.run(profile, secret, directory, size = { viewport }, startCommand = startCommand) { chunk ->
                    currentScreen.accept(chunk)
                    currentScreen.takeReplies().takeIf(String::isNotEmpty)?.let { current.send(it) }
                    val rendered = currentScreen.renderWithScrollback()
                    val secretPrompt = InputPromptDetector.asksForSecret(currentScreen.textBeforeCursor())
                    _state.update { if (it.session == token) it.copy(output = rendered, secretPrompt = secretPrompt) else it }
                }
                finish(token, null)
            } catch (error: Exception) {
                finish(token, error.message ?: "SSH terminal failed")
            }
        }
    }

    private fun finish(token: Long, error: String?) = _state.update {
        if (it.session != token || !it.running) it
        else it.copy(running = false, secretPrompt = false, error = error, output = it.output + "\n[SSH terminal closed]")
    }

    /** All SSH output-stream operations execute away from Compose's main thread. */
    fun send(text: String) = write { it.send(text) }

    /**
     * Submit a line. Enter is a carriage return, as on a real keyboard: programs in raw mode, such as
     * Claude Code, read a line feed as "insert a new line" instead of "submit".
     */
    fun sendLine(text: String, onSent: () -> Unit = {}) = write(onSent) {
        if (text.isEmpty()) it.send(ENTER)
        // Full-screen programs treat text and Enter arriving together as a paste and do not submit it.
        else it.send(text) && run { Thread.sleep(PASTE_GAP_MS); it.send(ENTER) }
    }

    fun press(key: TerminalKey) = send(key.sequence(screen.applicationCursorKeys))

    fun interrupt() = send("\u0003")

    private fun write(onSent: () -> Unit = {}, block: (PtyTerminalSession) -> Boolean) {
        val current = session
        val token = generation
        viewModelScope.launch {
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
        resizeJob = viewModelScope.launch {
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
        _state.update { it.copy(running = false, secretPrompt = false, session = generation) }
        cleanupScope.launch { closing.close() }
    }

    override fun onCleared() {
        // viewModelScope is cancelled at the end of onCleared; cleanup needs
        // its own short-lived IO coroutine so it cannot block the UI thread.
        val closing = session
        cleanupScope.launch { closing.close() }
        super.onCleared()
    }

    private companion object {
        const val ENTER = "\r"
        const val PASTE_GAP_MS = 60L
        const val RESIZE_SETTLE_MS = 150L
    }
}
