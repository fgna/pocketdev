package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.project.MultipleApkCandidatesException
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Runs the real scripts in a shell on a real Git checkout with a small stand-in for Gradle. */
class ApkWorkflowRunnerTest {
    private val root: File = Files.createTempDirectory("pocketdev-workflow").toFile()
    private val home = File(root, "home").apply { mkdirs() }
    private val origin = File(root, "origin.git")
    private val project = File(root, "app")
    private val apk get() = File(project, "app/build/outputs/apk/debug/app-debug.apk")
    private var evidence = ApkEvidence()
    private val environment = mutableMapOf<String, String>()
    private val commands = mutableListOf<String>()
    private val retrieved = mutableListOf<Pair<String, String>>()
    private val reports = mutableListOf<ApkWorkflow>()
    private var shell = "bash"
    private var during: () -> Unit = {}
    private var cancelAt: String? = null
    private var retrieveError: Exception? = null
    private var blockedWrapper: String? = null
    private var checkpoint: ApkCheckpoint? = null
    private var interruptAt: ApkStage? = null
    private var detachedResult: RemoteResult? = null
    private var attachments = 0

    private val test = "sh check.sh"
    private val build = "sh make.sh"

    @Before fun prepare() {
        run(root, "git init -q --bare -b main origin.git && git clone -q origin.git app 2>/dev/null")
        write("check.sh", "test ! -e fail-tests || { echo broken test; exit 7; }; echo tests ran")
        write("make.sh", "test ! -e fail-build || exit 8; mkdir -p app/build/outputs/apk/debug; cat src.txt > app/build/outputs/apk/debug/app-debug.apk; echo built")
        write("src.txt", "one")
        write("app/build.gradle", "plugins { id 'java' }")
        write(".gitignore", "build/\n.gradle/\n.cache/\ntarget/\nlocal.properties\n")
        commit()
        run(project, "git push -q -u origin HEAD")
    }

    @After fun clean() { root.deleteRecursively() }

    private fun write(name: String, text: String) = File(project, name).apply { parentFile!!.mkdirs() }.writeText(text)
    private fun commit(directory: File = project) = run(directory, "git add -A && git -c user.name=t -c user.email=t@example.org commit -q -m change")

