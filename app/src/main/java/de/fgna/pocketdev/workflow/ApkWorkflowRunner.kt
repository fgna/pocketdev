package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.ssh.DetachedCommand
import de.fgna.pocketdev.project.AndroidSdk
import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.project.MultipleApkCandidatesException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** [exitCode] is null when the connection failed, then [errors] says why. */
data class RemoteResult(val exitCode: Int?, val output: String, val errors: String = "")

/** Connects the workflow to the tab it runs in. */
interface ApkWorkflowHost {
    /** Runs a short script without showing its output. */
    suspend fun probe(script: String): RemoteResult

    /** Runs a configured command in the project folder and shows its output. [shown] is the command as the owner knows it. */
    suspend fun execute(command: String, preparation: String, shown: String): RemoteResult

    /** Durable identity is recorded before launching; restored stages can only attach. */
    fun checkpoint(checkpoint: ApkCheckpoint?) = Unit
    suspend fun executeOwned(command: String, preparation: String, shown: String, job: ApkCheckpoint, resume: Boolean): RemoteResult =
        if (resume) error("This workflow host cannot reconnect to an existing job") else execute(command, preparation, shown)

    /** Downloads the APK and verifies it against [sha256]. */
    suspend fun retrieve(path: String, sha256: String)

    fun report(workflow: ApkWorkflow)
    fun loadEvidence(): ApkEvidence
    fun saveEvidence(evidence: ApkEvidence)
}

/** Ends a stage before it is done. */
internal class StageEnd(val status: StageStatus, message: String, val output: String) : Exception(message)

internal fun RemoteResult.orEnd(): RemoteResult {
    if (exitCode == 0) return this
    val details = listOf(output, errors).filter { it.isNotBlank() }.joinToString("\n").trim()
    val lastLine = details.substringAfterLast('\n') // PocketDev itself has the last word there
    throw when (exitCode) {
        130 -> StageEnd(StageStatus.CANCELLED, "Stopped", details)
        null -> StageEnd(StageStatus.FAILED, errors.ifBlank { "The connection failed" }, details)
        else -> StageEnd(StageStatus.FAILED, when {
            DetachedCommand.UNAVAILABLE in lastLine -> "The interrupted job is ${DetachedCommand.UNAVAILABLE}"
            DetachedCommand.NO_RESULT in lastLine -> "The server ended the command before it was done. Its memory may have been full."
            else -> failureReason(exitCode, details)
        }, details)
    }
}

/** Like [orEnd], for scripts whose last error line explains what to do. */
internal suspend fun ApkWorkflowHost.check(script: String): RemoteResult {
    val result = probe(script)
    if (result.exitCode == null || result.exitCode == 0 || result.exitCode == 130) return result.orEnd()
    val message = result.errors.lineSequence().lastOrNull { it.isNotBlank() } ?: "The check ended with status ${result.exitCode}"
    throw StageEnd(StageStatus.FAILED, message.trim(), result.errors.trim())
}

data class WorkflowAction(val command: String, val findsGradle: Boolean)

/**
 * Checks for changes, tests, builds and retrieves the APK. A stage is skipped only if the same command already
 * succeeded with the same inputs; whenever that is uncertain, it runs again.
 */
