package de.fgna.pocketdev.nightshift

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.nightshift.NightshiftWatch.KEY_ENABLED
import de.fgna.pocketdev.nightshift.NightshiftWatch.KEY_NOTIFY
import de.fgna.pocketdev.nightshift.NightshiftWatch.KEY_SERVER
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
    val installing: Boolean = false,
    /** What the server still lacks, as told by the last installation. */
    val hints: List<String> = emptyList(),
    /** Why there is no board yet, if that is no error. */
    val setup: NightshiftSetup? = null,
    /** The version that PocketDev brings along. */
    val version: String = "",
    val message: String? = null,
    val error: String? = null,
    /** A failed action does not make the last board read stale. */
    val boardLoadFailed: Boolean = false,
    val testCommandRepository: String? = null,
    val testCommandAutomerge: Boolean = true,
    val openQueue: Boolean = false,
    val notify: Boolean = true,
    /** A task for a chat outside Nightshift, until the owner has read it. */
    val task: String? = null,
    val openSort: OpenSort = OpenSort.NEWEST,
) {
    val outdated: Boolean get() = board != null && version.isNotEmpty() && board.version != version
}

enum class NightshiftSetup {
    MISSING,
    /** Installed, but without a repository to work on. */
    EMPTY,
}

/** Follows and controls Nightshift on one server. The run itself belongs to the server and does not need PocketDev. */
class NightshiftViewModel(application: Application) : AndroidViewModel(application) {
    private val connection = NightshiftConnection(application)
    private val prefs = NightshiftWatch.preferences(application)
    /** Answers for a server that is no longer chosen are dropped. */
    private var generation = 0
    private var actions = 0
    /** Requests for the board, and the latest one whose answer is shown. */
    private var requests = 0
    private var answered = 0

    private val _state = MutableStateFlow(NightshiftState(
        prefs.getBoolean(KEY_ENABLED, false), prefs.getString(KEY_SERVER, null), notify = prefs.getBoolean(KEY_NOTIFY, true),
        openSort = OpenSort.entries.firstOrNull { it.name == prefs.getString("open-sort", null) } ?: OpenSort.NEWEST,
    ))
    val state = _state.asStateFlow()

    fun requestQueue(open: Boolean) = _state.update { it.copy(openQueue = open) }

