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

    /** Runs a configured command in the project folder and shows its output. [shown] is the command as the owner knows it. */
    suspend fun execute(command: String, preparation: String, shown: String): RemoteResult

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
    throw when (exitCode) {
        130 -> StageEnd(StageStatus.CANCELLED, "Stopped", details)
        null -> StageEnd(StageStatus.FAILED, errors.ifBlank { "The connection failed" }, details)
        else -> StageEnd(StageStatus.FAILED, "", details)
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
) {
    /** A test that is ready to run, or the reason why it is not. */
    private class Planned(val id: String, val command: String?, val shown: String = command.orEmpty(), val hint: String = "", val skipped: String = "")

    private var workflow = ApkWorkflow.of(tests, buildApk)
    private var stage = ApkStage.CHECK
    private var test = ""
    private var planned = emptyList<Planned>()
    private var evidence = ApkEvidence()
    private lateinit var inputs: Fingerprint
    private var basis = ""

    /** The project has no Gradle wrapper, although its commands need one. */
    var gradleMissing = false
        private set

    /** The Gradle wrapper of a command here, if it is not executable. */
    var blockedWrapper: String? = null
        private set

    /** Ends normally in every state except when the user has to choose an APK first. */
    suspend fun run() {
        try {
            val buildCommand = check()
            runTests()
            if (buildApk) retrieve(if (buildCommand == null) existing() else build(buildCommand))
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
        val note = ApkWorkflowScripts.note(probe(ApkWorkflowScripts.update(projectPath)).output)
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
    private suspend fun execute(command: String, note: String, shown: String = command): Pair<StageEvidence?, RemoteResult> {
        begin(stage, note)
        val before = inputs
        val result = host.execute(command, AndroidSdk.prepare(command), shown)
            .also { ran -> GradleWrapper.denied(command, ran.exitCode, ran.output + ran.errors)?.let { blockedWrapper = it } }.orEnd()
        inputs = fingerprint()
        if (before.sources != inputs.sources) {
            throw StageEnd(StageStatus.FAILED, "Sources changed while this ran, so the result does not count. Try again.", result.output)
        }
        val reusable = before == inputs && inputs.unknown == null
        return (if (reusable) StageEvidence(command, inputs.sources!!, inputs.surroundings!!) else null) to result
    }

    /** Runs one test after the other and stops at the first that fails, because nothing is built then anyway. */
    private suspend fun runTests() {
        stage = ApkStage.TEST
        if (planned.isEmpty()) return set(StageStatus.SKIPPED, "No tests are selected")
        val single = workflow.stages.count { it.stage == ApkStage.TEST } == 1 && workflow.stages.any { it.stage == ApkStage.TEST && it.test.isEmpty() }
        for (next in planned) {
            test = if (single) "" else next.id
            if (next.command == null) set(StageStatus.SKIPPED, next.skipped) else runTest(next, next.command)
        }
        test = ""
    }

    private suspend fun runTest(planned: Planned, command: String) {
        val id = planned.id
        begin(ApkStage.TEST)
        val known = evidence.tests[id]
        val outdated = if (known == null) "No earlier result" else known.outdated(command, inputs)
        if (outdated == null) return set(StageStatus.REUSED, "Nothing changed since they passed")
        save(evidence.copy(tests = evidence.tests - id))
        val attempted = inputs.revision
        val (proof, result) = try {
            execute(command, outdated, planned.shown)
        } catch (end: StageEnd) {
            if (end.status == StageStatus.FAILED) save(evidence.copy(failedTests = attempted))
            throw if (end.status == StageStatus.FAILED && end.message.isNullOrEmpty()) StageEnd(end.status, planned.hint, end.output) else end
        }
        save(evidence.copy(tests = if (proof == null) evidence.tests else evidence.tests + (id to proof), failedTests = null))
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

    private companion object {
        const val NO_WRAPPER = "This project has no Gradle wrapper (gradlew)"
    }
}
