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
        val deadline = System.nanoTime() + 90_000_000_000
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

    /** A stand-in for GitHub: gh keeps one pull request in files and merges with real Git. */
    private fun LocalSshd.pullRequest(branch: String) {
        val tools = File(home, "tools").apply { mkdirs() }
        File(home, ".bash_profile").writeText("export PATH=\"${tools.path}:/usr/bin:/bin\"\n")
        File(home, ".profile").writeText("export PATH=\"${tools.path}:/usr/bin:/bin\"\n")
        File(home, "pr").apply { mkdirs() }.also {
            mapOf("state" to "OPEN", "draft" to "true", "merge" to "CLEAN", "review" to "", "checks" to "", "commit" to "null").forEach { (name, value) -> File(it, name).writeText(value) }
        }
        File(tools, "gh").apply {
            writeText(
                """
                #!/bin/bash
                cd ~/pr; echo "@*" >> log
                head="@(git -C ../app.git rev-parse refs/heads/$branch)"
                case "@1 @2" in
                  "pr list") [ ! -e none ] || { echo "[]"; exit 0; }; echo "[{\"number\":7,\"title\":\"A change\",\"headRefName\":\"$branch\",\"headRefOid\":\"@head\",\"baseRefName\":\"main\",\"isDraft\":@(cat draft),\"isCrossRepository\":false}]" ;;
                  "pr view") echo "{\"number\":7,\"state\":\"@(cat state)\",\"isDraft\":@(cat draft),\"headRefOid\":\"@head\",\"baseRefName\":\"main\",\"mergeStateStatus\":\"@(cat merge)\",\"reviewDecision\":\"@(cat review)\",\"statusCheckRollup\":[@(cat checks)],\"mergeCommit\":@(cat commit)}" ;;
                  "repo view") echo '{"mergeCommitAllowed":true,"squashMergeAllowed":true,"rebaseMergeAllowed":false,"viewerDefaultMergeMethod":"MERGE"}' ;;
                  "pr create") rm none ;;
                  "pr ready") echo false > draft ;;
                  "pr merge")
                    [ ! -e before ] || sh ./before
                    [ ! -e refuse ] || { echo 'GraphQL: You are not authorized to merge' >&2; exit 1; }
                    head="@(git -C ../app.git rev-parse refs/heads/$branch)"
                    case "@*" in *"--match-head-commit @head"*) ;; *) echo 'Head branch was modified' >&2; exit 1 ;; esac
                    rm -rf ../hub; git clone -q ../app.git ../hub; cd ../hub
                    git -c user.name=t -c user.email=t@example.org merge -q --no-ff -m merged "@head" && git push -q origin main || exit 1
                    echo "{\"oid\":\"@(git rev-parse HEAD)\"}" > ../pr/commit; echo MERGED > ../pr/state
                    [ ! -e ../pr/drop ] || { echo 'connection lost' >&2; exit 1; } ;;
                  *) exit 1 ;;
                esac
                """.trimIndent().replace("@", "$") + "\n",
            )
            setExecutable(true, false)
        }
        ProjectConfigRepository(app).upsert(ProjectConfig("app", "$home/app", "sh unit.sh", "true", id = "app", githubRepository = "me/app"))
    }

    private fun LocalSshd.set(name: String, value: String) = File(home, "pr/$name").writeText(value)
    private fun LocalSshd.merges() = File(home, "pr/log").readLines().count { it.startsWith("pr merge") }
    private fun LocalSshd.main() = shell("git -C app.git rev-parse main")
    private val gate get() = state.details!!.mergeBlocker(state.runOf(state.details!!.revision.branch))

    /** Presses Merge and waits. */
    private fun merge() {
        vm.merge("app")
        await("merge") { !state.loading }
    }

    /** #261: from the overview to a merge, also without a pull request at first. */
    @Test fun aBranchGetsItsPullRequestAfterTheChecks() = withProject { sshd ->
        sshd.push("feature", "echo 'good news' > ui.txt")
        sshd.pullRequest("feature")
        sshd.set("none", "")
        sshd.set("draft", "false")
        vm.openBranch("app", "feature")
        await("details") { !state.loading && state.details != null }
        assertTrue(state.details!!.canOpenPullRequest)
        fun created() = File(sshd.home, "pr/log").readLines().filter { it.startsWith("pr create") }
        vm.createPullRequest("app")
        assertEquals("not before the checks", false to emptyList<String>(), state.loading to created())
        run()
        assertEquals("Only pull requests can be merged here", gate)
        vm.createPullRequest("app")
        await("pull request") { !state.loading }
        assertNull(state.error)
        assertEquals(listOf("pr create --repo me/app --head feature --base main --title change --body "), created())
        assertEquals(7 to false, state.details!!.candidate.pullRequest to state.details!!.canOpenPullRequest)
        assertNull("the checks still count: $state", gate)
        merge()
        assertNotNull(state.runs.first().merged)

        vm.openBranch("app", "gone")
        await("error") { !state.loading }
        assertEquals("The branch gone was not found on origin.", state.error)
    }

    @Test fun onlyWhatWasCheckedIsMerged() = withProject { sshd ->
        sshd.push("feature", "echo 'good news' > ui.txt")
        sshd.pullRequest("feature")
        val before = sshd.main()
        open("feature")
        assertEquals("Not checked yet", gate)
        vm.toggle("app", "ui")
        val partly = run()
        assertEquals(StageStatus.SKIPPED, partly.statuses()["ui"])
        assertEquals("The pull request is a draft", gate)
        merge()
        vm.markReady("app")
        await("ready") { !state.loading }
        assertNull("$state", gate)

        // Something changes between the owner's look and the tap.
        for ((name, value, reason) in listOf(
            Triple("review", "REVIEW_REQUIRED", "A required review is missing"), Triple("merge", "BLOCKED", "The branch protection on GitHub does not allow this merge yet"),
            Triple("checks", """{"name":"scan","status":"COMPLETED","conclusion":"FAILURE"}""", "Failed on GitHub: scan"),
        )) {
            open("feature")
            val usual = File(sshd.home, "pr/$name").readText()
            sshd.set(name, value)
            merge()
            assertEquals("$reason. Nothing was merged.", state.error)
            sshd.set(name, usual)
        }
        open("feature")
        sshd.push("main", "echo more > more.txt")
        merge()
        assertEquals("A branch changed. Nothing was merged.", state.error)
        assertEquals("main changed after the checks", gate)
        assertEquals("nothing reached GitHub", 0, sshd.merges())

        // A failed check blocks, also one that is optional.
        sshd.push("feature", "echo bad > ui.txt")
        open("feature")
        run()
        assertEquals("Failed: Browser", gate)
        merge()
        assertEquals(0, sshd.merges())
        sshd.push("feature", "echo good again > ui.txt")
        open("feature")
        assertEquals("feature changed after the checks", state.details!!.mergeBlocker(state.runs.first()))
        run()
        assertNull(gate)

        // A commit that arrives in the last moment is refused by GitHub, and so is a missing right.
        val main = sshd.main()
        assertNotEquals(before, main)
        sshd.set("refuse", "")
        merge()
        assertTrue(state.error, state.error!!.contains("not authorized"))
        File(sshd.home, "pr/refuse").delete()
        assertEquals(main, sshd.main())

        open("feature")
        merge()
        assertNull(state.error)
        val run = state.runs.first { it.merged != null }
        assertEquals(sshd.main(), run.merged!!.commit)
        assertEquals(true, run.merged!!.asChecked)
        assertEquals(7 to "A change", run.pullRequest to run.title)
        assertNull(state.details)
        assertTrue(state.candidates.none { it.branch == "feature" })
        assertEquals("the project folder is not switched or updated", "main", sshd.shell("cd app; git branch --show-current"))
        assertEquals(before, sshd.shell("cd app; git rev-parse HEAD"))
        // The record survives a restart and new runs of a branch with the same name.
        vm = ChecksViewModel(app)
        sshd.push("feature", "echo x > x.txt")
        sshd.set("state", "OPEN")
        open("feature")
        run()
        assertEquals(1, state.runs.count { it.merged != null })
        assertEquals(2, state.runs.count { it.revision.branch == "feature" })
    }

    @Test fun lostAnswersAndLateChangesAreReportedAsTheyAre() = withProject { sshd ->
        sshd.push("feature", "echo 'good news' > ui.txt")
        sshd.pullRequest("feature")
        sshd.set("draft", "false")
        open("feature")
        run()
        // The head moves right before GitHub merges.
        sshd.set("before", "rm -rf ../late; git clone -q -b feature ../app.git ../late; cd ../late; git -c user.name=t -c user.email=t@example.org commit -q --allow-empty -m late; git push -q origin feature")
        val main = sshd.main()
        merge()
        assertTrue(state.error, state.error!!.contains("Head branch was modified"))
        assertEquals(main, sshd.main())
        File(sshd.home, "pr/before").delete()

        // The target moves right before GitHub merges: that cannot be prevented, so it has to be visible.
        open("feature")
        run()
        sshd.set("before", "rm -rf ../late; git clone -q ../app.git ../late; cd ../late; echo late > late.txt; git add -A; git -c user.name=t -c user.email=t@example.org commit -q -m late; git push -q origin main")
        // The answer of gh is lost, although the merge happened.
        sshd.set("drop", "")
        merge()
        assertNull(state.error)
        val merged = state.runs.first { it.merged != null }.merged!!
        assertEquals(sshd.main(), merged.commit)
        assertEquals(false, merged.asChecked)
    }
}
