package de.fgna.pocketdev.checks

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.ActionProfileRepository
import de.fgna.pocketdev.data.CheckRunStore
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.CommandUiState
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import de.fgna.pocketdev.workflow.ProjectConnection
import de.fgna.pocketdev.workflow.ProjectTarget
import de.fgna.pocketdev.workflow.RemoteResult
import de.fgna.pocketdev.workflow.RemoteSteps
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One candidate with everything needed to decide about its checks. */
data class CandidateDetails(
    val candidate: Candidate,
    val revision: MergeRevision,
    val files: List<String>?,
    val assessment: CheckAssessment,
    /** False if the project's Test and Build buttons stand in for rules in the repository. */
    val fromRepository: Boolean,
    /** Set if the rules come from the candidate, because its target branch has none yet. */
    val firstRules: Boolean,
    val selected: Set<String>,
    val reason: String = "",
    /** Null without a pull request on GitHub. */
    val pullRequest: PullRequestState? = null,
    /** The branch is on GitHub, but has no pull request yet. */
    val canOpenPullRequest: Boolean = false,
) {
    /** Why this must not be merged now, or null if everything needed is proven for exactly this revision. */
    fun mergeBlocker(run: CheckRun?): String? = when {
        run == null -> "Not checked yet"
        else -> run.blocker(revision, assessment) ?: if (pullRequest == null) "Only pull requests can be merged here" else pullRequest.blocker(revision)
    }
}

data class ProjectChecks(
    val loading: Boolean = false,
    val candidates: List<Candidate> = emptyList(),
    val pullRequestsKnown: Boolean = true,
    val runs: List<CheckRun> = emptyList(),
    val details: CandidateDetails? = null,
    /** The run that is going on now. */
    val running: CheckRun? = null,
    val output: CommandUiState? = null,
    val step: String = "",
    val merging: Boolean = false,
    val error: String? = null,
) {
    fun runOf(branch: String) = running?.takeIf { it.revision.branch == branch } ?: runs.firstOrNull { it.revision.branch == branch && it.merged == null }
}

/** Finds candidates for a merge and checks them on the server. Runs go on while other screens are open. */
class ChecksViewModel(application: Application) : AndroidViewModel(application) {
    private val actionProfiles = ActionProfileRepository(application)
    private val store = CheckRunStore(application)
    private val executor = SshjCommandExecutor()
    private val connection = ProjectConnection(application, executor)

    private val _state = MutableStateFlow<Map<String, ProjectChecks>>(emptyMap())
    val state = _state.asStateFlow()

    private fun of(projectId: String) = _state.value[projectId] ?: ProjectChecks()

    private fun change(projectId: String, change: (ProjectChecks) -> ProjectChecks) =
        _state.update { it + (projectId to change(it[projectId] ?: ProjectChecks())) }

    private fun steps(target: ProjectTarget) = RemoteSteps(executor, target.profile, target.secret, commandId(target.project.id))

    /** Reading goes under a name of its own, so that it neither blocks nor stops a run. */
    private suspend fun read(target: ProjectTarget, script: String) = connection.read(target, script, "read-${commandId(target.project.id)}")

