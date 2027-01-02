package de.fgna.pocketdev.overview

import com.google.gson.Gson
import de.fgna.pocketdev.workflow.ApkEvidence
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.ScriptApp
import de.fgna.pocketdev.workflow.ApkWorkflowScripts
import de.fgna.pocketdev.workflow.Revision
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The probe runs on real Git checkouts. */
class ProjectOverviewTest {
    private val root: File = Files.createTempDirectory("pocketdev-overview").toFile()
    private val tools = File(root, "tools").apply { mkdirs() }
    private val app = File(root, "it's an app")

    @After fun clean() { root.deleteRecursively() }
    @Test fun onlyBlockedBranchesOfferAgentDraftsAndOnlyCleanBranchesCanSwitch() {
        fun help(p: ProjectProbe) = ProjectSteps.of(p, false, "", ApkEvidence(), InstalledApp.NoPackage).sync.help
        val current = ProjectProbe(ProjectProbe.State.OK, main = "trunk", branch = "feature")
        assertNull(help(current))
        val diverged = current.copy(behind = 1, ahead = 2)
        val conflict = diverged.copy(own = ProjectProbe.OwnCommits(conflicts = listOf("bad'; exit 1; #")))
        for (probe in listOf(diverged, conflict, current.copy(unfinished = true))) {
            val help = requireNotNull(help(probe))
            for ((agent, command) in listOf("claude" to help.claude, "codex" to help.codex)) {
                val task = run("$agent() { test \"\$#\" = 1 && echo \"\$1\"; }; $command")
                for (part in listOf("origin/trunk", "Keep our changes", "Never discard local edits", "Run the project tests", "Do not push or merge"))
                    assertEquals(true, part in task)
            }
        }
        assertNull(help(conflict.copy(dirty = true))!!.switchCommand)
        assertNull(help(conflict.copy(unfinished = true))!!.switchCommand)
        assertNull(help(diverged.copy(branch = "trunk"))!!.switchCommand)
        assertNull(help(diverged.copy(branch = ""))!!.switchCommand)
        val unsafe = help(conflict.copy(main = "a'; exit 1; #"))!!
        assertNull(unsafe.switchCommand)
        assertEquals(false, "exit" in unsafe.claude)
    }

    @Test fun preparingASwitchLeavesTheCheckoutAloneAndSendingItKeepsTheBranch() {
        prepare("trunk")
        git("git switch -qc feature && echo mine > file && git commit -qam mine")
        val own = git("git rev-parse HEAD")
        val p = ProjectProbe(ProjectProbe.State.OK, main = "trunk", branch = "feature", ahead = 1, behind = 1)
        val command = ProjectSteps.of(p, false, "", ApkEvidence(), InstalledApp.NoPackage).sync.help!!.switchCommand!!
        assertEquals("feature", git("git branch --show-current"))
        git(command)
        assertEquals("trunk", git("git branch --show-current"))
        assertEquals(own, git("git rev-parse feature"))
    }