    private fun run(directory: File, script: String, shell: String = "bash"): RemoteResult {
        val errors = File(root, "errors")
        val process = ProcessBuilder(shell, "-c", script).directory(directory).redirectError(errors).apply {
            environment().apply {
                clear()
                putAll(mapOf("PATH" to System.getenv("PATH").orEmpty(), "HOME" to home.path, "SHELL" to "/bin/sh"))
                putAll(environment)
            }
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        return RemoteResult(process.waitFor(), output, errors.readText()).also {
            check(directory == home || it.exitCode == 0) { "$script\n$it" }
        }
    }

    /** Changes the project from another checkout. */
    private fun publish(name: String, text: String) {
        val other = File(root, "other")
        if (!other.exists()) run(root, "git clone -q origin.git other")
        run(other, "git pull -q")
        File(other, name).writeText(text)
        commit(other)
        run(other, "git push -q")
    }

    private val host = object : ApkWorkflowHost {
        override suspend fun probe(script: String) = run(home, script, shell)
        override suspend fun execute(command: String, preparation: String, shown: String): RemoteResult {
            commands += command
            if (command == cancelAt) return RemoteResult(130, "half")
            return run(home, "cd '$project'\n$preparation\n$command", shell).also { during() }
        }
        override suspend fun retrieve(path: String, sha256: String) {
            retrieveError?.let { throw it }
            assertEquals(sha256, run(project, "sha256sum '$path'").output.take(64))
            retrieved += path to File(project, path).readText()
        }
        override fun report(workflow: ApkWorkflow) { reports += workflow }
        override fun checkpoint(checkpoint: ApkCheckpoint?) { this@ApkWorkflowRunnerTest.checkpoint = checkpoint }
        override suspend fun executeOwned(command: String, preparation: String, shown: String, job: ApkCheckpoint, resume: Boolean): RemoteResult {
            if (resume) {
                attachments++
                assertEquals(checkpoint!!.jobId, job.jobId)
                return detachedResult!!
            }
            assertEquals(job, checkpoint)
            val result = execute(command, preparation, shown)
            if (job.stage == interruptAt) {
                interruptAt = null
                detachedResult = result
                throw kotlin.coroutines.cancellation.CancellationException("process ended")
            }
            return result
        }
        override fun loadEvidence() = evidence
        override fun saveEvidence(evidence: ApkEvidence) { this@ApkWorkflowRunnerTest.evidence = evidence }
    }

    private fun getApk(
        apkPath: String = "", test: String? = this.test, build: String? = this.build,
        tests: List<String> = listOf(TestCatalog.PROJECT), buildApk: Boolean = true, findsGradle: Boolean = false, recovery: ApkCheckpoint? = null,
    ): Map<ApkStage, StageStatus> {
        commands.clear()
        reports.clear()
        blockedWrapper = null
        runBlocking {
            val runner = ApkWorkflowRunner(
                project.path, apkPath, test?.let { WorkflowAction(it, findsGradle) }, build?.let { WorkflowAction(it, findsGradle) }, host,
                tests.associateWith { it.removePrefix("check:") }, buildApk, recovery = recovery,
            )
            runner.run()
            blockedWrapper = runner.blockedWrapper
        }
        return reports.last().stages.associate { it.stage to it.status }
    }

    private fun assertStages(actual: Map<ApkStage, StageStatus>, vararg expected: StageStatus) =
        assertEquals(reports.last().toString(), expected.toList(), (ApkStage.entries - ApkStage.UPDATE).map(actual::getValue))

    private fun note(stage: ApkStage) = reports.last().stages.first { it.stage == stage }.note

    private val passed = StageStatus.PASSED
    private val reused = StageStatus.REUSED
    private val failed = StageStatus.FAILED
    private val pending = StageStatus.PENDING

    private fun interrupt(stage: ApkStage) {
        interruptAt = stage
        try {
            getApk()
            fail("the process should have ended")
        } catch (_: kotlin.coroutines.cancellation.CancellationException) { }
        assertEquals(stage, checkpoint!!.stage)
    }

    @Test fun recreationConsumesEachCompletedStageOnceAndKeepsTheExactInputCache() {
        for (stage in listOf(ApkStage.TEST, ApkStage.BUILD)) {
            evidence = ApkEvidence()
            interrupt(stage)
            val saved = checkpoint!!
            getApk(recovery = saved)
            assertEquals(StageStatus.PASSED, reports.last().stages.last().status)
            assertTrue(reports.last().recovered)
            assertEquals(null, checkpoint)
            assertEquals(if (stage == ApkStage.TEST) listOf(build) else emptyList<String>(), commands)
            getApk()
            assertTrue(commands.isEmpty())
        }
        assertEquals(2, attachments)
    }

    @Test fun changedSourcesToolsOrCommandsRejectTheRecoveredResultWithoutLaunchingAJob() {
        for (change in listOf("source", "tools", "command")) {
            evidence = ApkEvidence()
            interrupt(ApkStage.BUILD)
            val saved = checkpoint!!
            when (change) {
                "source" -> write("src.txt", "two")
                "tools" -> write("local.properties", "sdk.dir=/different/sdk")
            }
            getApk(build = if (change == "command") "$build; echo changed" else build, recovery = saved)
            assertTrue(commands.isEmpty())
            assertEquals(StageStatus.FAILED, reports.last().stages.first { it.stage == ApkStage.BUILD }.status)
            assertTrue(note(ApkStage.BUILD), "does not count" in note(ApkStage.BUILD))
            assertEquals(null, checkpoint)
            write("src.txt", "one")
            File(project, "local.properties").delete()
        }
    }

    @Test fun stagesAfterTheRecoveredOneKeepTheNormalExactInputCacheRules() {
        interrupt(ApkStage.TEST)
        during = { write("local.properties", "sdk.dir=/new/sdk") }
        getApk(recovery = checkpoint)
        assertTrue(reports.last().ready)
        assertEquals(null, evidence.build)
        assertEquals(null, checkpoint)
    }

    @Test fun aFailedRecoveryCheckLeavesNoStageRunningAndNoJobToReplay() {
        interrupt(ApkStage.BUILD)
        getApk(build = null, recovery = checkpoint)
        assertTrue(commands.isEmpty())
        assertEquals(StageStatus.FAILED, reports.last().stages.first().status)
        assertEquals(false, reports.last().running)
        assertEquals(null, checkpoint)
    }

    @Test fun theCheckAfterARecoveredNamedTestIsShown() {
        rules("unit=echo unit")
        commit()
        fun attempt(recovery: ApkCheckpoint? = null, build: String? = this.build) = getApk(tests = listOf("check:unit"), build = build, recovery = recovery)
        for (failing in listOf(false, true)) {
            evidence = ApkEvidence()
            interruptAt = ApkStage.TEST
            try {
                attempt()
                fail("the process should have ended")
            } catch (_: kotlin.coroutines.cancellation.CancellationException) { }
            assertEquals("check:unit", checkpoint!!.test)
            attempt(checkpoint, if (failing) null else build)
            assertEquals(if (failing) failed else passed, reports.last().stages.first { it.stage == ApkStage.CHECK }.status)
            assertEquals(!failing, reports.last().ready)
            assertTrue(note(ApkStage.CHECK).isNotBlank())
        }
    }

    @Test fun recoveryDoesNotPullWhileAttachingOrAcceptAnExpiredResult() {
        interrupt(ApkStage.TEST)
        publish("src.txt", "from upstream")
        getApk(recovery = checkpoint)
        assertEquals("one", File(project, "src.txt").readText())
        assertTrue(reports.last().ready)
        evidence = ApkEvidence()
        interrupt(ApkStage.BUILD)
        detachedResult = RemoteResult(125, "", "PocketDev: this job is unavailable or expired. No command was started.")
        getApk(recovery = checkpoint)
        assertTrue(commands.isEmpty())
        assertTrue(note(ApkStage.BUILD).contains("unavailable or expired"))
        assertEquals(null, checkpoint)
    }

    /** The build did run, so nobody may read that no command was started. */
    @Test fun aBuildThatTheServerEndedIsNotCalledExpired() {
        val note = runCatching { RemoteResult(137, "unavailable or expired. No command was started.", "PocketDev: the command ended on the server without a result.").orEnd() }.exceptionOrNull()!!.message!!
        assertTrue(note, "The server ended the command" in note)
        // The program's own words, not a claim about an interrupted job.
        assertEquals("certificate unavailable or expired", runCatching { RemoteResult(1, "certificate unavailable or expired", "").orEnd() }.exceptionOrNull()!!.message)
    }

    @Test fun unchangedInputsAreReusedAndEveryChangeRunsAgain() {
        for (name in listOf("bash", "sh")) {
            shell = name
            evidence = ApkEvidence()
            assertStages(getApk(), passed, passed, passed, passed)
            assertEquals(listOf(test, build), commands)
            assertEquals(evidence.toString(), true, evidence.tests.isNotEmpty() && evidence.build != null)
            assertStages(getApk(), passed, reused, reused, passed)
            assertEquals(emptyList<String>(), commands)
        }
        // Time stamps alone mean nothing.
        File(project, "src.txt").setLastModified(1_000_000_000_000)
        assertStages(getApk(), passed, reused, reused, passed)
        val changes = mapOf<String, () -> Unit>(
            "edit" to { write("src.txt", "two") },
            "same size edit" to { write("src.txt", "owt") },
            "commit" to { commit() },
            "new file" to { write("app/src/New.kt", "x") },
            "edited new file" to { write("app/src/New.kt", "y") },
            "ignored settings" to { write("local.properties", "a=1") },
            "environment" to { environment["FLAVOR"] = "blue" },
            "Gradle settings" to { File(home, ".gradle").apply { mkdirs() }.resolve("gradle.properties").writeText("a=1") },
            "branch" to { run(project, "git switch -q -c feature") },
        )
        for ((name, change) in changes) {
            change()
            getApk()
            assertEquals(name, listOf(test, build), commands)
            assertStages(getApk(), passed, reused, reused, passed)
        }
        // Outputs of a build are no inputs.
        write("app/build/tmp/x", "x")
        write(".gradle/cache", "x")
        assertStages(getApk(), passed, reused, reused, passed)
        getApk(test = "sh check.sh again")
        assertEquals(listOf("sh check.sh again"), commands)
        assertEquals("The command changed", reports.first { it.stages[1].status == StageStatus.RUNNING && it.stages[1].note.isNotBlank() }.stages[1].note)
    }

    @Test fun largeCachesDoNotForceARepetition() {
        write("core/Cargo.toml", "[package]")
        commit()
        getApk()
        run(project, "mkdir -p .cache/ci core/target target; cd .cache/ci; seq 3100 | xargs touch; cd ../../core/target; seq 3100 | xargs touch")
        assertStages(getApk(), passed, reused, reused, passed)
        // Without Cargo.toml next to it, target may be anything.
        write("target/file", "x")
        getApk()
        assertEquals(listOf(test, build), commands)
    }

    @Test fun missingOrReplacedApkIsBuiltAgainWithoutTesting() {
        getApk()
        apk.writeText("other bytes")
        assertStages(getApk(), passed, reused, passed, passed)
        assertEquals(listOf(build), commands)
        apk.delete()
        assertStages(getApk(), passed, reused, passed, passed)
        assertEquals(listOf(build), commands)
        assertEquals("one", retrieved.last().second)
    }

    @Test fun newCommitsArriveOnlyWhenThatIsSafe() {
        getApk()
        publish("src.txt", "new")
        write("notes.txt", "my own")
        assertStages(getApk(), passed, passed, passed, passed)
        assertEquals("main updated, new commits: 1", note(ApkStage.CHECK))
        assertEquals("new", retrieved.last().second)
        assertEquals("my own", File(project, "notes.txt").readText())

        publish("src.txt", "newer")
        write("src.txt", "my edit")
        run(project, "git config merge.autoStash true")
        assertStages(getApk(), failed, pending, pending, pending)
        assertTrue(note(ApkStage.CHECK), note(ApkStage.CHECK).startsWith("Local edits are in the way of new commits (1)"))
        assertEquals("my edit", File(project, "src.txt").readText())
        commit()
        assertStages(getApk(), failed, pending, pending, pending)
        assertTrue(note(ApkStage.CHECK), note(ApkStage.CHECK).startsWith("main and origin/main have diverged (own commits: 1, new: 1)"))
        assertEquals("my edit", File(project, "src.txt").readText())
        assertEquals(emptyList<String>(), commands)

        run(project, "git reset -q --hard origin/main && git remote set-url origin /gone")
        assertStages(getApk(), failed, pending, pending, pending)
        assertEquals("Could not check origin/main for changes.", note(ApkStage.CHECK))
        run(project, "git switch -q --detach")
        assertEquals(passed, getApk()[ApkStage.CHECK])
        assertEquals("No branch is checked out, used as it is", note(ApkStage.CHECK))
    }

    @Test fun localFilesWithTheNewContentsAreNotInTheWay() {
        for (shell in listOf("bash", "dash", "zsh").filter { File("/usr/bin/$it").exists() || File("/bin/$it").exists() }) {
            fun update() = run(home, ApkWorkflowScripts.update(project.path), shell)
            write("a b.txt", "local"); write("mine.txt", "mine $shell"); write("src.txt", "new $shell")
            publish("a b.txt", "generated $shell")
            publish("src.txt", "new $shell")
            // One file differs, so nothing at all happens, not even in the index.
            val before = run(project, "git status --porcelain; git rev-parse HEAD").output
            assertEquals(shell, 4, update().exitCode)
            assertTrue(File(root, "errors").readText().contains("Files: a b.txt"))
            assertEquals(before, run(project, "git status --porcelain; git rev-parse HEAD").output)
            write("a b.txt", "generated $shell")
            assertEquals("main updated, new commits: 2", ApkWorkflowScripts.note(update().output))
            assertEquals("?? mine.txt", run(project, "git status --porcelain").output.trim())
            assertEquals("new $shell", File(project, "src.txt").readText())
            // Staged contents exist nowhere else.
            write("src.txt", "staged $shell"); run(project, "git add src.txt"); write("src.txt", "newer $shell")
            publish("src.txt", "newer $shell")
            assertEquals(4, update().exitCode)
            assertEquals("staged $shell", run(project, "git show :src.txt").output.trim())
            run(project, "git reset -q --hard origin/main")
        }
    }

    @Test fun testFailureIsRememberedForBothTestAndGetApkAndClearedByPassingTests() {
        for (buildApk in listOf(false, true)) {
            write("check.sh", "test -e ../passing || { echo broken test; exit 7; }")
            getApk(buildApk = buildApk)
            assertEquals(failed, reports.last().stages[1].status)
            val revision = ApkWorkflowScripts.parseFingerprint(run(home, ApkWorkflowScripts.fingerprint(project.path, "")).output).revision
            assertEquals(revision, evidence.failedTests)
            assertTrue(reports.last().stages[1].output.contains("broken test"))
            // Passing without any source change clears the failure, including when reuse is uncertain.
            File(root, "passing").writeText("")
            environment["CHANGED_TOOL"] = "true"
            getApk(buildApk = false)
            assertEquals(passed, reports.last().stages[1].status)
            assertEquals(null, evidence.failedTests)
            File(root, "passing").delete()
            environment.clear()
        }
    }

    @Test fun failuresAndStopKeepWhatIsStillValid() {
        write("fail-tests", "")
        assertStages(getApk(), passed, failed, pending, pending)
        assertTrue(reports.last().stages[1].output.contains("broken test"))
        File(project, "fail-tests").delete()
        cancelAt = build
        assertStages(getApk(), passed, passed, StageStatus.CANCELLED, pending)
        cancelAt = null
        assertStages(getApk(), passed, reused, passed, passed)
        retrieveError = IllegalStateException("connection lost")
        assertStages(getApk(), passed, reused, reused, failed)
        assertEquals("connection lost", note(ApkStage.RETRIEVE))
        retrieveError = null
        write("fail-build", "")
        assertStages(getApk(), passed, passed, failed, pending)
        assertStages(getApk(), passed, reused, failed, pending)
        assertEquals(null, evidence.build)
    }

    @Test fun sourcesThatChangeMeanwhileInvalidateTheResult() {
        during = { write("src.txt", "edited meanwhile") }
        assertStages(getApk(), passed, failed, pending, pending)
        assertEquals(emptyMap<String, StageEvidence>(), evidence.tests)
        assertTrue(note(ApkStage.TEST).startsWith("Sources changed"))
        // An ignored file is no source, but the result must not be reused.
        during = { write("local.properties", "time=${System.nanoTime()}") }
        assertStages(getApk(), passed, passed, passed, passed)
        assertEquals(ApkEvidence(), evidence.copy(revisions = emptyMap()))
        during = {}
        assertStages(getApk(), passed, passed, passed, passed)
        assertEquals(listOf(test, build), commands)
    }

    @Test fun uncertainStateAlwaysRunsAgain() {
        val reasons = listOf<Pair<String, () -> Unit>>(
            "Dependencies can change without a new version" to { write("app/build.gradle", "implementation 'a:b:1.+'") },
            "Git is told to ignore changes in a file" to { write("app/build.gradle", ""); run(project, "git update-index --skip-worktree src.txt") },
            "Submodules are not checked" to { run(project, "git update-index --no-skip-worktree src.txt"); write(".gitmodules", "") },
        )
        for ((reason, change) in reasons) {
            change()
            repeat(2) {
                assertStages(getApk(), passed, passed, passed, passed)
                assertEquals("Runs every time: $reason", note(ApkStage.TEST))
            }
        }
        File(project, ".git").renameTo(File(root, "moved"))
        repeat(2) { assertStages(getApk(), passed, passed, passed, passed) }
        assertEquals("Not a Git checkout", note(ApkStage.CHECK))
        assertEquals("Runs every time: Not a Git checkout", note(ApkStage.TEST))
    }

    @Test fun missingPartsAreExplained() {
        assertStages(getApk(test = null), passed, StageStatus.SKIPPED, passed, passed)
        assertStages(getApk(build = null), failed, pending, pending, pending)
        assertStages(getApk(build = "true", apkPath = "out/app.apk"), passed, passed, passed, failed)
        assertEquals("The build did not create out/app.apk", note(ApkStage.RETRIEVE))
        project.renameTo(File(root, "away"))
        project.mkdirs()
        project.delete()
        assertStages(getApk(), failed, pending, pending, pending)
        assertEquals("The project folder does not exist on the server.", note(ApkStage.CHECK))
    }

    @Test fun severalApksAreChosenOnceWithoutBuildingAgain() {
        val both = "$build && cp ${apk.relativeTo(project)} app/build/outputs/apk/debug/extra.apk"
        try {
            getApk(build = both)
            fail("a choice was expected")
        } catch (choice: MultipleApkCandidatesException) {
            assertEquals(2, choice.candidates.size)
        }
        assertEquals("Choose the APK", note(ApkStage.RETRIEVE))
        assertStages(getApk(build = both, apkPath = "app/build/outputs/apk/debug/extra.apk"), passed, reused, reused, passed)
        assertEquals("app/build/outputs/apk/debug/extra.apk", retrieved.last().first)
    }

    @Test fun everyApkRemembersTheCommitItWasBuiltFrom() {
        fun revision() = evidence.revisions[run(project, "sha256sum '${apk.path}'").output.take(64)]
        fun head() = run(project, "git rev-parse HEAD").output.trim()
        getApk()
        val first = head()
        assertEquals(Revision(first, true), revision())
        write("src.txt", "two")
        getApk()
        assertEquals(first to false, revision()?.run { commit to clean })
        commit()
        write("make.sh", "true")
        commit()
        // This build does not touch the APK, so nothing says that it matches the new commit.
        getApk()
        assertEquals(first to false, revision()?.run { commit to clean })
        getApk(build = "sh make.sh assembleDebug # gradle")
        assertEquals(Revision(head(), true), revision())
    }

    @Test fun aScriptThatRenewsAnIdenticalApkBuiltItFromTheNewCommit() {
        fun revision() = evidence.revisions[run(project, "sha256sum '${apk.path}'").output.take(64)]
        fun change(script: String) = run { write("make.sh", script); commit(); Revision(run(project, "git rev-parse HEAD").output.trim(), true) }
        getApk()
        val first = revision()
        // Gradle may run inside the script. Only the task that writes this APK counts, and only if it was up to date.
        for (line in listOf("> Task :other:packageDebug UP-TO-DATE", "> Task :app:packageDebugResources UP-TO-DATE", "> Task :app:packageRelease UP-TO-DATE", "> Task :app:packageDebug SKIPPED")) {
            change("echo '$line'")
            getApk()
            assertEquals(line, first, revision())
        }
        val checked = change("echo '> Task :app:packageDebug UP-TO-DATE'")
        getApk()
        assertEquals("The APK is the same as before", note(ApkStage.BUILD))
        assertEquals(checked, revision())
        // A copy with the same contents is written again. That also holds after an interruption.
        val copied = change("cat src.txt > ${apk.relativeTo(project)}")
        getApk()
        assertEquals(copied, revision())
        // Earlier versions kept the old commit although this build is known. It runs once more then, and is reused afterwards.
        evidence = evidence.copy(revisions = evidence.revisions.mapValues { first!! })
        assertStages(getApk(), passed, reused, passed, passed)
        assertEquals(copied, revision())
        assertStages(getApk(), passed, reused, reused, passed)
        val recovered = change("cat src.txt > ${apk.relativeTo(project)} # again")
        interrupt(ApkStage.BUILD)
        getApk(recovery = checkpoint)
        assertEquals(recovered, revision())
    }

    @Test fun theServerPartRemembersItsCommitOnlyAfterASuccess() {
        val running = mutableListOf<String>()
        fun update(command: String): List<StageState> {
            commands.clear()
            runBlocking { ServerUpdateRunner(project.path, command, host) { running += it }.run() }
            return reports.last().stages
        }
        fun head() = run(project, "git rev-parse HEAD").output.trim()
        val old = head()
        publish("src.txt", "two")
        shell = "dash"
        val passed = update("cat src.txt > ../running")
        assertEquals(listOf(StageStatus.PASSED, StageStatus.PASSED), passed.map { it.status })
        assertEquals("main updated, new commits: 1", passed.first().note)
        assertEquals("two", File(root, "running").readText())
        assertEquals(listOf(head()), running)
        assertTrue(old != head())

        val failed = update("echo 'API changed; run square/lan.sh web' >&2; exit 1").last()
        assertEquals(StageStatus.FAILED, failed.status)
        assertTrue(failed.output, "run square/lan.sh web" in failed.output)
        assertEquals("API changed; run square/lan.sh web", failed.note)
        // #479: the step says itself what went wrong and what to do.
        assertEquals("Busy, try again later. Another update is running.", update("echo Starting; echo; echo 'Another update is running.' >&2; exit 75").last().note)
        assertEquals("Assertion error: wrong level", failureReason(1, "ok 1\n\u001B[31mAssertion error: wrong level\u001B[0m\n  at test.js:3\n\nNode.js v22"))
        assertEquals("Execution failed for task ':app:lint'.", failureReason(1, "w: warning\n* What went wrong:\nExecution failed for task ':app:lint'.\n\n* Try:\n> Run with --info\nBUILD FAILED in 3s"))
        assertEquals("", failureReason(1, "\n"))
        cancelAt = "slow"
        assertEquals(StageStatus.CANCELLED, update("slow").last().status)
        cancelAt = null
        // The command itself moved the checkout, so nobody knows which version runs.
        update("git reset -q --hard HEAD~1")
        assertEquals("Only the first update counts", 1, running.size)

        write("src.txt", "own"); commit()
        assertEquals(listOf(StageStatus.FAILED, StageStatus.PENDING), update("true").map { it.status })
        assertTrue("Nothing runs on a diverged checkout", commands.isEmpty())
    }

    private fun rules(vararg checks: String) = write(".pocketdev/checks.json",
        """{"version": 1, "setup": "npm ci", "checks": [${checks.joinToString { "{\"id\": \"${it.substringBefore('=')}\", \"command\": \"${it.substringAfter('=')}\"}" }}]}""")

    private fun lines() = reports.last().stages.map { "${it.label}: ${it.status}" }

    @Test fun chosenTestsRunBeforeTheBuildAndCountOneByOne() {
        rules("unit=test \$CI = true && test -e src.txt", "web=test ! -e broken || { echo page broken; exit 5; }")
        commit()
        val chosen = listOf(TestCatalog.PROJECT, "check:unit", "check:web")
        for (name in listOf("bash", "sh")) {
            shell = name
            evidence = ApkEvidence()
            getApk(tests = chosen)
            assertEquals(listOf("Check changes: PASSED", "project: PASSED", "unit: PASSED", "web: PASSED", "Build: PASSED", "Retrieve APK: PASSED"), lines())
        }
        getApk(tests = chosen)
        assertEquals(emptyList<String>(), commands)
        // Another choice does not make earlier results worthless.
        getApk(tests = chosen.take(2))
        assertEquals(emptyList<String>(), commands)

        write("broken", "")
        getApk(tests = chosen)
        assertEquals(listOf("Check changes: PASSED", "project: PASSED", "unit: PASSED", "web: FAILED", "Build: PENDING", "Retrieve APK: PENDING"), lines())
        val failure = reports.last().stages[3]
        assertTrue(failure.output.contains("page broken"))
        assertEquals("page broken\nIf packages are missing, run this first: npm ci", failure.note)
        // Only what did not pass runs again, and leaving a test out is up to the owner.
        getApk(tests = chosen)
        assertEquals(1, commands.size)
        assertStages(getApk(tests = emptyList()), passed, StageStatus.SKIPPED, passed, passed)
        assertEquals("No tests are selected", note(ApkStage.TEST))
    }

    @Test fun testsCanRunWithoutABuild() {
        rules("unit=echo fine")
        getApk(tests = listOf("check:unit", "check:gone"), buildApk = false, build = null)
        assertEquals(listOf("Check changes: PASSED", "unit: PASSED", "gone: SKIPPED"), lines())
        assertEquals("Not found in this version of the project", reports.last().stages[2].note)
        assertEquals(false, reports.last().ready)
        write(".pocketdev/checks.json", "{\"version\": 1, \"cheks\": []}")
        getApk(tests = listOf("check:unit"), buildApk = false)
        assertEquals(failed, reports.last().stages[0].status)
        assertTrue(note(ApkStage.CHECK), note(ApkStage.CHECK).contains("\"cheks\" is unknown"))
    }

    @Test fun aProjectWithoutGradleTestsBeforeFetchingItsApk() {
        rules("web=test ! -e broken")
        commit()
        getApk()
        val chosen = listOf(TestCatalog.PROJECT, "check:web")
        getApk(tests = chosen, findsGradle = true)
        assertEquals(listOf("Check changes: PASSED", "project: SKIPPED", "web: PASSED", "Build: SKIPPED", "Retrieve APK: PASSED"), lines())
        write("broken", "")
        getApk(tests = chosen, findsGradle = true)
        assertEquals(failed, reports.last().stages[2].status)
        assertEquals("nothing is fetched after a failed test", 2, retrieved.size)
    }

    @Test fun aWrapperThatIsNotExecutableStillGetsTheApk() {
        write("android/gradlew", "#!/bin/sh\ncd .. && case ${'$'}1 in test) sh check.sh;; *) sh make.sh;; esac\n")
        commit()
        val (test, build) = "(cd android && ./gradlew test)" to "(cd android && ./gradlew assembleDebug)"
        for (name in listOf("bash", "sh")) {
            shell = name
            evidence = ApkEvidence()
            assertStages(getApk(test = test, build = build, findsGradle = true), passed, passed, passed, passed)
            assertEquals(listOf("(cd android && sh ./gradlew test)", "(cd android && sh ./gradlew assembleDebug)"), commands)
            assertEquals("android/gradlew", blockedWrapper)
            // Own commands are not changed.
            assertStages(getApk(test = test, build = build), passed, failed, pending, pending)
            assertEquals(listOf(test), commands)
            assertEquals("android/gradlew", blockedWrapper)
        }
        assertTrue(File(project, "android/gradlew").setExecutable(true, false))
        assertStages(getApk(test = test, build = build, findsGradle = true), passed, passed, passed, passed)
        assertEquals(listOf(test, build), commands)
        assertEquals(null, blockedWrapper)
    }

    @Test fun testsAreFoundInTheFilesOfAProject() {
        fun found(own: List<String> = emptyList()) = TestCatalog.parse(run(home, TestCatalog.scan(project.path), shell).output, own.isNotEmpty(), own)
        for (name in listOf("bash", "sh")) {
            shell = name
            assertEquals(emptyList<TestOption>(), found().options)
            write("playwright.config.ts", ""); write("my web/playwright.config.js", ""); write("node_modules/x/playwright.config.ts", "")
            write("scripts/emulator-test.sh", "")
            assertEquals(listOf("project", "playwright:my web", "playwright:", "emulator"), found(listOf("make test")).options.map { it.id })
            assertEquals("cd './my web' && npx --no-install playwright test", found().options.first().command)
            // Only scripts that test something, started with the package manager of the lock file.
            write("package.json", """{"scripts": {"test": "vitest"}}"""); write("package-lock.json", "{}")
            write("my web/package.json", """{"scripts": {"test": "jest"}}"""); write("my web/pnpm-lock.yaml", "")
            write("old/package.json", """{"scripts": {"test": "echo \"Error: no test specified\" && exit 1"}}""")
            write("tools/package.json", """{"scripts": {"build": "x"}}"""); write("broken/package.json", "{")
            write("node_modules/x/package.json", """{"scripts": {"test": "x"}}""")
            val web = found(listOf("make test")).options.filter { it.id.startsWith("npm:") }
            assertEquals(listOf("npm:my web" to "cd './my web' && pnpm test", "npm:" to "npm test"), web.map { it.id to it.command })
            assertEquals(listOf("pnpm test (my web)", "npm test"), web.map { it.name })
            assertEquals(listOf("npm:my web"), found(listOf("npm test")).options.map { it.id }.filter { it.startsWith("npm:") })
            // The rules of the repository say how its web tests are started.
            rules("unit=make test", "browser=npm run browser")
            assertEquals(listOf("project", "check:browser", "emulator"), found(listOf("make test")).options.map { it.id })
            write(".pocketdev/checks.json", "{")
            assertTrue(found().problem.orEmpty(), found().problem!!.contains("not a valid JSON"))
            run(project, "git clean -fdxq")
        }
    }
}
