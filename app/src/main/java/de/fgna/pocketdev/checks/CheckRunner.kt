package de.fgna.pocketdev.checks

import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.workflow.RemoteResult
import de.fgna.pocketdev.workflow.StageStatus
import java.security.MessageDigest
import java.util.UUID

/** What the owner decided to run. */
data class CheckPlan(
    val revision: MergeRevision,
    val assessment: CheckAssessment,
    val selected: Set<String>,
    /** Why the owner runs less than recommended. */
    val reason: String = "",
    /** False if the commands come from the project's Test and Build buttons, because the repository has no rules. */
    val fromRepository: Boolean = true,
    val reuse: Boolean = true,
    val pullRequest: Int? = null,
    val title: String = "",
)

/** Connects a run to its place on the phone. */
interface CheckHost {
    suspend fun probe(script: String): RemoteResult

    /** Runs a command that may take long and shows its output. */
    suspend fun execute(title: String, script: String): RemoteResult
    fun report(run: CheckRun)
    fun now(): Long
}

/**
 * Checks exactly one candidate in a fresh copy. A check counts only for the same commits, rules, command and tools;
 * whenever that is uncertain, it runs again.
 */
class CheckRunner(
    private val projectPath: String,
    private val projectId: String,
    private val plan: CheckPlan,
    /** The latest run of the same branch, if any. */
    private val previous: CheckRun?,
    private val host: CheckHost,
) {
    private class Stop(message: String) : Exception(message)

    private val assessment = plan.assessment
    private val policy = assessment.policy
    private lateinit var run: CheckRun

    private fun update(next: CheckRun) {
        run = next
        host.report(next)
    }

    suspend fun run(): CheckRun {
        val chosen = assessment.levelOf(plan.selected)?.label ?: "Own selection"
        update(CheckRun(
            plan.revision, policy.hash,
            policy.checks.map {
                val selected = it.id in plan.selected
                CheckResult(it.id, it.name, it.id in assessment.required, if (selected) StageStatus.PENDING else StageStatus.SKIPPED, note = if (selected) "" else "Not selected")
            },
            startedAtMs = host.now(), level = chosen, recommended = assessment.recommended.label,
            openFailures = previous?.takeIf { it.revision == plan.revision }?.openFailures.orEmpty(),
            pullRequest = plan.pullRequest, title = plan.title,
            rationale = listOf(assessment.reason, if (assessment.belowRecommendation(plan.selected)) "The owner left out recommended checks." else "", plan.reason.trim()).filter { it.isNotEmpty() }.joinToString(" "),
        ))
        var copy: CheckScripts.Prepared? = null
        try {
            assessment.refusal(plan.selected)?.let { throw Stop(it) }
            unchanged()
            if (plan.selected.isNotEmpty()) {
                val open = reuse()
                if (open.isNotEmpty()) {
                    copy = prepare()
                    setup(copy)
                    open.forEach { (check, configuration) -> execute(copy, check, configuration) }
                }
                unchanged()
            }
        } catch (stop: Stop) {
            update(run.copy(
                problem = stop.message,
                results = run.results.map { if (it.status == StageStatus.PENDING || it.status == StageStatus.RUNNING) it.copy(status = StageStatus.CANCELLED, note = "Did not run") else it },
            ))
        }
        // A failed copy stays for a day so that reports and screenshots can be looked at.
        copy?.takeIf { run.problem == null && run.openFailures.isEmpty() }?.let { host.probe(CheckScripts.remove(it)) }
        update(run.copy(finishedAtMs = host.now()))
        return run
    }

    private suspend fun probe(script: String): String {
        val result = host.probe(script)
        if (result.exitCode == 0) return result.output
        if (result.exitCode == 130) throw Stop("Stopped")
        throw Stop(result.errors.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "The server did not answer completely.")
    }

    /** The choice was made for these commits and rules. If anything moved, it has to be made again. */
    private suspend fun unchanged() {
        val wanted = plan.revision
        val now = CheckScripts.parseDescription(probe(CheckScripts.describe(projectPath, wanted.branch, wanted.base))) ?: throw Stop("The server did not answer completely.")
        if (now.head != wanted.head) throw Stop("${wanted.branch} changed. Choose the checks again.")
        if (now.baseCommit != wanted.baseCommit) throw Stop("${wanted.base} changed. Choose the checks again.")
    }

    private suspend fun reuse(): List<Pair<Check, String>> {
        val tools = CheckScripts.parseTools(probe(CheckScripts.tools(projectPath)))
        val search = if (plan.fromRepository) "" else probe(GradleWrapper.searchCommand(projectPath))
        return policy.checks.filter { it.id in plan.selected }.mapNotNull { check ->
            val command = if (!plan.fromRepository && GradleWrapper.isDefaultAction(check.id, check.command)) GradleWrapper.locate(check.command, search) else check.command
            val configuration = tools?.let { hash(it, policy.setup, command) }.orEmpty()
            val known = previous?.takeIf { plan.reuse && it.revision == plan.revision && it.tree.isNotEmpty() }?.results?.firstOrNull { it.id == check.id }
            if (known?.passed == true && configuration.isNotEmpty() && known.configuration == configuration) {
                update(run.with(known.copy(name = check.name, required = check.id in assessment.required, status = StageStatus.REUSED, note = "Already passed for this revision"))
                    .copy(tree = previous.tree))
                null
            } else check.copy(command = command) to configuration
        }
    }

    private suspend fun prepare(): CheckScripts.Prepared {
        val output = probe(CheckScripts.prepare(projectPath, projectId, UUID.randomUUID().toString(), plan.revision))
        val copy = CheckScripts.parsePrepared(output) ?: throw Stop("The copy for the checks could not be created.")
        update(run.copy(tree = copy.tree))
        return copy
    }

    private suspend fun setup(copy: CheckScripts.Prepared) {
        if (policy.setup.isEmpty()) return
        val result = host.execute("Setup", CheckScripts.command(projectPath, copy, policy.setup, inProject = false))
        when (result.exitCode) {
            0 -> Unit
            130 -> throw Stop("Stopped")
            null -> throw Stop(result.errors.ifBlank { "The connection failed" })
            else -> throw Stop("The setup failed with exit ${result.exitCode}.\n${tail(result.output)}")
        }
    }

    private suspend fun execute(copy: CheckScripts.Prepared, check: Check, configuration: String) {
        val open = run.results.first { it.id == check.id }
        update(run.with(open.copy(status = StageStatus.RUNNING)))
        val started = host.now()
        val result = host.execute(check.name, CheckScripts.command(projectPath, copy, check.command, inProject = !plan.fromRepository))
        val done = open.copy(
            exitCode = result.exitCode, output = tail(result.output), finishedAtMs = host.now(), durationMs = host.now() - started, configuration = configuration,
        )
        when (result.exitCode) {
            0 -> update(run.with(done.copy(status = StageStatus.PASSED)))
            130 -> {
                update(run.with(done.copy(status = StageStatus.CANCELLED, note = "Stopped")))
                throw Stop("Stopped")
            }
            null -> {
                // Nobody knows how the command ended, so this is no failure of the change.
                update(run.with(done.copy(status = StageStatus.CANCELLED, note = "Result unknown")))
                throw Stop(result.errors.ifBlank { "The connection failed" })
            }
            else -> update(run.with(done.copy(status = StageStatus.FAILED, note = "exit ${result.exitCode}")))
        }
    }

    private fun tail(output: String) = output.trim().takeLast(OUTPUT_TAIL)

    private fun hash(vararg parts: String) =
        MessageDigest.getInstance("SHA-256").digest(parts.joinToString("") { "${it.length}:$it" }.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val OUTPUT_TAIL = 4_000
    }
}
