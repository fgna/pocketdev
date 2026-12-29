package de.fgna.pocketdev.acceptance

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.AcceptanceStore
import de.fgna.pocketdev.data.ApkEvidenceStore
import de.fgna.pocketdev.data.CheckRunStore
import de.fgna.pocketdev.overview.InstalledApp
import de.fgna.pocketdev.overview.InstalledPackage
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import de.fgna.pocketdev.workflow.ProjectConnection
import de.fgna.pocketdev.workflow.ProjectTarget
import de.fgna.pocketdev.workflow.Revision
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Review(val issue: Int, val text: String)

data class ProjectAcceptance(
    val loading: Boolean = false,
    val issues: List<AcceptanceIssue> = emptyList(),
    val version: TestedVersion? = null,
    /** Pull requests that are merged, but not in the tested version. Null if nobody can tell. */
    val later: Set<Int>? = null,
    /** Automated checks that passed on exactly the tested version. */
    val automated: Set<String> = emptySet(),
    val session: AcceptanceSession? = null,
    val current: AcceptanceItem? = null,
    val note: String = "",
    val review: Review? = null,
    val message: String? = null,
    val error: String? = null,
) {
    fun isLater(item: AcceptanceItem) = later.orEmpty().any { it in item.references }
    fun isCovered(item: AcceptanceItem) = item.coveredBy in automated
    fun pending(issue: AcceptanceIssue) = issue.items.filterNot { isLater(it) || isCovered(it) }
    fun next(issue: AcceptanceIssue) = pending(issue).firstOrNull { session?.of(it) == null }
    val answered get() = session?.answers.orEmpty()

    /** Answers for another version must be saved or discarded before new ones are given. */
    val outdated get() = answered.isNotEmpty() && session!!.version != version
}

/** Guides through the open questions of finished deliveries. Nothing is written to GitHub before the owner has read it. */
class AcceptanceViewModel(application: Application) : AndroidViewModel(application) {
    private val connection = ProjectConnection(application, SshjCommandExecutor())
    private val evidence = ApkEvidenceStore(application)
    private val runs = CheckRunStore(application)
    private val store = AcceptanceStore(application)
    private var openedAtMs = 0L

    private val _state = MutableStateFlow<Map<String, ProjectAcceptance>>(emptyMap())
    val state = _state.asStateFlow()

    private fun of(projectId: String) = _state.value[projectId] ?: ProjectAcceptance()

    private fun change(projectId: String, change: (ProjectAcceptance) -> ProjectAcceptance) =
        _state.update { it + (projectId to change(it[projectId] ?: ProjectAcceptance())) }

    private fun load(projectId: String, work: suspend (ProjectTarget, repository: String) -> Unit) {
        if (of(projectId).loading) return
        change(projectId) { it.copy(loading = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                val target = withContext(Dispatchers.IO) { connection.target(projectId) }
                work(target, checkNotNull(target.gitHubRepository) { "Owner checks need a project on GitHub." })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                change(projectId) { it.copy(error = error.message ?: "The server did not answer.") }
            } finally {
                change(projectId) { it.copy(loading = false) }
            }
        }
    }

    private suspend fun read(target: ProjectTarget, script: String) = connection.read(target, script, "acceptance-${target.project.id}")

    fun refresh(projectId: String) = load(projectId) { target, repository -> refresh(target, repository) }