    fun setOpenSort(sort: OpenSort) {
        prefs.edit().putString("open-sort", sort.name).apply()
        _state.update { it.copy(openSort = sort) }
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) NightshiftWatch.forget(getApplication())
        _state.update { it.copy(enabled = enabled) }
    }

    fun setNotify(notify: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY, notify).apply()
        if (notify) _state.value.board?.let(::seen) else NightshiftWatch.forget(getApplication())
        _state.update { it.copy(notify = notify) }
    }

    private fun seen(board: NightshiftBoard) = NightshiftWatch.seen(getApplication(), board, NightshiftScreenState.visible)

    fun setServer(serverId: String) {
        prefs.edit().putString(KEY_SERVER, serverId).apply()
        NightshiftWatch.forget(getApplication())
        generation++
        _state.update { NightshiftState(it.enabled, serverId, notify = it.notify, version = it.version, openSort = it.openSort) }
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
            val version = withContext(Dispatchers.IO) { NightshiftPackage.of(getApplication()).version }
            _state.update { it.copy(version = version) }
            connection.board(_state.value.serverId, fresh)
        }
        if (asked != generation) return
        // Answers can overtake each other. An older one never replaces a newer one.
        val board = result.getOrNull()?.takeIf { request > answered }?.also { answered = request; seen(it) }
        val problem = result.exceptionOrNull()?.message
        val setup = when {
            problem == NightshiftScripts.NOT_INSTALLED -> NightshiftSetup.MISSING
            problem.orEmpty().contains(NightshiftScripts.NOT_CONFIGURED) -> NightshiftSetup.EMPTY
            else -> null
        }
        // An action may have started and even ended meanwhile. What it reported is newer than this answer.
        val newest = actions == before
        _state.update {
            it.copy(
                loading = false, message = it.message.takeUnless { text -> newest && text == STARTING && board?.active == false }, board = if (setup != null) null else board ?: it.board,
                setup = setup, error = if (setup != null) null else if (newest) problem else it.error,
                boardLoadFailed = if (request < answered) it.boardLoadFailed else setup == null && result.isFailure,
            )
        }
    }

    fun start(start: Boolean) = act("/api/run", JSONObject().put("start", start), if (start) STARTING else "Stopping. Unfinished work is saved first.", waitMs = 2_500)

    fun stopAfterPr(wanted: Boolean) = act(
        "/api/run", JSONObject().put("id", _state.value.board?.runId.orEmpty()).put("stop_after_pr", wanted),
        if (wanted) "The run will stop after the current PR." else "The run will continue with the queue.",
    )

    fun setNightly(at: String) = act("/api/nightly", JSONObject().put("at", at), if (at.isEmpty()) "The nightly start is off." else "A run starts every night at $at.")

    fun setSpare(on: Boolean) =
        act("/api/spare", JSONObject().put("on", on), if (on) "Runs start by themselves before capacity expires." else "Runs no longer start before capacity expires.")

    fun choose(implementer: String, reviewer: String) =
        act("/api/roles", JSONObject().put("implementer", implementer).put("reviewer", reviewer), "Saved. It applies from the next item.")

    fun setModels(models: AgentModels) = act(
        "/api/models", JSONObject().put("agent", models.agent.id).put("model", models.model).put("review_model", models.review)
            .put("models", JSONObject(models.byEffort)),
        "Saved. It applies from the next run.",
    )

    /** Null: as the subscription reports it. */
    fun setReset(agent: Agent, reset: WeeklyReset?) = act(
        "/api/reset", JSONObject().put("agent", agent.id).put("day", reset?.day?.value ?: 1).put("at", reset?.at.orEmpty()).put("zone", reset?.zone.orEmpty()),
        "Saved.",
    )

    fun queue(item: BoardItem, queued: Boolean, answer: String = "") = act(
        "/api/queue", item.json().put("queued", queued).put("answer", answer),
        if (queued) "#${item.number} is queued." else "#${item.number} is no longer queued.",
    )

    fun move(item: BoardItem, direction: Int) = act(
        "/api/move", item.json().put("direction", direction).put("revision", _state.value.board?.queueRevision.orEmpty()),
        "#${item.number} moved ${if (direction < 0) "up" else "down"}.",
    )

    /** One after the other. What cannot be queued is named, and the others stay queued. */
    fun queueAll(items: List<BoardItem>) {
        val asked = generation
        act(if (items.size == 1) "1 issue is queued." else "${items.size} issues are queued.") {
            val failed = items.mapNotNull { item ->
                val result = attempt { NightshiftScripts.parse(run(NightshiftScripts.post("/api/queue", item.json().put("queued", true).put("answer", "")))) }
                result.exceptionOrNull()?.let { "${item.repository.substringAfter('/')} #${item.number}: ${it.message}" }
            }
            if (failed.isNotEmpty()) {
                load(asked, fresh = false)
                error("${items.size - failed.size} of ${items.size} are queued.\n" + failed.joinToString("\n"))
            }
        }
    }

    fun dismiss(item: BoardItem) = act("/api/dismiss", item.json(), "#${item.number} is dismissed.")

    /** Nightshift forgets what was left to do after this merge. The merged item stays as it is. */
    fun stepsDone(steps: OwnerSteps) = act("/api/dismiss", JSONObject().put("repo", steps.repository).put("number", steps.number), "#${steps.referenceNumber} is done.")

    fun dismissAll(items: List<BoardItem>) {
        val waiting = items.filter { it.column == Column.QUEUED }
        if (waiting.isEmpty()) return
        val asked = generation
        act(if (waiting.size == 1) "1 entry is dismissed." else "${waiting.size} entries are dismissed.") {
            val failed = waiting.mapIndexedNotNull { index, item ->
                if (asked != generation) return@act
                _state.update { it.copy(message = "Dismissing ${index + 1} of ${waiting.size}…") }
                val result = attempt { NightshiftScripts.parse(run(NightshiftScripts.post("/api/queue", item.json().put("queued", false)))) }
                result.exceptionOrNull()?.let { "${item.repository} #${item.number}: ${it.message}" }
            }
            if (asked != generation) return@act
            if (failed.isNotEmpty()) {
                _state.update { it.copy(message = null) }
                load(asked, fresh = false)
                error("${waiting.size - failed.size} of ${waiting.size} entries are dismissed.\n" + failed.joinToString("\n") +
                    "\nRefresh the board, then retry the remaining entries.")
            }
        }
    }

    fun merge(item: BoardItem) = act("/api/merge", item.json(), "#${item.number} is merged.")

    fun prepareTask(item: BoardItem) = act("") {
        val text = TaskContext.text(item, run(TaskContext.script(item)))
        _state.update { it.copy(task = text) }
    }

    fun closeTask() = _state.update { it.copy(task = null) }

    fun addRepository(name: String, automerge: Boolean, test: String = "") = act("$name is added.") {
        try {
            configure(NightshiftScripts.add(name, automerge, test))
            cancelRepositoryTest()
        } catch (error: IllegalStateException) {
            if (error.message.orEmpty().startsWith("no known test setup in $name.")) {
                _state.update { it.copy(testCommandRepository = name, testCommandAutomerge = automerge) }
            }
            throw error
        }
    }

    fun cancelRepositoryTest() = _state.update { it.copy(testCommandRepository = null) }

    fun removeRepository(name: String) = act("$name is removed.") { configure(NightshiftScripts.remove(name)) }

    fun setAutomerge(name: String, on: Boolean) =
        act(if (on) "Nightshift merges $name automatically." else "Merges in $name are left to you.") { configure(NightshiftScripts.automerge(name, on)) }

    /** Also takes over an installation from before the move. Settings, queue and results stay. */
    fun install() {
        if (_state.value.acting) return
        _state.update { it.copy(installing = true, hints = emptyList()) }
        act("Nightshift is installed.") {
            try {
                val nightshift = withContext(Dispatchers.IO) { NightshiftPackage.of(getApplication()) }
                val output = connection.run(_state.value.serverId, nightshift.script, nightshift.content)
                _state.update { it.copy(setup = null, hints = NightshiftPackage.hints(output)) }
            } finally {
                _state.update { it.copy(installing = false) }
            }
        }
    }

    private suspend fun configure(script: String) {
        try {
            run(script)
        } catch (error: IllegalStateException) {
            throw IllegalStateException(error.message.orEmpty().removePrefix("nightshift: "))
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
                _state.update { it.copy(message = done.ifEmpty { null }) }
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

    private suspend fun run(script: String): String = connection.run(_state.value.serverId, script)

    private companion object {
        const val STARTING = "The run is starting."
    }
}