    private fun run(script: String, shell: String = "bash", directory: File = root): String {
        val process = ProcessBuilder(shell, "-c", script).directory(directory).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                putAll(mapOf("PATH" to "$tools:/usr/bin:/bin", "HOME" to root.path))
                for (role in listOf("AUTHOR", "COMMITTER")) putAll(mapOf("GIT_${role}_NAME" to "t", "GIT_${role}_EMAIL" to "t@example.org"))
            }
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "$script\n$output" }
        return output
    }

    private fun git(script: String) = run(script, directory = app).trim()

    private fun prepare(main: String = "main") {
        run("git init -q --bare -b $main origin.git; git clone -q origin.git \"it's an app\"; git clone -q origin.git other")
        git("echo one > file; git add .; git commit -q -m one; git push -q -u origin HEAD")
    }

    private fun publish(name: String) = run("cd other && git pull -q && echo x > $name && git add . && git commit -q -m x && git push -q")

    private fun probe(path: String = app.path, android: Boolean = false, repository: String? = null): ProjectProbe {
        val script = ProjectProbeScript.build(listOf(ProjectProbeScript.Request("id", path, android, "", repository)))
        return listOf("bash", "dash").map { ProjectProbeScript.probe(ProjectProbeScript.reports(run(script, it)).getValue("id")) }
            .also { assertEquals(it[0], it[1]) }.first()
    }

    private fun sync(probe: ProjectProbe) = ProjectSteps.of(probe, false, "", ApkEvidence(), InstalledApp.NoPackage).let { it.status to it.sync.text }

    private fun pull(number: Int, title: String, merged: Boolean = true, base: String = "main", repository: String = "example/weather-app") = mapOf(
        "number" to number, "title" to title, "merged" to merged, "baseRefName" to base,
        "repository" to mapOf("nameWithOwner" to repository),
    )

    /** Execute the real gh jq filter against an API fixture, without an account or network. */
    private fun incomingAnswer(vararg commits: Pair<String, List<Map<String, Any>>>, fail: Boolean = false) {
        val repository = mapOf("nameWithOwner" to "example/weather-app", "ref" to mapOf("name" to "main")) +
            commits.associate { (sha, pulls) -> "c$sha" to mapOf("associatedPullRequests" to mapOf("nodes" to pulls)) }
        File(root, "incoming.json").writeText(Gson().toJson(mapOf("data" to mapOf("repository" to repository))))
        File(tools, "gh").apply {
            writeText("""
                #!/bin/bash
                case "${'$'}1 ${'$'}2" in
                  'api graphql')
                    case "${'$'}*" in
                      *associatedPullRequests*)
                        printf '%s\n' "${'$'}@" > '$root/incoming-arguments'
                        jq -r "${'$'}{@: -1}" '$root/incoming.json'
                        exit ${if (fail) 1 else 0} ;;
                      *) echo 'counts:3 0' ;;
                    esac ;;
                esac
            """.trimIndent() + "\n")
            setExecutable(true)
        }
    }

    @Test fun incomingCommitsNameTheirMergedPullRequestWithoutChangingSync() {
        prepare()
        val head = git("git rev-parse HEAD")
        publish("a")
        val upstream = run("git -C other rev-parse HEAD").trim()
        val title = "Fix \"rain\" & snow\nstate:OFFLINE · 雨 · POCKETDEV_PROJECT:example · POCKETDEV_PROJECT_END"
        incomingAnswer(upstream to listOf(pull(12, title), pull(99, "Still open", merged = false),
            pull(98, "Another base", base = "release"), pull(97, "Another repository", repository = "example/other")))
        val before = git("git rev-parse HEAD; git for-each-ref; git status --porcelain; sha256sum .git/index; ls .git")
        val found = probe(repository = "example/weather-app")
        assertEquals(listOf(IncomingPullRequest(12, title)), found.incomingPullRequests)
        assertEquals(ProjectProbe.State.OK, found.state)
        assertEquals(OverviewStatus.SYNC to "1 commit of origin/main missing", sync(found))
        assertEquals(before, git("git rev-parse HEAD; git for-each-ref; git status --porcelain; sha256sum .git/index; ls .git"))
        val arguments = File(root, "incoming-arguments").readText()
        assertEquals(true, "owner=example" in arguments && "name=weather-app" in arguments)
        assertEquals(true, "c$upstream:object" in arguments)
        assertEquals(false, "c$head:object" in arguments)
        incomingAnswer(upstream to listOf(pull(12, "Updated title")))
        assertEquals(listOf(IncomingPullRequest(12, "Updated title")), probe(repository = "example/weather-app").incomingPullRequests)
        git("git pull -q")
        File(root, "incoming-arguments").delete()
        assertEquals(emptyList<IncomingPullRequest>(), probe(repository = "example/weather-app").incomingPullRequests)
        assertEquals(false, File(root, "incoming-arguments").exists())
    }

    @Test fun incomingPullRequestsAreDeduplicatedAcrossAllMissingCommits() {
        prepare()
        publish("a")
        val first = run("git -C other rev-parse HEAD").trim()
        publish("b")
        val second = run("git -C other rev-parse HEAD").trim()
        incomingAnswer(second to listOf(pull(13, "Forecast"), pull(12, "Rain")), first to listOf(pull(12, "Rain")))
        assertEquals(listOf(IncomingPullRequest(13, "Forecast"), IncomingPullRequest(12, "Rain")),
            probe(repository = "example/weather-app").incomingPullRequests)
        val arguments = File(root, "incoming-arguments").readText()
        for (sha in listOf(first, second)) assertEquals(true, "c$sha:object" in arguments)
    }

    @Test fun directCommitsKeepTheirCommitSummaryWithoutAnInventedPullRequest() {
        prepare()
        publish("a")
        val upstream = run("git -C other rev-parse HEAD").trim()
        incomingAnswer(upstream to emptyList())
        val found = probe(repository = "example/weather-app")
        assertEquals(emptyList<IncomingPullRequest>(), found.incomingPullRequests)
        assertEquals(OverviewStatus.SYNC to "1 commit of origin/main missing", sync(found))
        assertEquals(3, found.pullRequests) // Open PR counts are not incoming changes.
    }

    @Test fun unavailableIncomingMetadataDoesNotHideCommitsOrReuseAnOldAssociation() {
        prepare()
        publish("a")
        val upstream = run("git -C other rev-parse HEAD").trim()
        incomingAnswer(upstream to listOf(pull(12, "Rain")))
        assertEquals(1, probe(repository = "example/weather-app").incomingPullRequests.size)
        incomingAnswer(upstream to listOf(pull(12, "Rain")), fail = true)
        for (found in listOf(probe(repository = "example/weather-app"), probe())) {
            assertEquals(emptyList<IncomingPullRequest>(), found.incomingPullRequests)
            assertEquals(OverviewStatus.SYNC to "1 commit of origin/main missing", sync(found))
        }
        File(tools, "gh").delete()
        assertEquals(emptyList<IncomingPullRequest>(), probe(repository = "example/weather-app").incomingPullRequests)
    }

    @Test fun aRefreshReportsTheDistanceToMainAndChangesNothing() {
        prepare()
        val first = git("git rev-parse HEAD")
        assertEquals(OverviewStatus.CURRENT to "Contains origin/main ${first.take(7)}", sync(probe()))
        assertEquals(git("git log -1 --format=%ct").toLong() * 1000, probe().upstreamAtMs)
        publish("a"); publish("b")
        git("echo edit >> file; echo new > untracked")
        fun local() = git("git rev-parse HEAD; git branch --show-current; git status --porcelain; cat file; sha256sum .git/index; git for-each-ref; ls .git")
        val before = local()
        assertEquals(OverviewStatus.SYNC to "2 commits of origin/main missing · local edits in file and more", sync(probe()))
        assertEquals(before, local())
        git("rm untracked; git commit -q -am own")
        assertEquals(OverviewStatus.BLOCKED to "Diverged from origin/main: 2 commits missing, 1 own", sync(probe()))
        git("git fetch -q; git merge -q -m merge origin/main; git checkout -q -b feature")
        assertEquals(OverviewStatus.CURRENT, sync(probe()).first)
        assertEquals(" · 2 commits ahead · on feature", sync(probe()).second.substring("Contains origin/main 1234567".length))
        git("git checkout -q --detach")
        assertEquals("", probe().branch)
        git("git checkout -q main; echo clash > a; git commit -q -am clash; git checkout -q -b side HEAD~1; echo other > a; git commit -q -am side; git merge main >/dev/null 2>&1; true")
        assertEquals(OverviewStatus.BLOCKED to "A merge or rebase is not finished · on side", sync(probe()))
    }

    /** #261: an open branch comes with the one thing that makes sense next. */
    @Test fun aBranchBehindMainComesWithItsNextStep() {
        prepare()
        git("git checkout -q -b feature; echo own > own; git add .; git commit -q -m own")
        publish("a")
        fun next(repository: String? = null) = ProjectSteps.of(probe(repository = repository), true, "", ApkEvidence(), InstalledApp.NoPackage).let { steps ->
            assertEquals(steps.branch?.next ?: Suggestion.NONE, ProjectOverview("p", "p", "s", true, steps).suggestion())
            Triple(steps.status, steps.branch?.next, steps.sync.text)
        }
        fun local() = git("git rev-parse HEAD; git status --porcelain; sha256sum .git/index; git for-each-ref; ls .git")
        val before = local()
        assertEquals(Triple(OverviewStatus.BRANCH, Suggestion.PUSH_BRANCH, "feature is not pushed yet · 1 commit of origin/main missing"), next())
        assertEquals(before, local())
        git("git push -q origin feature")
        assertEquals(Triple(OverviewStatus.BRANCH, Suggestion.CHECK_BRANCH, "feature is not merged yet · 1 commit of origin/main missing"), next())
        git("echo more > own; git commit -q -am more")
        assertEquals(Suggestion.PUSH_BRANCH, next().second)

        // Somebody else pushed to the branch: a push would fail.
        git("git push -q origin feature; git reset -q --hard HEAD~1; echo different > own; git commit -q -am different")
        assertEquals(OverviewStatus.BLOCKED to null, next().let { it.first to it.second })
        git("git push -q -f origin feature")

        // gh knows the pull request, also one that was merged with later changes to the same file.
        val head = git("git rev-parse HEAD")
        fun pulls(line: String) = File(tools, "gh").apply { writeText("#!/bin/bash\ncase \"\$1 \$2\" in 'pr list') echo \"\$@\" > '$root/arguments'; echo '$line';; esac\n"); setExecutable(true) }
        pulls("OPEN 12 $head")
        assertEquals("feature is not merged yet · pull request #12 · 1 commit of origin/main missing", next("me/app").third)
        assertEquals(true, File(root, "arguments").readText().startsWith("pr list --repo me/app --head feature --base main --state all"))
        run("cd other && git pull -q && echo later > own && git add . && git commit -q -m later && git push -q")
        assertEquals(Triple(OverviewStatus.BLOCKED, null, "feature conflicts with origin/main in own · pull request #12"), next("me/app"))
        pulls("MERGED 12 $head")
        assertEquals(Triple(OverviewStatus.BRANCH, Suggestion.PULL, "feature is already in origin/main"), next("me/app"))
        git("echo new > new; git add .; git commit -q -m new")
        assertEquals("a commit after the merge is not in main", null, next("me/app").second)
    }

    @Test fun localEditsInTheWayOfNewCommitsOfferToSetThemAside() {
        prepare()
        publish("wrapper"); publish("file")
        fun steps(android: Boolean) = ProjectSteps.of(probe(), android, "", ApkEvidence(), InstalledApp.NoPackage)
        git("echo mine > other")
        assertEquals("Other files are not in the way.", OverviewStatus.SYNC, steps(true).status)
        git("echo x > wrapper")
        assertEquals("Get APK goes on with the same contents.", OverviewStatus.SYNC, steps(true).status)
        assertEquals("A plain pull does not.", OverviewStatus.BLOCKED, steps(false).status)
        git("echo generated > wrapper; echo edit > file")
        val before = git("git status --porcelain; sha256sum .git/index")
        val blocked = steps(true)
        assertEquals("Local edits in file, wrapper are in the way of 2 new commits", blocked.sync.text)
        assertEquals(Suggestion.NONE, ProjectOverview("p", "p", "s", true, blocked).suggestion())
        assertEquals(before, git("git status --porcelain; sha256sum .git/index"))
        git(requireNotNull(blocked.sync.help?.setAsideCommand))
        assertEquals(OverviewStatus.CURRENT, steps(false).status)
        assertEquals("edit", git("git show stash@{0}:file"))
        assertEquals("generated", git("git show stash@{0}^3:wrapper"))
        // Own commits need more than that.
        git("git checkout -q HEAD~1; git switch -q -C main; echo own > own; git add own; git commit -q -m own; echo edit > file")
        assertNull(steps(true).sync.help!!.setAsideCommand)
    }

    @Test fun aSquashMergeIsRecognizedWithoutGitHub() {
        prepare()
        git("git checkout -q -b feature; echo own > own; git add .; git commit -q -m own; echo two > own; git commit -q -am two; git push -q origin feature")
        run("cd other && git pull -q && git merge -q --squash origin/feature && git commit -q -m squashed && git push -q")
        assertEquals("feature is already in origin/main", sync(probe()).second)
        // Own commits on main itself, or without a branch, need a decision.
        git("git checkout -q main; echo x > x; git add .; git commit -q -m x")
        assertEquals(OverviewStatus.BLOCKED, sync(probe()).first)
        git("git checkout -q --detach")
        assertEquals(OverviewStatus.BLOCKED, sync(probe()).first)
    }

    @Test fun aBuildWithTheSameLocalEditsIsCurrent() {
        prepare()
        publish("a")
        git("git pull -q; echo 'it is' > \"new file\"")
        fun built() = listOf("bash", "dash").map { ApkWorkflowScripts.parseFingerprint(run(ApkWorkflowScripts.fingerprint(app.path, ""), it)).revision!! }
            .also { assertEquals(it[0], it[1]) }.first()
        val revision = built()
        fun build() = steps(probe().copy(apks = mapOf("app.apk" to "new")), InstalledApp.Found("new"), "new" to revision)
        val short = revision.commit.take(7)
        assertEquals("Contains origin/main $short · local edits in \"new file\"", build().sync.text)
        assertEquals(Step(StepState.CURRENT, "Built from $short with the local edits"), build().build)
        assertEquals(OverviewStatus.CURRENT, build().status)
        git("echo more >> \"new file\"")
        assertEquals(Step(StepState.PENDING, "Built from $short, the local edits have changed since"), build().build)
        git("rm \"new file\"; echo x >> file")
        assertEquals(StepState.PENDING, build().build.state)
        git("git checkout -q file")
        assertEquals("Without the edits, the build is outdated too", StepState.PENDING, build().build.state)
        assertEquals(null, built().edits)
        // An APK built before the edits proves nothing about them.
        val clean = built()
        git("echo x >> file")
        assertEquals(StepState.UNKNOWN, steps(probe().copy(apks = mapOf("app.apk" to "new")), InstalledApp.Found("new"), "new" to clean).build.state)
    }

    @Test fun aServerScriptOnMainIsFoundBeforeThePull() {
        prepare()
        fun found() = listOf("bash", "dash").map { ProjectProbeScript.probe(ProjectProbeScript.reports(run(ProjectProbeScript.build(listOf(ProjectProbeScript.Request("id", app.path, false, "", null))), it)).getValue("id")).serverScript }
        assertEquals(listOf(false, false), found())
        // Only what is on main counts, because main is what the button puts into service.
        git("mkdir .pocketdev; echo true > .pocketdev/server-update.sh")
        assertEquals(listOf(false, false), found())
        git("rm -r .pocketdev")
        run("cd other && git pull -q && mkdir -p .pocketdev && echo true > .pocketdev/server-update.sh && git add . && git commit -q -m script && git push -q")
        assertEquals(listOf(true, true), found())
    }

    /** #471 */
    @Test fun aRestartScriptIsFoundInTheCheckoutItself() {
        prepare()
        fun found() = listOf("bash", "dash").map { ProjectProbeScript.probe(ProjectProbeScript.reports(run(ProjectProbeScript.build(listOf(ProjectProbeScript.Request("id", app.path, false, "", null))), it)).getValue("id")).restartScript }
        assertEquals(listOf(false, false), found())
        git("mkdir .pocketdev; echo true > .pocketdev/server-restart.sh")
        assertEquals(listOf(true, true), found())
    }

    @Test fun aServerPartAndAnAppAreComparedByWhatChanged() {
        prepare()
        git("mkdir android; echo one > android/app; git add .; git commit -q -m app; git push -q")
        val first = git("git rev-parse HEAD")
        fun revision() = listOf("bash", "dash").map { ApkWorkflowScripts.parseFingerprint(run(ApkWorkflowScripts.fingerprint(app.path, "", "android"), it), "android").revision!! }
            .also { assertEquals(it[0], it[1]) }.first()
        val built = revision()
        fun steps(deployed: String?, revision: Revision = built, folder: String = "android"): ProjectSteps {
            val script = ProjectProbeScript.build(listOf(ProjectProbeScript.Request("id", app.path, true, "", null, folder, listOf(first, "0".repeat(40)))))
            val probe = listOf("bash", "dash").map { ProjectProbeScript.probe(ProjectProbeScript.reports(run(script, it)).getValue("id")) }.also { assertEquals(it[0], it[1]) }.first()
            return ProjectSteps.of(probe.copy(apks = mapOf("app.apk" to "new")), true, "", ApkEvidence(revisions = mapOf("new" to revision)), InstalledApp.Found("new"), ServerPart(deployed))
        }
        fun next(steps: ProjectSteps) = ProjectOverview("p", "p", "s", true, steps).suggestion()
        assertEquals(OverviewStatus.CURRENT, steps(first).status)
        assertEquals(StepState.UNKNOWN to Suggestion.UPDATE_SERVER, steps(null).let { it.server!!.state to next(it) })

        // Only the game changed: the server needs it, the app does not.
        publish("game"); publish("level")
        val game = steps(first)
        assertEquals(Step(StepState.PENDING, "Running ${first.take(7)}, 2 new commits"), game.server)
        assertEquals(Step(StepState.CURRENT, "Built from ${first.take(7)}, no changes in android since"), game.build)
        assertEquals(OverviewStatus.SERVER to Suggestion.UPDATE_SERVER, game.status to next(game))
        assertEquals("Without an app folder every commit counts", StepState.PENDING, steps(first, folder = "").build.state)
        assertEquals(Suggestion.PULL, next(game.copy(server = null)))
        git("git pull -q")
        val updated = steps(git("git rev-parse HEAD"))
        assertEquals(OverviewStatus.CURRENT to Suggestion.NONE, updated.status to next(updated))
        assertEquals(StepState.PENDING, steps("0".repeat(40)).server!!.state)

        // Local edits count only inside the app folder.
        git("echo x > notes; echo y >> file")
        assertEquals(StepState.CURRENT, steps(first).build.state)
        git("echo edit >> android/app")
        assertEquals(StepState.PENDING, steps(first).build.state)
        assertEquals(StepState.CURRENT, steps(first, revision()).build.let { if (it.text.startsWith("Built from")) it.state else null })
        git("git checkout -q .")

        run("cd other && git pull -q && echo two > android/app && git commit -q -am app && git push -q")
        git("git pull -q")
        val app = steps(git("git rev-parse HEAD"))
        assertEquals(Step(StepState.PENDING, "Installed from ${first.take(7)}, android has changed since"), app.install)
        assertEquals(OverviewStatus.BUILD to Suggestion.GET_APK, app.status to next(app))
    }

    @Test fun manyProjectsAreCheckedAtOnceAndReportedSeparately() {
        prepare()
        publish("a")
        run("for n in 1 2 3 4 5 6; do git clone -q origin.git copy${'$'}n; done")
        // Several entries for one checkout must not disturb each other either.
        val paths = (1..6).map { "$root/copy$it" } + app.path + app.path + "$root/none"
        val script = ProjectProbeScript.build(paths.mapIndexed { index, path -> ProjectProbeScript.Request("p$index", path, index % 2 == 0, "", null) })
        for (shell in listOf("bash", "dash")) {
            val reports = ProjectProbeScript.reports(run("export TMPDIR='$tools'\n$script", shell)).mapValues { ProjectProbeScript.probe(it.value) }
            assertEquals(paths.indices.map { "p$it" }, reports.keys.toList())
            for (index in 0..5) assertEquals(0, reports.getValue("p$index").behind)
            for (index in 6..7) assertEquals(1, reports.getValue("p$index").behind)
            assertEquals(ProjectProbe.State.MISSING, reports.getValue("p8").state)
            assertEquals("temporary files remain", 0, tools.list()!!.size)
        }
    }

    @Test fun onlyTheAndroidPluginMakesAnApp() {
        prepare()
        assertNull(probe().androidPlugin)
        assertEquals(false, probe(android = true).androidPlugin)
        git("mkdir -p server .cache/x; echo 'plugins { id(\"java\") }' > server/build.gradle.kts; echo com.android.application > .cache/x/a.gradle")
        assertEquals(false, probe(android = true).androidPlugin)
        git("mkdir -p android/app; echo \"plugins { id 'com.android.application' }\" > android/app/build.gradle")
        assertEquals(true, probe(android = true).androidPlugin)
    }

    @Test fun anAppThatCameLaterIsRecognized() {
        prepare()
        git("mkdir -p server; echo 'plugins { id(\"java\") }' > server/build.gradle.kts; touch server/gradlew")
        assertNull("no Android app", probe().scriptApp)
        git("mkdir -p android/app; echo 'plugins { id(\"com.android.application\") }' > android/app/build.gradle.kts; touch android/gradlew")
        assertEquals(ScriptApp.GRADLE, probe().scriptApp)
        assertNull("already set up", probe(android = true).scriptApp)
    }

    @Test fun aGodotGameWithAScriptForItsAppIsRecognized() {
        prepare()
        fun preset(platform: String, path: String) = "[preset.0]\n\nname=\"$platform\"\nplatform=\"$platform\"\nexport_path=\"$path\"\n\n[preset.0.options]\n\nversion/code=4\n"
        File(app, "project.godot").writeText("config_version=5\n")
        File(app, "export_presets.cfg").writeText(preset("Web", "build/web/index.html"))
        File(app, "scripts").mkdirs()
        File(app, "scripts/a-web.sh").writeText("godot --headless --export-release Web build/web/index.html\n")
        File(app, "scripts/android.sh").writeText("godot --headless --export-release Android build/game.apk\n")
        git("git add .")
        assertNull("no Android preset", probe().scriptApp)
        File(app, "export_presets.cfg").appendText(preset("Android", "build/game.apk").replace("preset.0", "preset.1"))
        assertEquals(ScriptApp("scripts/android.sh", "", "build/game.apk"), probe().scriptApp)
        File(app, "scripts/test.sh").writeText("true\n")
        assertEquals("scripts/test.sh", probe(android = true).scriptApp!!.testScript)
        git("git rm -q --cached scripts/android.sh")
        assertNull("only the browser version is left", probe().scriptApp)
        git("mv scripts/android.sh build.sh; git add build.sh")
        assertEquals(ScriptApp("build.sh", "", "build/game.apk"), probe().scriptApp)
    }

    @Test fun aScriptThatCallsGradleElsewhereIsRecognized() {
        prepare()
        fun script(path: String, text: String) = File(app, path).apply { parentFile!!.mkdirs() }.writeText(text)
        script("android/build.sh", "cd .embedded/app\nbash gradlew testDebugUnitTest assembleDebug \\\n  -Pname=x\ncp app-debug.apk ../../dist/\n")
        assertNull("Git does not know it", probe().scriptApp)
        // Neither the server part nor a comment builds an app.
        script("server.sh", "# later: gradlew assembleDebug, app.apk\nassemble_pages\n")
        git("git add .")
        assertEquals(ScriptApp("android/build.sh"), probe().scriptApp)
        assertEquals("bash android/build.sh", ScriptApp("android/build.sh").configure(ProjectConfig("app", "/app", "", "")).let { ProjectCommandBuilder.command(it, "build") })
        // The wrapper of the embedded project is not one of this project.
        script(".embedded/app/gradlew", "")
        script("android/test.sh", "true\n")
        assertEquals(ScriptApp("android/build.sh", "android/test.sh"), probe(android = true).scriptApp)
        script("release.sh", "./gradlew assembleRelease; cp app.apk dist/\n")
        git("git add release.sh")
        assertNull("not clear which one", probe().scriptApp)
        git("git rm -q --cached release.sh")
        script("android/gradlew", "")
        assertNull("Get APK builds it anyway", probe().scriptApp)
    }

    @Test fun olderGitVersionsWorkToo() {
        prepare()
        publish("a")
        File(tools, "git").apply {
            writeText("#!/bin/bash\nfor a; do case ${'$'}a in -h) echo old; exit 129;; --write-tree) exit 129;; *write-fetch-head) echo unknown option; exit 129;; esac; done\nexec /usr/bin/git \"${'$'}@\"\n")
            setExecutable(true)
        }
        assertEquals(OverviewStatus.SYNC, sync(probe()).first)
        git("git checkout -q -b feature; echo own > own; git add .; git commit -q -m own; git push -q origin feature")
        assertEquals("The checks find out about conflicts.", "feature is not merged yet · 1 commit of origin/main missing", sync(probe()).second)
    }

    @Test fun anotherDefaultBranchIsUsedIfThereIsNoMain() {
        prepare("trunk")
        git("git remote set-head origin -a")
        assertEquals("trunk", probe().main)
        assertEquals(OverviewStatus.CURRENT, sync(probe()).first)
    }

    @Test fun failedTestsSuppressGetApkOnlyForTheSameCheckout() {
        prepare()
        val current = probe()
        val failed = Revision(current.head, clean = true)
        fun overview(probe: ProjectProbe, failure: Revision? = failed): ProjectOverview {
            val steps = ProjectSteps.of(probe, true, "", ApkEvidence(failedTests = failure), InstalledApp.NoPackage)
            return ProjectOverview("app", "App", "Server", android = true, steps = steps)
        }
        fun suggestion(probe: ProjectProbe, failure: Revision? = failed) = overview(probe, failure).suggestion()
        val blocked = overview(current)
        for (installed in listOf(null, false, true)) assertEquals(Suggestion.NONE, blocked.suggestionAfterGetApk(installed))
        assertEquals(Suggestion.NONE, blocked.copy(steps = blocked.steps!!.copy(server = Step(StepState.PENDING, "Update pending"))).suggestion())
        assertEquals(Suggestion.GET_APK, suggestion(current, null))
        assertEquals(Suggestion.NONE, suggestion(current))
        git("echo edited > file")
        val edited = probe()
        assertEquals(Suggestion.GET_APK, suggestion(edited))
        val dirtyFailure = Revision(edited.head, clean = false, edits = edited.edits)
        assertEquals(Suggestion.NONE, suggestion(edited, dirtyFailure))
        git("echo changed > file")
        assertEquals(Suggestion.GET_APK, suggestion(probe(), dirtyFailure))
        git("git add . && git commit -qm change")
        assertEquals(Suggestion.GET_APK, suggestion(probe()))
        // New commits on main are useful even before pulling them to this checkout.
        git("git push -q")
        publish("new-file")
        assertEquals(Suggestion.GET_APK, suggestion(probe()))
    }

    @Test fun failuresAreNeverGreen() {
        prepare()
        run("mkdir plain; git init -q lonely")
        assertEquals(OverviewStatus.UNKNOWN to "The project folder does not exist on the server", sync(probe("$root/none")))
        assertEquals(OverviewStatus.UNKNOWN to "Not a Git checkout", sync(probe("$root/plain")))
        assertEquals(OverviewStatus.UNKNOWN to "The checkout has no remote named origin", sync(probe("$root/lonely")))
        run("mv origin.git gone")
        assertEquals(ProjectProbe.State.OFFLINE, probe().state)
        assertEquals(OverviewStatus.UNKNOWN, sync(probe()).first)
        // A connection that broke in the middle of a project.
        assertEquals(emptyMap<String, String>(), ProjectProbeScript.reports("POCKETDEV_PROJECT:id\nstate:OK\n"))
        assertEquals(ProjectProbe.State.OFFLINE, ProjectProbeScript.probe("state:OK\n").state)
    }

    @Test fun countsComeFromTheSignedInToolAndAreOtherwiseUnknown() {
        prepare()
        val gh = File(tools, "gh")
        fun answer(script: String): Pair<Int?, Int?> {
            gh.writeText("#!/bin/bash\n$script\n")
            gh.setExecutable(true)
            return probe(repository = "me/app").let { it.pullRequests to it.issues }
        }
        fun counts(pulls: Int, issues: Int) = "echo \"\$@\" > '$root/arguments'; echo 'counts:$pulls $issues'"
        assertEquals(3 to 0, answer(counts(3, 0)))
        assertEquals(true, File(root, "arguments").readText().startsWith("api graphql -f owner=me -f name=app -f query=query(\$owner:String!"))
        assertEquals(0 to 12, answer(counts(0, 12)))
        assertEquals(null to null, answer("echo '{\"message\":\"Bad credentials\"}'; exit 1"))
        assertNull(probe().pullRequests)
    }

    /** gh has its own jq; this check of the filter needs a separate one. */
    @Test fun theFilterReadsTheAnswerOfGitHub() {
        assumeTrue("jq is not installed", listOf("/usr/bin/jq", "/bin/jq").any { File(it).canExecute() })
        prepare()
        val json = """{"data":{"repository":{"pullRequests":{"totalCount":3},"issues":{"totalCount":0}}}}"""
        File(tools, "gh").apply { writeText("#!/bin/bash\necho '$json' | jq -r \"\${@: -1}\"\n"); setExecutable(true) }
        assertEquals(3 to 0, probe(repository = "me/app").let { it.pullRequests to it.issues })
    }

    private val ok = ProjectProbe(ProjectProbe.State.OK, upstream = "c2".repeat(20), head = "c2".repeat(20), branch = "main", apks = mapOf("app.apk" to "new"))
    private val old = Revision("c1".repeat(20), true)
    private val current = Revision("c2".repeat(20), true)

    private fun steps(probe: ProjectProbe, installed: InstalledApp, vararg revisions: Pair<String, Revision>) =
        ProjectSteps.of(probe, true, "", ApkEvidence(revisions = revisions.toMap()), installed)

    @Test fun buildAndInstallNeedProvenOrigins() {
        fun assertSteps(build: StepState, install: StepState, status: OverviewStatus, steps: ProjectSteps) =
            assertEquals(steps.toString(), listOf(build, install, status), listOf(steps.build.state, steps.install.state, steps.status))
        val both = arrayOf("new" to current, "old" to old)
        assertSteps(StepState.CURRENT, StepState.CURRENT, OverviewStatus.CURRENT, steps(ok, InstalledApp.Found("new"), *both))
        assertSteps(StepState.CURRENT, StepState.PENDING, OverviewStatus.INSTALL, steps(ok, InstalledApp.Found("old"), *both))
        assertSteps(StepState.CURRENT, StepState.PENDING, OverviewStatus.INSTALL, steps(ok, InstalledApp.Missing, *both))
        assertSteps(StepState.PENDING, StepState.PENDING, OverviewStatus.BUILD, steps(ok.copy(apks = mapOf("app.apk" to "old")), InstalledApp.Found("old"), *both))
        assertSteps(StepState.PENDING, StepState.CURRENT, OverviewStatus.BUILD, steps(ok.copy(apks = emptyMap()), InstalledApp.Found("new"), *both))
        // Who installed the app is named, but does not change what is compared.
        val store = OtherInstaller("Example Store", 5)
        steps(ok, InstalledApp.Found("new", store), *both).let { assertEquals(OverviewStatus.CURRENT to store, it.status to it.install.by) }
        steps(ok, InstalledApp.Found("foreign", store), *both).let { assertEquals(OverviewStatus.UNKNOWN to store, it.status to it.install.by) }
        // Installed or built elsewhere, never downloaded, unreadable, built with local edits.
        assertSteps(StepState.CURRENT, StepState.UNKNOWN, OverviewStatus.UNKNOWN, steps(ok, InstalledApp.Found("foreign"), *both))
        assertSteps(StepState.CURRENT, StepState.UNKNOWN, OverviewStatus.UNKNOWN, steps(ok, InstalledApp.Found(null), *both))
        assertSteps(StepState.CURRENT, StepState.UNKNOWN, OverviewStatus.UNKNOWN, steps(ok, InstalledApp.NoPackage, *both))
        assertSteps(StepState.UNKNOWN, StepState.UNKNOWN, OverviewStatus.UNKNOWN, steps(ok, InstalledApp.Found("new")))
        assertSteps(StepState.UNKNOWN, StepState.UNKNOWN, OverviewStatus.UNKNOWN, steps(ok, InstalledApp.Found("new"), "new" to current.copy(clean = false)))
        assertSteps(StepState.UNKNOWN, StepState.CURRENT, OverviewStatus.UNKNOWN, steps(ok.copy(dirty = true), InstalledApp.Found("new"), *both))
        assertSteps(StepState.UNKNOWN, StepState.CURRENT, OverviewStatus.UNKNOWN, steps(ok.copy(apks = mapOf("a.apk" to "new", "b.apk" to "old")), InstalledApp.Found("new"), *both))
        // An installed build of the checkout is not up to date while commits of main are missing.
        val behind = ok.copy(upstream = "c3".repeat(20), behind = 1)
        assertSteps(StepState.PENDING, StepState.PENDING, OverviewStatus.SYNC, steps(behind, InstalledApp.Found("new"), *both))
        assertSteps(StepState.CURRENT, StepState.CURRENT, OverviewStatus.CURRENT, steps(ok.copy(upstream = "c0".repeat(20), ahead = 1), InstalledApp.Found("new"), *both))
        val other = ProjectSteps.of(ok, false, "", ApkEvidence(), InstalledApp.NoPackage)
        assertSteps(StepState.NOT_APPLICABLE, StepState.NOT_APPLICABLE, OverviewStatus.CURRENT, other)
    }

    @Test fun afterGetApkTheNextStepIsToInstall() {
        fun suggestion(sync: StepState, build: StepState, installed: Boolean?) = ProjectOverview(
            "p", "p", "s", true, ProjectSteps(Step(sync, ""), Step(build, ""), Step(StepState.UNKNOWN, "")),
        ).suggestionAfterGetApk(installed)
        val done = StepState.CURRENT
        for (build in listOf(done, StepState.UNKNOWN)) {
            assertEquals(Suggestion.INSTALL, suggestion(done, build, false))
            assertEquals(Suggestion.NONE, suggestion(done, build, true))
            for (installed in listOf(true, false, null)) assertEquals(Suggestion.GET_APK, suggestion(StepState.PENDING, build, installed))
        }
        assertEquals(Suggestion.GET_APK, suggestion(done, StepState.PENDING, false))
        assertEquals(Suggestion.GET_APK, suggestion(done, StepState.UNKNOWN, null))
    }

    @Test fun onlyTheNextUsefulActionIsSuggested() {
        fun suggestion(sync: StepState, build: StepState, install: StepState, android: Boolean = true, error: String? = null) =
            ProjectOverview("p", "p", "s", android, ProjectSteps(Step(sync, ""), Step(build, ""), Step(install, "")), error = error).suggestion()
        val done = StepState.CURRENT
        assertEquals(Suggestion.NONE, suggestion(done, done, done))
        assertEquals(Suggestion.GET_APK, suggestion(StepState.PENDING, done, done))
        assertEquals(Suggestion.GET_APK, suggestion(done, StepState.UNKNOWN, StepState.UNKNOWN))
        assertEquals(Suggestion.INSTALL, suggestion(done, done, StepState.PENDING))
        assertEquals(Suggestion.PULL, suggestion(StepState.PENDING, StepState.NOT_APPLICABLE, StepState.NOT_APPLICABLE, android = false))
        assertEquals(Suggestion.NONE, suggestion(done, StepState.NOT_APPLICABLE, StepState.NOT_APPLICABLE, android = false))
        // Neither helps against a conflict or a server that does not answer.
        assertEquals(Suggestion.NONE, suggestion(StepState.BLOCKED, StepState.PENDING, StepState.PENDING))
        assertEquals(Suggestion.NONE, suggestion(StepState.PENDING, StepState.PENDING, StepState.PENDING, error = "offline"))
        assertEquals(Suggestion.NONE, ProjectOverview("p", "p", "s", true).suggestion())
    }

    @Test fun unknownValuesAreLastInEveryOrder() {
        val none = Step(StepState.NOT_APPLICABLE, "")
        fun row(name: String, number: Int?, state: StepState, error: String? = null) =
            ProjectOverview(name, name, "s", false, ProjectSteps(Step(state, ""), none, none), number?.toLong(), number, number, error = error)
        val rows = listOf(
            row("b", 1, StepState.CURRENT), row("a", null, StepState.UNKNOWN), row("D", 3, StepState.PENDING), row("c", 0, StepState.BLOCKED),
        )
        fun order(sort: OverviewSort, descending: Boolean) = rows.sorted(sort, descending).joinToString("") { it.name }
        for (sort in listOf(OverviewSort.MAIN_DATE, OverviewSort.PULL_REQUESTS, OverviewSort.ISSUES)) {
            assertEquals("Dbca", order(sort, true))
            assertEquals("cbDa", order(sort, false))
        }
        assertEquals("cDba", order(OverviewSort.STATUS, false))
        assertEquals("bDca", order(OverviewSort.STATUS, true))
        assertEquals("abcD", order(OverviewSort.NAME, false))
        assertEquals(OverviewStatus.UNKNOWN, row("x", 1, StepState.CURRENT, error = "offline").status)
    }
}