    private fun load(projectId: String, work: suspend (ProjectTarget) -> Unit) {
        if (of(projectId).loading) return
        change(projectId) { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                work(withContext(Dispatchers.IO) { connection.target(projectId) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                change(projectId) { it.copy(error = error.message ?: "The server did not answer.") }
            } finally {
                change(projectId) { it.copy(loading = false) }
            }
        }
    }

    fun refresh(projectId: String) = load(projectId) { list(it) }

    /** Goes straight to a branch, for example from the overview. */
    fun openBranch(projectId: String, branch: String) {
        change(projectId) { it.copy(details = null) }
        load(projectId) { openBranch(it, branch) }
    }

    private suspend fun openBranch(target: ProjectTarget, branch: String) {
        list(target)
        val projectId = target.project.id
        val candidate = checkNotNull(of(projectId).candidates.firstOrNull { it.branch == branch }) { "The branch $branch was not found on origin." }
        val details = describe(target, candidate)
        change(projectId) { it.copy(details = details) }
    }

    private suspend fun list(target: ProjectTarget) {
        val projectId = target.project.id
        val project = target.project
        val runs = withContext(Dispatchers.IO) { store.load(target.profile, project) }
        change(projectId) { it.copy(runs = runs) }
        val repository = target.gitHubRepository
        val found = CheckScripts.parseCandidates(read(target, CheckScripts.candidates(project.remotePath, repository)))
        change(projectId) { it.copy(candidates = found.candidates, pullRequestsKnown = found.pullRequests || repository == null) }
    }

    fun open(projectId: String, candidate: Candidate) = load(projectId) { target ->
        val details = describe(target, candidate)
        change(projectId) { it.copy(details = details) }
    }

    fun close(projectId: String) = change(projectId) { it.copy(details = null, error = null) }

    private suspend fun describe(target: ProjectTarget, candidate: Candidate): CandidateDetails {
        val project = target.project
        val answer = checkNotNull(CheckScripts.parseDescription(read(target, CheckScripts.describe(project.remotePath, candidate.branch, candidate.base)))) {
            "The server did not answer completely."
        }
        val revision = MergeRevision(candidate.branch, answer.head, candidate.base, answer.baseCommit)
        val rules = answer.policy ?: answer.proposed
        val policy = rules?.let(CheckPolicy::parse) ?: ownCommands(project)
        val known = withContext(Dispatchers.IO) { store.load(target.profile, project) }.firstOrNull { it.revision == revision }
        val assessment = CheckAssessment(policy, answer.files, known?.openFailures.orEmpty())
        return CandidateDetails(
            candidate, revision, answer.files, assessment, fromRepository = rules != null, firstRules = answer.policy == null && answer.proposed != null,
            selected = assessment.selection(assessment.recommended), pullRequest = pullRequest(target, candidate),
            canOpenPullRequest = target.gitHubRepository != null && candidate.pullRequest == null && of(project.id).pullRequestsKnown,
        )
    }

    private suspend fun pullRequest(target: ProjectTarget, candidate: Candidate): PullRequestState? {
        val repository = target.gitHubRepository ?: return null
        val number = candidate.pullRequest ?: return null
        return checkNotNull(MergeScripts.parse(read(target, MergeScripts.state(target.project.remotePath, repository, number)))) { "The answer of GitHub was not understood." }
    }

    fun markReady(projectId: String) = load(projectId) { target ->
        val candidate = of(projectId).details?.candidate ?: return@load
        val repository = target.gitHubRepository ?: return@load
        read(target, MergeScripts.ready(target.project.remotePath, repository, candidate.pullRequest ?: return@load))
        val details = describe(target, candidate.copy(draft = false))
        change(projectId) { it.copy(details = details) }
    }

    /** The checked branch gets a pull request, so that it can be merged with GitHub's protections. */
    fun createPullRequest(projectId: String) {
        val seen = of(projectId).details ?: return
        val run = of(projectId).runOf(seen.revision.branch) ?: return
        if (!seen.canOpenPullRequest || of(projectId).running != null || run.blocker(seen.revision, seen.assessment) != null) return
        load(projectId) { target ->
            val repository = target.gitHubRepository ?: return@load
            read(target, MergeScripts.create(target.project.remotePath, repository, seen.revision))
            openBranch(target, seen.revision.branch)
        }
    }

    /** Looks at everything again and merges only if the owner's view still holds. */
    fun merge(projectId: String) {
        val seen = of(projectId).details ?: return
        if (of(projectId).running != null || seen.mergeBlocker(of(projectId).runOf(seen.revision.branch)) != null) return
        load(projectId) { target ->
            change(projectId) { it.copy(merging = true) }
            try {
                val project = target.project
                val now = describe(target, seen.candidate)
                change(projectId) { it.copy(details = now) }
                check(now.revision == seen.revision && now.assessment.policy.hash == seen.assessment.policy.hash) { "A branch changed. Nothing was merged." }
                val run = withContext(Dispatchers.IO) { store.load(target.profile, project) }.firstOrNull { it.revision == now.revision }
                now.mergeBlocker(run)?.let { error("$it. Nothing was merged.") }
                val pull = now.pullRequest!!
                val output = read(target, MergeScripts.merge(project.remotePath, target.gitHubRepository!!, pull.number, now.revision, pull.method!!))
                val commit = MergeScripts.parse(output)?.mergeCommit.orEmpty()
                val tree = MergeScripts.parseTree(output)
                val record = MergeRecord(commit, System.currentTimeMillis(), if (tree == null || run!!.tree.isEmpty()) null else tree == run.tree)
                store.save(target.profile, project, run!!.copy(merged = record))
                change(projectId) { state ->
                    state.copy(details = null, runs = store.load(target.profile, project), candidates = state.candidates.filterNot { it.branch == now.revision.branch })
                }
            } finally {
                change(projectId) { it.copy(merging = false) }
            }
        }
    }

    /** Without rules in the repository, the project's own Test and Build have to pass. */
    private fun ownCommands(project: ProjectConfig): CheckPolicy {
        val actions = ProjectCommandBuilder.availableActions(project, actionProfiles.load()).filter { it.id == "test" || it.id == "build" }
        check(actions.isNotEmpty()) { "Nothing says how to check this project. Add ${CheckPolicy.FILE} to the repository or a Test command under Projects → Edit." }
        return CheckPolicy(actions.map { Check(it.id, it.label, it.command.trim(), required = true) })
    }

    fun choose(projectId: String, level: CheckLevel) = changeDetails(projectId) { it.copy(selected = it.assessment.selection(level)) }

    fun toggle(projectId: String, checkId: String) = changeDetails(projectId) {
        if (checkId in it.assessment.required) it.copy(selected = it.selected + checkId)
        else it.copy(selected = if (checkId in it.selected) it.selected - checkId else it.selected + checkId)
    }

    fun setReason(projectId: String, reason: String) = changeDetails(projectId) { it.copy(reason = reason) }

    private fun changeDetails(projectId: String, change: (CandidateDetails) -> CandidateDetails) =
        change(projectId) { state -> state.copy(details = state.details?.let(change)) }

    fun run(projectId: String, reuse: Boolean = true) {
        val details = of(projectId).details ?: return
        if (of(projectId).running != null || details.assessment.refusal(details.selected) != null) return
        val waiting = CheckRun(details.revision, details.assessment.policy.hash, emptyList(), System.currentTimeMillis())
        change(projectId) { it.copy(running = waiting, output = null, step = "Preparing", error = null) }
        viewModelScope.launch {
            try {
                val target = withContext(Dispatchers.IO) { connection.target(projectId) }
                val steps = steps(target)
                val previous = withContext(Dispatchers.IO) { store.load(target.profile, target.project) }.firstOrNull { it.revision.branch == details.revision.branch && it.merged == null }
                val plan = CheckPlan(details.revision, details.assessment, details.selected, details.reason, details.fromRepository, reuse,
                    details.candidate.pullRequest, details.candidate.title)
                CheckRunner(target.project.remotePath, projectId, plan, previous, object : CheckHost {
                    override suspend fun probe(script: String) = steps.probe(script)

                    override suspend fun execute(title: String, script: String): RemoteResult {
                        change(projectId) { it.copy(step = title, output = CommandUiState(command = "", running = true)) }
                        return steps.execute(script, CommandUiState(command = "", running = true)) { update ->
                            // Nobody can type a password here, and waiting for one would never end.
                            if (update.command.awaitingSudoPassword) stop(projectId)
                            change(projectId) { it.copy(output = update.command) }
                        }
                    }

                    override fun report(run: CheckRun) {
                        store.save(target.profile, target.project, run)
                        change(projectId) { it.copy(running = run, runs = store.load(target.profile, target.project)) }
                    }

                    override fun now() = System.currentTimeMillis()
                }).run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                change(projectId) { it.copy(error = error.message ?: "The checks could not run.") }
            } finally {
                change(projectId) { state ->
                    val failures = state.runs.firstOrNull { it.revision == details.revision }?.openFailures.orEmpty()
                    val current = state.details?.takeIf { it.revision == details.revision }
                    state.copy(
                        running = null, step = "",
                        // A check that just failed is required from now on.
                        details = if (current == null) state.details else CheckAssessment(current.assessment.policy, current.files, failures).let {
                            current.copy(assessment = it, selected = current.selected + it.required)
                        },
                    )
                }
            }
        }
    }

    fun stop(projectId: String) {
        // Waits for the process on the server, so it must not run on the main thread.
        thread(name = "pocketdev-stop", isDaemon = true) {
            // Between two steps there is nothing to stop for a moment.
            val deadline = System.nanoTime() + STOP_TIMEOUT_NS
            while (of(projectId).running != null && !executor.cancel(commandId(projectId)) && System.nanoTime() < deadline) Thread.sleep(50)
        }
    }

    private fun commandId(projectId: String) = "checks-$projectId"

    private companion object {
        const val STOP_TIMEOUT_NS = 10_000_000_000L
    }
}
