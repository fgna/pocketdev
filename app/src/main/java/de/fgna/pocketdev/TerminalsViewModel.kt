package de.fgna.pocketdev

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.ssh.PtyTerminalSession
import de.fgna.pocketdev.ssh.SshProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The origin of a terminal. [tabId] is the workspace tab it was opened from. */
data class TerminalPlace(val tabId: String, val name: String, val profile: SshProfile, val directory: String) {
    companion object {
        fun homeOf(server: SshProfile) = TerminalPlace(serverSessionId(server.id), server.label, server, PtyTerminalSession.HOME)
    }
}

/** A server that a new terminal can connect to. [problem] says why it cannot. */
data class TerminalServer(val profile: SshProfile, val problem: String? = null)

/** The servers for a new terminal. The first one is [current]. */
internal fun PocketDevState.terminalServers(current: String): List<TerminalServer> = servers.sortedByDescending { it.id == current }.map {
    TerminalServer(it, when {
        it.hostKeySha256.isBlank() -> "Check it under Servers first"
        !connection(it.id).hasSecret -> "No sign-in data"
        else -> null
    })
}

data class OpenTerminal(val id: Int, val title: String, val place: TerminalPlace, val controller: TerminalController) {
    val preview = mutableStateOf(false)
}

data class TerminalsState(
    val open: List<OpenTerminal> = emptyList(),
    val selectedId: Int? = null,
    /** Terminals in which something happened while they were not on the screen. */
    val news: Set<Int> = emptySet(),
    val usePocketDevKeyboard: Boolean = false,
    /** Write a whole line first instead of typing straight into the program. */
    val useTextField: Boolean = false,
) {
    val selected: OpenTerminal? get() = open.firstOrNull { it.id == selectedId }
    /** Only then the server says something about a terminal. */
    val severalServers: Boolean get() = open.map { it.place.profile.id }.distinct().size > 1
    val full: Boolean get() = open.size >= MAXIMUM

    companion object {
        /** Each terminal needs a connection of its own. */
        const val MAXIMUM = 5
    }
}

/** PocketDev's own keyboard is hidden for now (#474). Then a choice made earlier does not count, as nobody could undo it. */
internal const val OFFER_TERMINAL_KEYBOARD = false

/** All open terminals. They go on while another page is shown, and survive Activity recreation. */
class TerminalsViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = application.getSharedPreferences("pocketdev-terminal", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        TerminalsState(
            usePocketDevKeyboard = OFFER_TERMINAL_KEYBOARD && preferences.getBoolean(POCKETDEV_KEYBOARD, false),
            useTextField = preferences.getBoolean(TEXT_FIELD, false),
        ),
    )
    val state = _state.asStateFlow()
    private var lastId = 0
    @Volatile private var onScreen: Int? = null

    fun setPocketDevKeyboard(enabled: Boolean) {
        preferences.edit().putBoolean(POCKETDEV_KEYBOARD, enabled).apply()
        _state.update { it.copy(usePocketDevKeyboard = enabled) }
    }

    fun setTextField(enabled: Boolean) {
        preferences.edit().putBoolean(TEXT_FIELD, enabled).apply()
        _state.update { it.copy(useTextField = enabled) }
    }

    /** Returns to the terminal of this tab, or opens one. */
    fun show(place: TerminalPlace) {
        val open = _state.value.open.filter { it.place.tabId == place.tabId }
        if (open.none { it.id == _state.value.selectedId }) open.lastOrNull()?.let { select(it.id) } ?: add(place)
    }

    /** Opens another terminal in the home directory of the selected server. */
    fun add(place: TerminalPlace? = _state.value.selected?.place, draft: String = "") {
        if (place == null || _state.value.full) return
        val names = _state.value.open.map { it.title }
        // It starts at home, so only a command prepared for a project ties it to one.
        val name = if (draft.isEmpty()) "Terminal" else place.name
        val title = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name $it" }.first { it !in names }
        val terminal = OpenTerminal(++lastId, title, place.copy(directory = PtyTerminalSession.HOME), TerminalController(getApplication(), viewModelScope))
        terminal.controller.draft.value = draft
        terminal.preview.value = draft.isNotEmpty()
        _state.update { it.copy(open = it.open + terminal, selectedId = terminal.id) }
        terminal.controller.start(place.profile)
        viewModelScope.launch {
            terminal.controller.state.map { it.output to it.running }.distinctUntilChanged().drop(1).collect {
                if (onScreen != terminal.id) _state.update { if (terminal in it.open) it.copy(news = it.news + terminal.id) else it }
            }
        }
    }

    fun select(id: Int) = _state.update { it.copy(selectedId = id) }

    /** Null while no terminal is visible. */
    fun onScreen(id: Int?) {
        onScreen = id
        if (id != null) _state.update { it.copy(news = it.news - id) }
    }

    fun close(id: Int) {
        val terminal = _state.value.open.firstOrNull { it.id == id } ?: return
        _state.update {
            val index = it.open.indexOf(terminal)
            val left = it.open - terminal
            it.copy(open = left, news = it.news - id, selectedId = if (it.selectedId == id) (left.getOrNull(index) ?: left.lastOrNull())?.id else it.selectedId)
        }
        terminal.controller.close()
    }

    override fun onCleared() {
        _state.value.open.forEach { it.controller.close() }
        super.onCleared()
    }

    private companion object {
        const val POCKETDEV_KEYBOARD = "use-pocketdev-keyboard"
        const val TEXT_FIELD = "use-text-field"
    }
}
