package de.fgna.pocketdev.checks

import android.Manifest
import android.os.Looper
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.workflow.StageStatus
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Real SSH and Git. The checks are small shell scripts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ChecksViewModelTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var vm: ChecksViewModel
    private val state get() = vm.state.value["app"] ?: ProjectChecks()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 25_000_000_000
        while (!condition()) {
            assertTrue("timed out waiting for $what: $state", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    private fun LocalSshd.shell(script: String): String {
        val process = ProcessBuilder("bash", "-c", "set -e\nexport GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@example.org GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@example.org\n$script")
            .directory(home).redirectErrorStream(true).apply { environment()["HOME"] = home.path }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
        return output.trim()
    }

    /** Commits to a branch from another computer, so that the project folder does not know about it. */
    private fun LocalSshd.push(branch: String, script: String, from: String = "main") =
        shell("rm -rf other; git clone -q app.git other; cd other; git checkout -q $branch 2>/dev/null || git checkout -q -b $branch origin/$from; $script; git add -A; git commit -q -m change; git push -q origin HEAD")

    private val rules = """
        {"version": 1, "setup": "echo ready > setup.done", "lowRisk": ["docs/**"], "risky": ["risky/**"], "checks": [
          {"id": "unit", "name": "Unit", "command": "test -f setup.done && test ! -e .env && test \"@CI\" = true && ! read -r x && sh unit.sh", "required": true},
          {"id": "ui", "name": "Browser", "command": "echo changed > unit.sh; cat ui.txt; grep -q good ui.txt", "paths": ["ui.txt"]}]}
    """.trimIndent().replace("@", "$")

    private fun withProject(rules: String? = this.rules, block: (LocalSshd) -> Unit) = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        sshd.shell("git init -q --bare -b main app.git; git clone -q app.git app 2>/dev/null; cd app; git checkout -q -b main; echo 'echo unit ran' > unit.sh; echo good > ui.txt; echo .env > .gitignore")
        if (rules != null) File(sshd.home, "app/.pocketdev").apply { mkdirs() }.resolve("checks.json").writeText(rules)
        sshd.shell("cd app; git add -A; git commit -q -m one; git push -q origin main 2>/dev/null; echo secret > .env; echo edit >> ui.txt; printf '#!/bin/sh\\ntouch ~/hook-ran\\n' > .git/hooks/post-checkout; chmod +x .git/hooks/post-checkout")
        ProjectConfigRepository(app).upsert(ProjectConfig("app", "${sshd.home}/app", "sh unit.sh", "test -d ../app", id = "app"))
        vm = ChecksViewModel(app)
        block(sshd)
    }

    private fun open(branch: String): CandidateDetails {
        vm.refresh("app")
        await("candidates") { !state.loading }
        vm.open("app", state.candidates.first { it.branch == branch })
        await("details") { !state.loading }
        assertNull(state.error)
        return state.details!!
    }

    private fun run(reuse: Boolean = true): CheckRun {
        val branch = state.details!!.revision.branch
        vm.run("app", reuse)
        await("run") { state.running == null }
        return state.runs.first { it.revision.branch == branch }
    }

    private fun CheckRun.statuses() = results.associate { it.id to it.status }
    private fun CheckRun.blocker() = blocker(state.details!!.revision, state.details!!.assessment)

    @Test fun checksExactlyTheMergedStateInACleanCopy() = withProject { sshd ->
        sshd.push("feature", "echo 'good news' > ui.txt")
        sshd.push("main", "echo 'echo new unit ran' > unit.sh")
        val before = sshd.shell("cd app; git status --porcelain; git for-each-ref; git rev-parse HEAD; cat ui.txt")

        val details = open("feature")
        assertEquals(listOf("ui.txt"), details.files)
        assertEquals(CheckLevel.FULL, details.assessment.recommended)
        assertEquals(setOf("unit"), details.assessment.required)
        val run = run()
        assertEquals(run.toString(), mapOf("unit" to StageStatus.PASSED, "ui" to StageStatus.PASSED), run.statuses())
        // unit.sh comes from main and ui.txt from the branch; neither local edits nor local secrets take part.
        assertEquals("new unit ran", run.results[0].output)
        assertEquals("good news", run.results[1].output)
        assertEquals(0, run.results[1].exitCode)
        assertNull(run.blocker())
        sshd.shell("cd other; git fetch -q; git checkout -q main; git reset -q --hard origin/main; git merge -q --no-ff -m merge origin/feature")
        assertEquals("the checked files are what a merge creates", sshd.shell("cd other; git rev-parse 'HEAD^{tree}'"), run.tree)

        assertEquals("the project stays as it was", before, sshd.shell("cd app; git status --porcelain; git for-each-ref; git rev-parse HEAD; cat ui.txt"))
        assertFalse(File(sshd.home, "hook-ran").exists())
        assertEquals("the copy of a passed run is removed", "", sshd.shell("ls .cache/pocketdev/checks/app"))

        // The same revision is not checked twice, except on request.
        assertEquals(setOf(StageStatus.REUSED), run().statuses().values.toSet())
        assertNull(state.runs.first().blocker())
        assertEquals(setOf(StageStatus.PASSED), run(reuse = false).statuses().values.toSet())
        // Evidence survives a restart of the app.
        vm = ChecksViewModel(app)
        open("feature")
        assertNull(state.runs.first().blocker())
        sshd.push("main", "echo more > more.txt")
        open("feature")
        assertEquals("main changed after the checks", state.runs.first().blocker())
        assertEquals(setOf(StageStatus.PASSED), run().statuses().values.toSet())
    }

    @Test fun failuresAndDriftBlock() = withProject { sshd ->
        sshd.push("feature", "echo bad > ui.txt; echo note > note.txt")
        open("feature")
        val failed = run()
        assertEquals(mapOf("unit" to StageStatus.PASSED, "ui" to StageStatus.FAILED), failed.statuses())
        assertEquals(1, failed.results[1].exitCode)
        assertEquals("bad", failed.results[1].output)
        assertEquals("Failed: Browser", failed.blocker())
        // The failed check was optional. Now it can no longer be left out for this revision, not even after a restart.
        vm = ChecksViewModel(app)
        open("feature")
        vm.toggle("app", "ui")
        assertTrue("ui" in state.details!!.selected)
        vm.choose("app", CheckLevel.SKIP)
        vm.run("app")
        assertNull("refused", state.running)

        // New commits after the choice: nothing runs until the owner has seen them.
        open("feature")
        sshd.push("feature", "echo good > ui.txt")
        val drifted = run()
        assertEquals("feature changed. Choose the checks again.", drifted.blocker())
        assertTrue(drifted.results.none { it.passed })
        open("feature")
        assertEquals(setOf("unit"), state.details!!.assessment.required)
        run()
        assertNull(state.runs.first().blocker())
        // New commits while the checks run.
        sshd.push("slow", "echo 'cd ~/other && git commit -q --allow-empty -m new && git push -q origin slow' > unit.sh")
        sshd.shell("git config --global user.name t; git config --global user.email t@example.org")
        open("slow")
        assertEquals("slow changed. Choose the checks again.", run().blocker())
    }

    @Test fun riskDecidesWhatCanBeSkipped() = withProject { sshd ->
        sshd.push("documentation", "mkdir docs; echo text > docs/a.txt")
        assertEquals(CheckLevel.SKIP, open("documentation").assessment.recommended)
        vm.choose("app", CheckLevel.SKIP)
        val skipped = run()
        assertEquals("skipped is not passed", setOf(StageStatus.SKIPPED), skipped.statuses().values.toSet())
        assertEquals("Skip", skipped.level)
        assertTrue(skipped.rationale, skipped.rationale.contains("low-risk"))
        assertNull(skipped.blocker())
        sshd.push("documentation", "echo more > code.sh")
        open("documentation")
        assertNotNull("a skip does not carry over to new commits", state.runs.first().blocker())

        sshd.push("risky", "mkdir risky; echo x > risky/a; mkdir docs; echo text > docs/a.txt")
        open("risky")
        vm.choose("app", CheckLevel.SKIP)
        assertEquals("Required: Unit, Browser", state.details!!.assessment.refusal(state.details!!.selected))
        vm.run("app")
        assertNull(state.running)

        // A branch cannot loosen the rules it is checked with.
        sshd.push("loose", "sed -i 's/\"required\": true/\"required\": false/; s#docs/\\*\\*#**#' .pocketdev/checks.json; echo x > code.sh")
        assertEquals(setOf("unit", "ui"), open("loose").assessment.required)

        sshd.push("optional", "echo 'good good' > ui.txt")
        open("optional")
        vm.choose("app", CheckLevel.QUICK)
        vm.setReason("app", "Looked at it myself")
        val partly = run()
        assertEquals(mapOf("unit" to StageStatus.PASSED, "ui" to StageStatus.SKIPPED), partly.statuses())
        assertTrue(partly.rationale, partly.rationale.endsWith("The owner left out recommended checks. Looked at it myself"))
        assertNull(partly.blocker())
    }

    @Test fun conflictsStopAndUnusableRulesAreExplained() = withProject { sshd ->
        sshd.push("conflict", "echo theirs > ui.txt")
        sshd.push("long", "echo 'sleep 60' > unit.sh")
        sshd.push("main", "echo ours > ui.txt")
        open("conflict")
        assertEquals("The branch conflicts with main. Merge main into it first.", run().blocker())

        open("long")
        vm.run("app")
        await("start") { state.running?.results?.any { it.status == StageStatus.RUNNING } == true }
        vm.stop("app")
        await("stop") { state.running == null }
        assertEquals("Stopped", state.runs.first().blocker())
        assertEquals(mapOf("unit" to StageStatus.CANCELLED, "ui" to StageStatus.SKIPPED), state.runs.first().statuses())

        sshd.push("main", "echo '{\"version\": 1}' > .pocketdev/checks.json")
        vm.open("app", state.candidates.first { it.branch == "long" })
        await("details") { !state.loading }
        assertTrue(state.error, state.error!!.contains("checks"))
    }

    @Test fun projectButtonsStandInForMissingRules() = withProject(rules = null) { sshd ->
        sshd.push("feature", "echo more >> ui.txt")
        val details = open("feature")
        assertFalse(details.fromRepository)
        assertEquals(setOf("test", "build"), details.assessment.required)
        val run = run()
        assertEquals("unit ran", run.results.first { it.id == "test" }.output)
        assertEquals("a copy is not called app", StageStatus.FAILED, run.statuses()["build"])
        // The first rules come with a branch and need everything.
        sshd.push("rules", "mkdir -p .pocketdev; echo '{\"version\": 1, \"checks\": [{\"id\": \"unit\", \"command\": \"sh unit.sh\"}]}' > .pocketdev/checks.json")
        val first = open("rules")
        assertTrue(first.fromRepository && first.firstRules)
        assertEquals(setOf("unit"), first.assessment.required)
        assertEquals(StageStatus.PASSED, run().statuses()["unit"])
        assertNull(state.runs.first().blocker())
    }
}