class ApkWorkflowRunner(
    private val projectPath: String,
    private val apkPath: String,
    private val testAction: WorkflowAction?,
    private val build: WorkflowAction?,
    private val host: ApkWorkflowHost,
    /** The chosen tests, by id and name. */
    private val tests: Map<String, String> = mapOf(TestCatalog.PROJECT to TestCatalog.PROJECT_NAME),
    /** False runs only the tests. */
    private val buildApk: Boolean = true,
    private val appFolder: String = "",
    private val recovery: ApkCheckpoint? = null,
) {
    /** A test that is ready to run, or the reason why it is not. */
    private class Planned(val id: String, val command: String?, val shown: String = command.orEmpty(), val hint: String = "", val skipped: String = "")

    private var workflow = ApkWorkflow.of(tests, buildApk).copy(recovered = recovery != null)
    private var stage = ApkStage.CHECK
    private var test = ""
    private var planned = emptyList<Planned>()
    private var evidence = ApkEvidence()
    private lateinit var inputs: Fingerprint
    private var basis = ""
    private var recoveredResult: RemoteResult? = null
    private var confirmedEnd = false
    /** When the APKs of the latest [apks] were written. */
    private var apksWritten = emptyMap<String, String>()

    /** The project has no Gradle wrapper, although its commands need one. */
    var gradleMissing = false
        private set

    /** The Gradle wrapper of a command here, if it is not executable. */
    var blockedWrapper: String? = null
        private set

    /** Ends normally in every state except when the user has to choose an APK first. */
    suspend fun run() {
        try {
            if (recovery != null) {
                stage = recovery.stage
                test = recovery.test
                begin(stage, "Reconnecting to the interrupted job")
                recoveredResult = host.executeOwned("", "", "Recovered ${stage.label}", recovery, resume = true)
                confirmedEnd = recoveredResult!!.exitCode != null
                recoveredResult!!.orEnd()
                set(StageStatus.PENDING, "Command completed; checking recovered inputs", recoveredResult!!.output)
                test = "" // the check that follows belongs to no test
            }
            val buildCommand = check()
            if (recovery != null) {
                stage = recovery.stage
                test = recovery.test
                val command = if (stage == ApkStage.BUILD) buildCommand else planned.firstOrNull {
                    it.id == recovery.test || recovery.test.isEmpty() && it.id == TestCatalog.PROJECT
                }?.command
                if (command == null || apkIdentity(command) != recovery.commandHash || !recovery.matches(inputs)) {
                    throw StageEnd(StageStatus.FAILED, "Inputs changed or cannot be verified. The recovered result does not count. No new command was started.", recoveredResult!!.output)
                }
            }
            runTests()
            if (buildApk) retrieve(if (buildCommand == null) existing() else build(buildCommand))
        } catch (end: StageEnd) {
            set(end.status, end.message.orEmpty(), end.output)
            if (confirmedEnd) host.checkpoint(null)
        } catch (choice: MultipleApkCandidatesException) {
            set(StageStatus.PENDING, "Choose the APK")
            throw choice
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            set(StageStatus.FAILED, error.message ?: error::class.java.simpleName)
            if (confirmedEnd) host.checkpoint(null)
        }
    }

    private fun set(status: StageStatus, note: String = "", output: String = "") {
        workflow = workflow.with(stage, status, note, output, test)
        host.report(workflow)
    }

    private fun begin(next: ApkStage, note: String = "") {
        stage = next
        set(StageStatus.RUNNING, note)
    }

    private suspend fun probe(script: String): RemoteResult = host.check(script)

    /** Always looks for tools as the build does, so that one test never invalidates the next. */
    private suspend fun fingerprint() =
        ApkWorkflowScripts.parseFingerprint(probe(ApkWorkflowScripts.fingerprint(projectPath, basis, appFolder)).output, appFolder)

    /** Plans the tests and returns the Build command, or null if nothing is built here. */
    private suspend fun check(): String? {
        begin(ApkStage.CHECK)
        evidence = host.loadEvidence()
        val note = if (recovery == null) ApkWorkflowScripts.note(probe(ApkWorkflowScripts.update(projectPath)).output) else "Reconnected to the existing job"
        // The update may have moved the wrapper, so look for it afterwards.
        val projectTests = testAction.takeIf { TestCatalog.PROJECT in tests }
        val search = if (projectTests?.findsGradle == true || build?.findsGradle == true) probe(GradleWrapper.searchCommand(projectPath)).output else ""
        val noWrapper = (projectTests?.findsGradle == true || build?.findsGradle == true) && GradleWrapper.isMissing(search)
        val usesExisting = buildApk && build?.findsGradle == true && noWrapper && apks().isNotEmpty()
        fun WorkflowAction.located(): String {
            if (!findsGradle) return command
            GradleWrapper.problem(command, search)?.let { problem ->
                gradleMissing = GradleWrapper.isMissing(search)
                throw StageEnd(StageStatus.FAILED, problem, "")
            }
            return GradleWrapper.locate(command, search).also { blockedWrapper = blockedWrapper ?: GradleWrapper.blocked(it, search) }
        }
        val buildCommand = if (!buildApk || usesExisting) null
            else build?.located() ?: throw StageEnd(StageStatus.FAILED, "No Build command is configured for this project", "")
        val catalog = if (tests.keys.all { it == TestCatalog.PROJECT }) TestCatalog(emptyList())
            else TestCatalog.parse(probe(TestCatalog.scan(projectPath)).output, false, emptyList())
        planned = tests.keys.map { id ->
            val option = catalog.options.firstOrNull { it.id == id }
            when {
                option != null -> Planned(id, TestCatalog.atTop(option.command), option.command, option.hint)
                id != TestCatalog.PROJECT -> catalog.problem?.let { throw StageEnd(StageStatus.FAILED, it, "") }
                    ?: Planned(id, null, skipped = "Not found in this version of the project")
                projectTests == null -> Planned(id, null, skipped = "No Test command is configured")
                usesExisting && projectTests.findsGradle -> Planned(id, null, skipped = NO_WRAPPER)
                else -> Planned(id, projectTests.located())
            }
        }
        basis = buildCommand.orEmpty()
        if (buildCommand != null || planned.any { it.command != null }) inputs = fingerprint()
        set(StageStatus.PASSED, note)
        return buildCommand
    }

    /** For an app that a script or another project builds: Get APK then fetches what is there. */
    private suspend fun existing(): Map<String, String> {
        val apks = apks()
        val builtAt = (apkPath.ifBlank { null } ?: apks.keys.singleOrNull())?.let { probe(ApkWorkflowScripts.modified(projectPath, it)).output.trim() }
        stage = ApkStage.BUILD
        set(StageStatus.SKIPPED, "Not built now. Using the APK on the server" + if (builtAt.isNullOrEmpty()) "" else " from $builtAt")
        return apks
    }

    /** Runs the command and returns the evidence, or null if the result cannot be reused later. */
    private suspend fun execute(command: String, note: String, shown: String = command, beforeApks: Map<String, String> = emptyMap(), beforeWritten: Map<String, String> = emptyMap()): Pair<StageEvidence?, RemoteResult> {
        begin(stage, note)
        val before = inputs
        val recovered = recoveredResult
        val result = if (recovered != null) recovered.also { recoveredResult = null } else {
            confirmedEnd = false
            val job = ApkCheckpoint(UUID.randomUUID().toString(), stage, test, apkIdentity(command), inputs.sources, inputs.surroundings, inputs.unknown == null, beforeApks, beforeWritten = beforeWritten)
            host.checkpoint(job)
            host.executeOwned(command, AndroidSdk.prepare(command), shown, job, resume = false)
        }
        confirmedEnd = result.exitCode != null
        result.also { ran -> GradleWrapper.denied(command, ran.exitCode, ran.output + ran.errors)?.let { blockedWrapper = it } }.orEnd()
        inputs = fingerprint()
        if (recovered != null && !recovery!!.matches(inputs) || before.sources != inputs.sources) {
            throw StageEnd(StageStatus.FAILED, "Sources changed while this ran, so the result does not count. Try again.", result.output)
        }
        val reusable = before == inputs && inputs.unknown == null
        return (if (reusable) StageEvidence(command, inputs.sources!!, inputs.surroundings!!) else null) to result
    }

    /** Runs one test after the other and stops at the first that fails, because nothing is built then anyway. */
    private suspend fun runTests() {
        if (recovery?.stage == ApkStage.BUILD) {
            workflow.stages.filter { it.stage == ApkStage.TEST }.forEach { old ->
                test = old.test
                stage = ApkStage.TEST
                set(StageStatus.REUSED, "Completed before the interruption")
            }
            test = ""
            return
        }
        stage = ApkStage.TEST
        if (planned.isEmpty()) return set(StageStatus.SKIPPED, "No tests are selected")
        val single = workflow.stages.count { it.stage == ApkStage.TEST } == 1 && workflow.stages.any { it.stage == ApkStage.TEST && it.test.isEmpty() }
        var reachedRecovery = recovery == null
        for (next in planned) {
            test = if (single) "" else next.id
            if (recovery != null && test == recovery.test) reachedRecovery = true
            if (!reachedRecovery) set(StageStatus.REUSED, "Completed before the interruption")
            else if (next.command == null) set(StageStatus.SKIPPED, next.skipped) else runTest(next, next.command)
        }
        test = ""
    }

    private suspend fun runTest(planned: Planned, command: String) {
        val id = planned.id
        begin(ApkStage.TEST)
        val known = evidence.tests[id]
        val outdated = if (known == null) "No earlier result" else known.outdated(command, inputs)
        if (outdated == null && recoveredResult == null) return set(StageStatus.REUSED, "Nothing changed since they passed")
        save(evidence.copy(tests = evidence.tests - id))
        val attempted = inputs.revision
        val (proof, result) = try {
            execute(command, outdated.orEmpty(), planned.shown)
        } catch (end: StageEnd) {
            if (end.status == StageStatus.FAILED) save(evidence.copy(failedTests = attempted))
            throw if (end.status == StageStatus.FAILED && planned.hint.isNotEmpty()) StageEnd(end.status, listOf(end.message.orEmpty(), planned.hint).filter(String::isNotEmpty).joinToString("\n"), end.output) else end
        }
        save(evidence.copy(tests = if (proof == null) evidence.tests else evidence.tests + (id to proof), failedTests = null))
        host.checkpoint(null)
        set(StageStatus.PASSED, reuseNote(proof), result.output)
    }

    private fun reuseNote(proof: StageEvidence?) =
        inputs.unknown?.let { "Runs every time: $it" } ?: if (proof == null) "Local files changed meanwhile, so this will run again next time" else ""

    private suspend fun build(command: String): Map<String, String> {
        begin(ApkStage.BUILD)
        val before = if (recoveredResult != null) recovery!!.beforeApks else apks()
        val beforeWritten = if (recoveredResult != null) recovery!!.beforeWritten else apksWritten
        val known = evidence.build
        val outdated = when {
            known == null -> "No earlier result"
            else -> known.outdated(command, inputs) ?: "The APK is missing or changed".takeUnless { unchanged(before) }
                ?: "The APK belongs to an earlier commit".takeUnless { belongsToThisCommit(before) }
        }
        if (outdated == null && recoveredResult == null) {
            set(StageStatus.REUSED, "Nothing changed since this build")
            return before
        }
        save(evidence.copy(build = null, apks = emptyMap()))
        val (proof, result) = execute(command, outdated.orEmpty(), beforeApks = before, beforeWritten = beforeWritten)
        val after = apks()
        save(evidence.copy(build = proof, apks = if (proof == null) emptyMap() else after))
        // Gradle leaves an APK alone that already matches, also inside a script. A script may also write the same contents again.
        // Any other untouched APK may come from an earlier commit.
        val written = after.filter { (path, sha256) ->
            before[path] != sha256 || GradleWrapper.builds(command, path) || GradleWrapper.confirms(result.output, path) ||
                beforeWritten[path].let { it != null && apksWritten[path] != null && it != apksWritten[path] }
        }.values
        inputs.revision?.let { save(evidence.withRevision(written, it)) }
        val untouched = after.isNotEmpty() && after == before
        host.checkpoint(null)
        set(StageStatus.PASSED, if (untouched) "The APK is the same as before" else reuseNote(proof), result.output)
        return after
    }

    private suspend fun apks(): Map<String, String> {
        val output = probe(ApkWorkflowScripts.listApks(projectPath, apkPath)).output
        apksWritten = ApkWorkflowScripts.parseWritten(output)
        return ApkWorkflowScripts.parseApks(output)
    }

    private fun unchanged(now: Map<String, String>): Boolean {
        if (now.isEmpty()) return false
        // Without a choice every APK counts, because the user may pick any of them.
        val chosen = apkPath.ifBlank { null } ?: return now == evidence.apks
        return now[chosen] != null && now[chosen] == evidence.apks[chosen]
    }

    /** Otherwise the overview would ask for a build that is never made. Without a commit to compare, there is nothing to renew. */
    private fun belongsToThisCommit(now: Map<String, String>): Boolean {
        val revision = inputs.revision ?: return true
        val chosen = apkPath.ifBlank { null }?.let { listOfNotNull(now[it]) } ?: now.values
        return chosen.any { evidence.revisions[it] == revision }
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

    private companion object {
        const val NO_WRAPPER = "This project has no Gradle wrapper (gradlew)"
    }
}
