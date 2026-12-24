package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.project.AndroidSdk
import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.project.MultipleApkCandidatesException
import kotlin.coroutines.cancellation.CancellationException

/** [exitCode] is null when the connection failed, then [errors] says why. */
data class RemoteResult(val exitCode: Int?, val output: String, val errors: String = "")

/** Connects the workflow to the tab it runs in. */
interface ApkWorkflowHost {
    /** Runs a short script without showing its output. */
    suspend fun probe(script: String): RemoteResult

    /** Runs a configured command in the project folder and shows its output. */
    suspend fun execute(command: String, preparation: String): RemoteResult

    /** Downloads the APK and verifies it against [sha256]. */
    suspend fun retrieve(path: String, sha256: String)

    fun report(workflow: ApkWorkflow)
    fun loadEvidence(): ApkEvidence
    fun saveEvidence(evidence: ApkEvidence)
}

data class WorkflowAction(val command: String, val findsGradle: Boolean)

/**
 * Checks for changes, tests, builds and retrieves the APK. A stage is skipped only if the same command already
 * succeeded with the same inputs; whenever that is uncertain, it runs again.
 */
class ApkWorkflowRunner(
    private val projectPath: String,
    private val apkPath: String,
    private val test: WorkflowAction?,
    private val build: WorkflowAction?,
    private val host: ApkWorkflowHost,
) {
    private class StageEnd(val status: StageStatus, message: String, val output: String) : Exception(message)

    private var workflow = ApkWorkflow()
    private var stage = ApkStage.CHECK
    private var evidence = ApkEvidence()
    private lateinit var inputs: Fingerprint

    /** The project has no Gradle wrapper, although its commands need one. */
    var gradleMissing = false
        private set

    /** Ends normally in every state except when the user has to choose an APK first. */
    suspend fun run() {
        try {
            val commands = check() ?: return retrieve(existing())
            test(commands.first)
            val apks = build(commands.second)
            retrieve(apks)
        } catch (end: StageEnd) {
            set(end.status, end.message.orEmpty(), end.output)
        } catch (choice: MultipleApkCandidatesException) {
            set(StageStatus.PENDING, "Choose the APK")
            throw choice
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            set(StageStatus.FAILED, error.message ?: error::class.java.simpleName)
        }
    }

    private fun set(status: StageStatus, note: String = "", output: String = "") {
        workflow = workflow.with(stage, status, note, output)
        host.report(workflow)
    }

    private fun begin(next: ApkStage, note: String = "") {
        stage = next
        set(StageStatus.RUNNING, note)
    }

    private fun finished(result: RemoteResult): RemoteResult {
        if (result.exitCode == 0) return result
        val details = listOf(result.output, result.errors).filter { it.isNotBlank() }.joinToString("\n").trim()
        throw when (result.exitCode) {
            130 -> StageEnd(StageStatus.CANCELLED, "Stopped", details)
            null -> StageEnd(StageStatus.FAILED, result.errors.ifBlank { "The connection failed" }, details)
            else -> StageEnd(StageStatus.FAILED, "", details)
        }
    }

    /** Like [finished], for scripts whose last error line explains what to do. */
    private suspend fun probe(script: String): RemoteResult {
        val result = host.probe(script)
        if (result.exitCode == null || result.exitCode == 0 || result.exitCode == 130) return finished(result)
        val message = result.errors.lineSequence().lastOrNull { it.isNotBlank() } ?: "The check ended with status ${result.exitCode}"
        throw StageEnd(StageStatus.FAILED, message.trim(), result.errors.trim())
    }

    private suspend fun fingerprint(command: String) =
        ApkWorkflowScripts.parseFingerprint(probe(ApkWorkflowScripts.fingerprint(projectPath, command)).output)

    /** The Test and Build commands, or null if the project cannot build here but already has an APK. */
    private suspend fun check(): Pair<String?, String>? {
        begin(ApkStage.CHECK)
        evidence = host.loadEvidence()
        val note = ApkWorkflowScripts.note(probe(ApkWorkflowScripts.update(projectPath)).output)
        // The update may have moved the wrapper, so look for it afterwards.
        val search = if (test?.findsGradle == true || build?.findsGradle == true) probe(GradleWrapper.searchCommand(projectPath)).output else ""
        if (build?.findsGradle == true && GradleWrapper.isMissing(search) && apks().isNotEmpty()) {
            set(StageStatus.PASSED, note)
            return null
        }
        fun WorkflowAction.located(): String {
            if (!findsGradle) return command
            GradleWrapper.problem(command, search)?.let { problem ->
                gradleMissing = GradleWrapper.isMissing(search)
                throw StageEnd(StageStatus.FAILED, problem, "")
            }
            return GradleWrapper.locate(command, search)
        }
        val buildCommand = build?.located() ?: throw StageEnd(StageStatus.FAILED, "No Build command is configured for this project", "")
        inputs = fingerprint(buildCommand)
        set(StageStatus.PASSED, note)
        return test?.located() to buildCommand
    }

    /** For an app that a script or another project builds: Get APK then fetches what is there. */
    private suspend fun existing(): Map<String, String> {
        val apks = apks()
        val builtAt = (apkPath.ifBlank { null } ?: apks.keys.singleOrNull())?.let { probe(ApkWorkflowScripts.modified(projectPath, it)).output.trim() }
        stage = ApkStage.TEST
        set(StageStatus.SKIPPED, "This project has no Gradle wrapper (gradlew)")
        stage = ApkStage.BUILD
        set(StageStatus.SKIPPED, "Not built now. Using the APK on the server" + if (builtAt.isNullOrEmpty()) "" else " from $builtAt")
        return apks
    }

    /** Runs the command and returns the evidence, or null if the result cannot be reused later. */
    private suspend fun execute(command: String, note: String): Pair<StageEvidence?, RemoteResult> {
        begin(stage, note)
        val before = inputs
        val result = finished(host.execute(command, AndroidSdk.prepare(command)))
        inputs = fingerprint(command)
        if (before.sources != inputs.sources) {
            throw StageEnd(StageStatus.FAILED, "Sources changed while this ran, so the result does not count. Try again.", result.output)
        }
        val reusable = before == inputs && inputs.unknown == null
        return (if (reusable) StageEvidence(command, inputs.sources!!, inputs.surroundings!!) else null) to result
    }

    private suspend fun test(command: String?) {
        begin(ApkStage.TEST)
        if (command == null) return set(StageStatus.SKIPPED, "No Test command is configured")
        val outdated = evidence.test?.outdated(command, inputs) ?: if (evidence.test == null) "No earlier result" else null
        if (outdated == null) return set(StageStatus.REUSED, "Nothing changed since they passed")
        save(evidence.copy(test = null))
        val (proof, result) = execute(command, outdated)
        save(evidence.copy(test = proof))
        set(StageStatus.PASSED, reuseNote(proof), result.output)
    }

    private fun reuseNote(proof: StageEvidence?) =
        inputs.unknown?.let { "Runs every time: $it" } ?: if (proof == null) "Local files changed meanwhile, so this will run again next time" else ""

    private suspend fun build(command: String): Map<String, String> {
        begin(ApkStage.BUILD)
        val before = apks()
        val known = evidence.build
        val outdated = when {
            known == null -> "No earlier result"
            else -> known.outdated(command, inputs) ?: "The APK is missing or changed".takeUnless { unchanged(before) }
        }
        if (outdated == null) {
            set(StageStatus.REUSED, "Nothing changed since this build")
            return before
        }
        save(evidence.copy(build = null, apks = emptyMap()))
        val (proof, result) = execute(command, outdated)
        val after = apks()
        save(evidence.copy(build = proof, apks = if (proof == null) emptyMap() else after))
        // Gradle leaves an APK alone that already matches. Any other untouched APK may come from an earlier commit.
        val written = after.filter { (path, sha256) -> before[path] != sha256 || GradleWrapper.builds(command, path) }.values
        inputs.revision?.let { save(evidence.withRevision(written, it)) }
        val untouched = after.isNotEmpty() && after == before
        set(StageStatus.PASSED, if (untouched) "The APK is the same as before" else reuseNote(proof), result.output)
        return after
    }

    private suspend fun apks() = ApkWorkflowScripts.parseApks(probe(ApkWorkflowScripts.listApks(projectPath, apkPath)).output)

    private fun unchanged(now: Map<String, String>): Boolean {
        if (now.isEmpty()) return false
        // Without a choice every APK counts, because the user may pick any of them.
        val chosen = apkPath.ifBlank { null } ?: return now == evidence.apks
        return now[chosen] != null && now[chosen] == evidence.apks[chosen]
    }

    private suspend fun retrieve(apks: Map<String, String>) {
        begin(ApkStage.RETRIEVE)
        val path = ApkArtifactPath.select(apkPath, apks.keys.toList())
        val sha256 = apks[path] ?: throw StageEnd(StageStatus.FAILED, "The build did not create $path", "")
        host.retrieve(path, sha256)
        set(StageStatus.PASSED, "APK ready")
    }

    private fun save(next: ApkEvidence) {
        evidence = next
        host.saveEvidence(next)
    }
}