    private suspend fun refresh(target: ProjectTarget, repository: String) {
        val projectId = target.project.id
        val known = evidence.load(target.profile, target.project)
        val installed = withContext(Dispatchers.IO) { InstalledPackage.read(getApplication(), known.packageOf(target.project.apkPath)) }
        val origin = (installed as? InstalledApp.Found)?.sha256?.let { known.revisions[it] }
        val answer = checkNotNull(AcceptanceScripts.parse(read(target, AcceptanceScripts.load(target.project.remotePath, repository, origin?.commit)), repository)) {
            "The answer of GitHub was not understood."
        }
        val unknown = installed is InstalledApp.Found && origin == null
        val revision = if (installed is InstalledApp.Found) origin else answer.checkout?.let { Revision(it, !answer.dirty) }
        val version = when {
            unknown -> TestedVersion("installed app of unknown origin", null)
            revision == null -> TestedVersion("unknown version", null)
            else -> TestedVersion(
                (if (installed is InstalledApp.Found) "installed app " else "server checkout ") + revision.commit.take(7) + if (revision.clean) "" else " with local edits",
                revision.commit,
            )
        }
        // Only a check of exactly the merged files says something about the version built from them.
        val automated = if (revision?.clean != true) emptySet() else runs.load(target.profile, target.project)
            .filter { it.merged?.asChecked == true && it.merged.commit == revision.commit }
            .flatMap { run -> run.results.filter { it.passed }.map { it.id } }.toSet()
        change(projectId) {
            it.copy(issues = answer.issues, version = version, later = answer.later.takeUnless { unknown }, automated = automated, session = store.load(projectId, repository))
        }
        stored[projectId] = repository
    }

    /** The repository that the answers of a project belong to. */
    private val stored = mutableMapOf<String, String>()

    fun open(projectId: String, item: AcceptanceItem) {
        openedAtMs = SystemClock.elapsedRealtime()
        change(projectId) { state -> state.copy(current = item, note = state.session?.of(item)?.note.orEmpty(), message = null, error = null) }
    }

    fun setNote(projectId: String, note: String) = change(projectId) { it.copy(note = note) }

    /** Records the answer on the phone and goes on to the next open check of the same issue. */
    fun answer(projectId: String, verdict: Verdict) {
        val state = of(projectId)
        val item = state.current ?: return
        val version = state.version ?: return
        if (state.outdated) return
        val session = state.session?.takeIf { it.version == version } ?: AcceptanceSession(UUID.randomUUID().toString(), version)
        val seconds = (SystemClock.elapsedRealtime() - openedAtMs) / 1000 + (session.of(item)?.seconds ?: 0)
        keep(projectId, session.with(Answer(item, verdict, state.note, seconds)))
        val now = of(projectId)
        val next = now.issues.firstOrNull { it.number == item.issue }?.let(now::next)
        if (next != null) open(projectId, next) else review(projectId, item.issue)
    }

    private fun keep(projectId: String, session: AcceptanceSession?) {
        val repository = stored[projectId] ?: return
        if (session == null || session.answers.isEmpty()) store.delete(projectId) else store.save(projectId, repository, session)
        change(projectId) { it.copy(session = session?.takeIf { kept -> kept.answers.isNotEmpty() }) }
    }

    fun review(projectId: String, issue: Int) = change(projectId) { state ->
        state.copy(current = null, review = state.session?.let { Review(issue, it.report(issue)) }, message = null, error = null)
    }

    fun setReview(projectId: String, text: String) = change(projectId) { state -> state.copy(review = state.review?.copy(text = text.take(MAXIMUM_COMMENT))) }

    /** Back to the list. Answers stay. */
    fun close(projectId: String) = change(projectId) { it.copy(current = null, review = null, error = null) }

    fun discard(projectId: String) {
        keep(projectId, null)
        close(projectId)
    }

    fun save(projectId: String) {
        val review = of(projectId).review ?: return
        val session = of(projectId).session ?: return
        load(projectId) { target, repository ->
            check(stored[projectId] == repository) { "The project now has another repository. Refresh first." }
            val own = session.answers.filter { it.item.issue == review.issue }
            read(target, AcceptanceScripts.save(
                target.project.remotePath, repository, review.issue, "${session.id}-${review.issue}",
                own.filter { it.verdict == Verdict.PASSED }.map { it.item }, review.text,
            ))
            // A later session for the same issue gets a comment of its own.
            keep(projectId, session.copy(id = UUID.randomUUID().toString(), answers = session.answers - own.toSet()))
            change(projectId) { it.copy(review = null) }
            refresh(target, repository)
            change(projectId) { it.copy(message = "Saved to #${review.issue}") }
        }
    }

    private companion object {
        /** The whole script has to fit into one SSH command. */
        const val MAXIMUM_COMMENT = 20_000
    }
}
