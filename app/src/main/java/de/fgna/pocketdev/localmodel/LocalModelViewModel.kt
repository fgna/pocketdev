package de.fgna.pocketdev.localmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ModelActivity { IDLE, LOADING, ANSWERING, STOPPING }

data class LocalModelState(
    val collection: LocalModelCollection = LocalModelCollection(),
    /** Why a model cannot be used at the moment, by its id. */
    val unavailable: Map<String, String> = emptyMap(),
    /** The model being added or edited; its id is empty if it is new. */
    val editing: LocalModelProfile? = null,
    val question: String = "",
    val answer: String = "",
    /** The model that wrote [answer]. */
    val answeredBy: String = "",
    val activity: ModelActivity = ModelActivity.IDLE,
    val error: String? = null,
)

/** Models on this phone. Independent of servers, projects and remote agents. */
class LocalModelViewModel internal constructor(application: Application, private val runner: ModelRunner) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, IsolatedModelRunner(application))

    private val repository = LocalModelRepository(application)
    private val files = ModelFiles(application)
    private val _state = MutableStateFlow(LocalModelState(repository.load()))
    val state = _state.asStateFlow()
    private var work: Job? = null
    private var idle: Job? = null
    private var loadedUri: String? = null

    private fun change(collection: LocalModelCollection) {
        repository.save(collection)
        _state.update { it.copy(collection = collection) }
    }

    fun checkFiles() {
        viewModelScope.launch {
            val models = _state.value.collection.models
            val problems = withContext(Dispatchers.IO) {
                models.mapNotNull { model -> runCatching { files.open(model.uri).close() }.exceptionOrNull()?.let { model.id to it.message.orEmpty() } }.toMap()
            }
            _state.update { it.copy(unavailable = problems) }
        }
    }

    /** Continues in the editor, for a new model or with another file for the one being edited. */
    fun chooseFile(uri: Uri) {
        viewModelScope.launch {
            val chosen = runCatching { withContext(Dispatchers.IO) { files.inspect(uri) } }
            _state.update { state ->
                val file = chosen.getOrElse { return@update state.copy(error = it.message) }
                val before = state.editing
                state.copy(error = null, editing = file.copy(id = before?.id.orEmpty(), name = before?.name ?: file.name))
            }
        }
    }

    fun edit(id: String) = _state.update { state -> state.copy(editing = state.collection.models.firstOrNull { it.id == id }, error = null) }

    fun rename(name: String) = _state.update { it.copy(editing = it.editing?.copy(name = name.take(60))) }

    fun closeEditor() {
        val chosen = _state.value.editing ?: return
        _state.update { it.copy(editing = null) }
        releaseUnused(chosen.uri)
    }

    fun saveEditor() {
        val edited = _state.value.editing ?: return
        if (edited.name.isBlank()) return
        val model = edited.copy(id = edited.id.ifEmpty { UUID.randomUUID().toString() }, name = edited.name.trim())
        val before = _state.value.collection.models.firstOrNull { it.id == model.id }
        change(_state.value.collection.with(model))
        _state.update { it.copy(editing = null) }
        before?.let { releaseUnused(it.uri) }
        checkFiles()
    }

    fun remove(id: String) {
        val model = _state.value.collection.models.firstOrNull { it.id == id } ?: return
        if (loadedUri == model.uri) { if (_state.value.activity != ModelActivity.IDLE) return else unload() }
        change(_state.value.collection.without(id))
        releaseUnused(model.uri)
    }

    private fun releaseUnused(uri: String) {
        if (_state.value.collection.models.none { it.uri == uri }) files.release(uri)
    }

    /** The running answer still comes from the model that was asked. */
    fun select(id: String) {
        if (_state.value.activity == ModelActivity.IDLE) change(_state.value.collection.copy(selectedId = id))
    }

    fun setQuestion(question: String) = _state.update { it.copy(question = question.take(MAX_QUESTION)) }

    fun ask() {
        val model = _state.value.collection.selected ?: return
        val question = _state.value.question.trim()
        if (question.isEmpty() || _state.value.activity != ModelActivity.IDLE) return
        idle?.cancel()
        _state.update { it.copy(activity = ModelActivity.LOADING, answer = "", answeredBy = model.name, error = null) }
        work = viewModelScope.launch {
            try {
                if (loadedUri != model.uri) {
                    loadedUri = null
                    val description = runner.load(withContext(Dispatchers.IO) { files.open(model.uri) })
                    loadedUri = model.uri
                    _state.value.collection.models.firstOrNull { it.id == model.id }?.let { change(_state.value.collection.with(it.copy(description = description))) }
                }
                _state.update { it.copy(activity = ModelActivity.ANSWERING) }
                runner.ask(question) { part -> _state.update { it.copy(answer = it.answer + part) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The process may be gone, so the next question starts a new one.
                unload()
                _state.update { it.copy(error = error.message ?: "The model failed.") }
            } finally {
                _state.update { it.copy(activity = ModelActivity.IDLE) }
                unloadLater()
            }
        }
    }

    fun stop() {
        if (_state.value.activity == ModelActivity.IDLE) return
        _state.update { it.copy(activity = ModelActivity.STOPPING) }
        work?.cancel()
    }

    private fun unloadLater() {
        idle?.cancel()
        idle = viewModelScope.launch { delay(KEEP_LOADED_MS); unload() }
    }

    private fun unload() {
        runner.unload()
        loadedUri = null
    }

    override fun onCleared() = unload()

    private companion object {
        const val MAX_QUESTION = 20_000
        const val KEEP_LOADED_MS = 5 * 60_000L
    }
}
