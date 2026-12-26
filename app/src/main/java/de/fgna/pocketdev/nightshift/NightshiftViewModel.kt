package de.fgna.pocketdev.nightshift

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.GitSshAgent
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class NightshiftState(
    /** Shows the main page. Chosen in the settings. */
    val enabled: Boolean = false,
    /** Null means the first server. */
    val serverId: String? = null,
    val board: NightshiftBoard? = null,
    val loading: Boolean = false,
    /** An action was sent and is not answered yet. */
    val acting: Boolean = false,
    val updating: Boolean = false,
    /** What the last update printed, if it did not lead to a current version. */
    val updateLog: String? = null,
    val message: String? = null,
    val error: String? = null,
)

/** Follows and controls Nightshift on one server. The run itself belongs to the server and does not need PocketDev. */
class NightshiftViewModel(application: Application) : AndroidViewModel(application) {
    private val servers = SshProfileRepository(application)
    private val executor = SshjCommandExecutor()
    private val prefs = application.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE)
    /** Answers for a server that is no longer chosen are dropped. */
    private var generation = 0
    private var actions = 0
    /** Requests for the board, and the latest one whose answer is shown. */
    private var requests = 0
    private var answered = 0

    private val _state = MutableStateFlow(NightshiftState(prefs.getBoolean(KEY_ENABLED, false), prefs.getString(KEY_SERVER, null)))
    val state = _state.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        _state.update { it.copy(enabled = enabled) }
    }

    fun setServer(serverId: String) {
        prefs.edit().putString(KEY_SERVER, serverId).apply()
        generation++
        _state.update { NightshiftState(it.enabled, serverId) }
    }

    fun refresh(fresh: Boolean = false) {
        if (_state.value.loading || _state.value.acting) return
        val asked = generation
        _state.update { it.copy(loading = true) }
        viewModelScope.launch { load(asked, fresh) }
    }

    private suspend fun load(asked: Int, fresh: Boolean) {
        val before = actions
        val request = ++requests
        val result = attempt {
            val output = run(NightshiftScripts.load(fresh))
            NightshiftBoard.parse(NightshiftScripts.parse(output), NightshiftScripts.log(output))
        }
        if (asked != generation) return
        // Answers can overtake each other. An older one never replaces a newer one.
        val board = result.getOrNull()?.takeIf { request > answered }?.also { answered = request }
        // An action may have started and even ended meanwhile. What it reported is newer than this answer.
        val newest = actions == before
        _state.update {
            it.copy(
                loading = false, message = it.message.takeUnless { text -> newest && text == STARTING && board?.active == false }, board = board ?: it.board,
                error = if (newest) result.exceptionOrNull()?.message else it.error,
            )
        }
    }

    fun start(start: Boolean) = act("/api/run", JSONObject().put("start", start), if (start) STARTING else "Stopping. Unfinished work is saved first.", waitMs = 2_500)

    fun setNightly(at: String) = act("/api/nightly", JSONObject().put("at", at), if (at.isEmpty()) "The nightly start is off." else "A run starts every night at $at.")

    fun setSpare(on: Boolean) =
        act("/api/spare", JSONObject().put("on", on), if (on) "Runs start by themselves before capacity expires." else "Runs no longer start before capacity expires.")

    fun choose(implementer: String, reviewer: String) =
        act("/api/roles", JSONObject().put("implementer", implementer).put("reviewer", reviewer), "Saved. It applies from the next item.")

    fun setModels(models: AgentModels) = act(
        "/api/models", JSONObject().put("agent", models.agent.id).put("model", models.model).put("review_model", models.review)
            .apply { models.byEffort?.let { put("models", JSONObject(it)) } },
        "Saved. It applies from the next run.",
    )

    fun queue(item: BoardItem, queued: Boolean, first: Boolean = false, answer: String = "") = act(
        "/api/queue", item.json().put("queued", queued).put("next", first).put("answer", answer),
        if (queued) "#${item.number} is queued." else "#${item.number} is no longer queued.",
    )

    /** One after the other. What cannot be queued is named, and the others stay queued. */
    fun queueAll(items: List<BoardItem>) {
        val asked = generation
        act(if (items.size == 1) "1 issue is queued." else "${items.size} issues are queued.") {
            val failed = items.mapNotNull { item ->
                val result = attempt { NightshiftScripts.parse(run(NightshiftScripts.post("/api/queue", item.json().put("queued", true).put("next", false).put("answer", "")))) }
                result.exceptionOrNull()?.let { "${item.repository.substringAfter('/')} #${item.number}: ${it.message}" }
            }
            if (failed.isNotEmpty()) {
                load(asked, fresh = false)
                error("${items.size - failed.size} of ${items.size} are queued.\n" + failed.joinToString("\n"))
            }
        }
    }

    fun merge(item: BoardItem) = act("/api/merge", item.json(), "#${item.number} is merged.")

    fun addRepository(name: String) = act("$name is added.") { changeRepository(name, add = true) }

    fun removeRepository(name: String) = act("$name is removed.") { changeRepository(name, add = false) }

    /** Brings the installed version up to date. Afterwards the board shows what it can do. */
    fun update() {
        if (_state.value.acting) return
        _state.update { it.copy(updating = true, updateLog = null) }
        act("Nightshift is up to date.") {
            try {
                val output = run(GitSshAgent.wrap(NightshiftScripts.update()))
                // The setup also reports problems of the configuration. Whether the update worked is up to the board.
                val board = NightshiftBoard.parse(NightshiftScripts.parse(run(NightshiftScripts.load(false))), "")
                if (board.lacks != null) {
                    _state.update { it.copy(updateLog = output.trim().lines().takeLast(LOG_LINES).joinToString("\n")) }
                    error("The update did not lead to a current version.")
                }
            } finally {
                _state.update { it.copy(updating = false) }
            }
        }
    }

    private suspend fun changeRepository(name: String, add: Boolean) {
        try {
            run(NightshiftScripts.repository(name, add))
        } catch (error: IllegalStateException) {
            val reason = error.message.orEmpty().removePrefix("nightshift: ")
            throw IllegalStateException(if ("invalid choice" in reason) "This needs a newer Nightshift." else reason)
        }
    }

    private fun BoardItem.json() = JSONObject().put("repo", repository).put("number", number)

    /** Sent once and never repeated by itself, because an answer becomes a comment on GitHub. */
    private fun act(path: String, body: JSONObject, done: String, waitMs: Long = 0) =
        act(done, waitMs) { NightshiftScripts.parse(run(NightshiftScripts.post(path, body))) }

    private fun act(done: String, waitMs: Long = 0, work: suspend () -> Unit) {
        if (_state.value.acting) return
        val asked = generation
        actions++
        _state.update { it.copy(acting = true, message = null, error = null) }
        viewModelScope.launch {
            val result = attempt(work)
            if (asked != generation) return@launch
            if (result.isSuccess) {
                _state.update { it.copy(message = done) }
                delay(waitMs)
                load(asked, fresh = false)
            }
            if (asked == generation) _state.update { it.copy(acting = false, error = result.exceptionOrNull()?.message ?: it.error) }
        }
    }

    private suspend fun <T> attempt(work: suspend () -> T): Result<T> = try {
        Result.success(work())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(IllegalStateException(error.message ?: "The server did not answer."))
    }

    private suspend fun run(script: String): String {
        val (profile, secret) = withContext(Dispatchers.IO) {
            val stored = servers.load().servers
            val profile = checkNotNull(stored.firstOrNull { it.id == _state.value.serverId } ?: stored.firstOrNull()) { "Add a server first." }
            check(profile.hostKeySha256.isNotBlank()) { "Check the server under More → Servers first." }
            profile to checkNotNull(servers.loadSecret(profile.id)?.ifBlank { null }) { "No sign-in data for ${profile.label}." }
        }
        val output = StringBuilder()
        val errors = StringBuilder()
        var exitCode: Int? = null
        // Without a command ID: following a run must not look like a running command of the user.
        executor.execute(profile, secret, script, interactiveSudo = false).collect { event ->
            when (event) {
                is CommandEvent.Output -> (if (event.stream == OutputStreamKind.STDOUT) output else errors).append(event.text)
                is CommandEvent.Completed -> exitCode = event.exitCode
                is CommandEvent.ConnectionFailed -> errors.clear().append(event.message)
                is CommandEvent.HostKeyTrustRequired -> errors.clear().append("The server shows a new fingerprint. Check it under More → Servers.")
                else -> Unit
            }
        }
        check(exitCode == 0) { errors.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "The server did not answer completely." }
        return output.toString()
    }

    private companion object {
        const val STARTING = "The run is starting."
        const val LOG_LINES = 20
        const val KEY_ENABLED = "enabled"
        const val KEY_SERVER = "server"
    }
}
