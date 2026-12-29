package de.fgna.pocketdev.acceptance

import de.fgna.pocketdev.openProject
import de.fgna.pocketdev.waitForOverview
import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.InteractiveMainActivity
import de.fgna.pocketdev.checks.CheckResult
import de.fgna.pocketdev.checks.CheckRun
import de.fgna.pocketdev.checks.MergeRecord
import de.fgna.pocketdev.checks.MergeRevision
import de.fgna.pocketdev.data.CheckRunStore
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.forgetEarlierApplication
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.workflow.StageStatus
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** Real SSH and Git. GitHub is a stand-in for gh that keeps one closed issue in files. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptanceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var vm: AcceptanceViewModel
    private val state get() = vm.state.value["app"] ?: ProjectAcceptance()

    private val body = listOf(
        "Checks of the owner.", "", "- [x] **Old:** done", "## Device checks",
        "- [ ] **Setup:** a fresh install opens the wizard. It's 100 % \"quoted\" \\ & `code` \$HOME (see [PR #1](https://example.org/1))",
        "- [ ] Rotate the phone; the text stays", "  and the list too", "- ~~**Gone:** x~~ Dropped",
        "### From #2", "- [ ] **Later:** only in the next version", "### From #1", "- [ ] **Units:** results are right. Covered by check `unit`.",
        "- [ ] **Setup:** the same name again", "", "**Engineering evidence (completed):** [PR #1](https://example.org/1) merged",
    ).joinToString("\r\n")

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        forgetEarlierApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 90_000_000_000
        while (!condition()) {
            assertTrue("$state", System.nanoTime() < deadline)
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

    private val LocalSshd.issue get() = File(home, "hub/body")
    private val LocalSshd.comments get() = File(home, "hub/comments")

    private fun record(number: Int, title: String, body: String, vararg more: Pair<String, Any?>) = JSONObject()
        .put("number", number).put("title", title).put("body", body).put("state", "closed").put("state_reason", "completed").put("author_association", "OWNER").put("pr", false).put("merged", JSONObject.NULL)
        .apply { more.forEach { (name, value) -> put(name, value ?: JSONObject.NULL) } }

    private var laterPage = "not_planned"

    private fun LocalSshd.publish() {
        File(home, "hub/old").writeText(JSONArray(listOf(record(171, "Acceptance: are the new features what you wanted?", issue.readText(), "state_reason" to "not_planned"))).toString())
        // The search also finds what only mentions the section.
        File(home, "hub/list").writeText(JSONArray(listOf(record(8, "Guide the Owner question", "It says Owner question.\n- [ ] not a question"))).toString() + "\n" +
            JSONArray(listOf(record(7, "Maps", "## Owner question\n- [ ] **Maps:** do you find your way?", "state_reason" to laterPage))).toString())
    }

    private fun withProject(block: (LocalSshd) -> Unit) = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val tools = File(sshd.home, "tools").apply { mkdirs() }
        File(sshd.home, "hub").mkdirs()
        sshd.issue.writeText(body)
        sshd.comments.writeText("")
        sshd.publish()
        for (name in listOf(".bash_profile", ".profile")) File(sshd.home, name).writeText("export PATH=\"$tools:/usr/bin:/bin\"\n")
        File(tools, "gh").apply {
            writeText(
                """
                #!/bin/bash
                cd ~/hub; echo "@*" >> log
                file() { while [ "@1" != -F ]; do shift; done; echo "@{2#body=?}"; }
                case "@*" in
                  *search/issues*is:issue*|*search/issues*is:pull-request*) cat list ;;
                  *issues/171/comments?per_page*) cat comments ;;
                  *issues/171/comments*) cat "@(file "@@")" >> comments; [ ! -e drop ] || { rm drop; exit 1; } ;;
                  "api -X PATCH "*issues/171" "*) cat "@(file "@@")" > body ;;
                  *issues/171*state_reason*) cat old ;;
                  *issues/171" "*) cat body; echo ;;
                  *) exit 1 ;;
                esac
                """.trimIndent().replace("@@", "\u0001").replace("@", "$").replace("\u0001", "$@") + "\n",
            )
            setExecutable(true, false)
        }
        sshd.shell("git init -q --bare -b main app.git; git clone -q app.git app 2>/dev/null; cd app; git checkout -q -b main; echo a > a; git add -A; git commit -q -m 'Merge pull request #1 from me/one'; git push -q origin main; cd ..; git clone -q app.git other; cd other; echo b > b; git add -A; git commit -q -m 'Second change (#2)'; git push -q origin main")
        ProjectConfigRepository(app).upsert(ProjectConfig("app", "${sshd.home}/app", "", "", id = "app", githubRepository = "fgna/pocketdev"))
        vm = AcceptanceViewModel(app)
        block(sshd)
    }

    private fun load(work: () -> Unit) {
        work()
        await { !state.loading }
    }

    /** #424: only finished work asks, once, and only what its own section says. */
    @Test fun finishedDeliveriesAskOneQuestion() {
        val question = "What changed.\r\n\r\n## Owner question\r\n\r\n- [ ] **Search:** do you find a project faster?\r\n- [ ] A second one\r\n\r\n## Tests\r\n- [ ] Install it and check everything"
        fun parse(vararg records: JSONObject, repository: String = "example/weather-app") = AcceptanceIssue.parse(JSONArray(records.toList()).toString(), repository)
        val found = parse(record(12, "Search", question), record(14, "Search", question, "pr" to true, "merged" to "2026-12-01T00:00:00Z", "state_reason" to null))
        assertEquals(listOf(14, 12), found.map { it.number })
        assertEquals("do you find a project faster?", found[0].items.single().text)
        assertTrue("a version before the merge is recognized", 14 in found[0].items.single().references)
        for (silent in listOf(
            record(12, "Open", question, "state" to "open"), record(12, "Dropped", question, "state_reason" to "not_planned"),
            record(12, "Not merged", question, "pr" to true), record(12, "Stranger", question, "author_association" to "NONE"),
            record(12, "Answered", question.replaceFirst("[ ]", "[x]")), record(12, "Acceptance: old register", "## Checks\n- [ ] Rotate the phone"),
            // Only the one list that was never answered moves over, and only in its own repository.
            record(171, "Acceptance: are the new features what you wanted?", "### From #1\n- [ ] Is it?"), record(12, "Empty", ""),
        )) assertEquals(silent.toString(), emptyList<AcceptanceIssue>(), parse(silent))
        val old = "### From #191\n- [ ] **Overview:** clear?\n### From #209\n- [x] **Get APK:** enough?\n### From #207\n- [ ] **Layout:** quick?"
        assertEquals(listOf("Overview", "Layout"), parse(record(171, "Old", old, "state_reason" to "not_planned"), repository = "fgna/pocketdev").single().items.map { it.title })
        assertEquals("not as long as it is open", 0, parse(record(171, "Old", old, "state" to "open"), repository = "fgna/pocketdev").size)
        assertEquals(0, parse(record(154, "Acceptance: owner checks", old), repository = "fgna/pocketdev").size)
    }

    @Test fun resultsReachTheIssueOnlyAsReviewed() = withProject { sshd ->
        load { vm.refresh("app") }
        assertNull(state.error)
        val issue = state.issues.single()
        val head = sshd.shell("git -C app rev-parse HEAD")
        assertEquals("server checkout ${head.take(7)}", state.version!!.label)
        assertEquals(listOf("Setup", "", "Later", "Units", "Setup"), issue.items.map { it.title })
        assertEquals("a fresh install opens the wizard. It's 100 % \"quoted\" \\ & code \$HOME (see PR #1)", issue.items[0].text)
        assertEquals("Rotate the phone; the text stays\nand the list too", issue.items[1].text)
        assertTrue(issue.items[4].evidence.startsWith("Engineering evidence") && issue.items[0].evidence.isEmpty())
        assertEquals("not in the tested version yet", listOf("Later"), issue.items.filter(state::isLater).map { it.title })
        assertEquals("nothing proves the automated check", 4, state.pending(issue).size)

        // It passed for exactly this version, so it needs no hand. A run whose files differ proves nothing.
        val target = SshProfileRepository(app).load().servers.single()
        val project = ProjectConfigRepository(app).load().projects.single { it.id == "app" }
        val run = CheckRun(MergeRevision("one", "1", "main", "0"), "", listOf(CheckResult("unit", "Unit", true, StageStatus.PASSED)), 1, 2, merged = MergeRecord(head, 3, false))
        CheckRunStore(app).save(target, project, run)
        load { vm.refresh("app") }
        assertEquals(4, state.pending(issue).size)
        CheckRunStore(app).save(target, project, run.copy(merged = MergeRecord(head, 3, true)))
        load { vm.refresh("app") }
        assertEquals(listOf("Setup", "", "Setup"), state.pending(issue).map { it.title })

        vm.open("app", state.next(issue)!!)
        vm.setNote("app", "fine")
        vm.answer("app", Verdict.PASSED)
        assertEquals(issue.items[1], state.current)
        vm.setNote("app", "lost after turning, password=hunter2")
        vm.answer("app", Verdict.FAILED)
        assertEquals("", state.note)
        // The app ends and the owner goes on later.
        vm = AcceptanceViewModel(app)
        load { vm.refresh("app") }
        assertEquals(issue.items[4], state.next(issue))
        vm.open("app", state.next(issue)!!)
        vm.answer("app", Verdict.SKIPPED)

        val text = state.review!!.text
        assertTrue(text, text.startsWith("## Owner checks: server checkout ${head.take(7)}\n\nPassed: 1 · Failed: 1 · Skipped: 1 · Time by hand: "))
        assertTrue(text, "- Passed: Device checks › Setup — fine\n- Failed: Device checks › Rotate the phone; the text stays — lost after turning, password=<redacted>\n- Skipped: From #1 › Setup" in text)
        val defect = state.session!!.defect(state.answered.single { it.verdict == Verdict.FAILED })
        assertTrue(defect.body, "Asked in #171, tested with: server checkout" in defect.body && "hunter2" !in defect.body)
        assertEquals("nothing was written before", body to "", sshd.issue.readText() to sshd.comments.readText())

        // The answer to the comment is lost. Repeating must not add it twice.
        File(sshd.home, "hub/drop").writeText("")
        load { vm.save("app") }
        assertNotNull(state.error)
        assertEquals(3, state.answered.size)
        load { vm.save("app") }
        assertNull(state.error)
        assertEquals("Saved to #171", state.message)
        assertEquals(body.replaceFirst("- [ ] **Setup", "- [x] **Setup"), sshd.issue.readText().trimEnd())
        assertEquals(1, Regex("## Owner checks").findAll(sshd.comments.readText()).count())
        assertTrue(sshd.comments.readText().startsWith(text))
        assertTrue(state.answered.isEmpty())
    }

    /** Answered questions stay in the search, so an open one can be on any page. */
    @Test fun questionsOnLaterPagesAreFound() = withProject { sshd ->
        laterPage = "completed"
        sshd.publish()
        load { vm.refresh("app") }
        assertNull(state.error)
        assertEquals(listOf(171, 7), state.issues.map { it.number })
        assertTrue(File(sshd.home, "hub/log").readLines().filter { "search/issues" in it }.let { it.size == 2 && it.all { call -> "--paginate" in call } })
    }

    @Test fun changedIssuesAndVersionsAreNoticed() = withProject { sshd ->
        load { vm.refresh("app") }
        vm.open("app", state.next(state.issues.single())!!)
        vm.answer("app", Verdict.PASSED)
        vm.review("app", 171)
        val changed = body.replace("a fresh install", "any install")
        sshd.issue.writeText(changed)
        load { vm.save("app") }
        assertTrue(state.error, state.error!!.contains("changed on GitHub"))
        assertEquals(changed to "", sshd.issue.readText() to sshd.comments.readText())
        assertEquals("answers stay", 1, state.answered.size)

        // Another version: the old answers cannot be mixed with new ones.
        sshd.shell("cd app; git pull -q origin main")
        vm.close("app")
        load { vm.refresh("app") }
        assertTrue(state.outdated)
        assertEquals("the second change is there now", 0, state.issues.single().items.count(state::isLater))
        vm.open("app", state.issues.single().items[1])
        vm.answer("app", Verdict.PASSED)
        assertEquals(1, state.answered.size)
        vm.discard("app")
        assertFalse(state.outdated)
        vm.open("app", state.issues.single().items[1])
        vm.answer("app", Verdict.PASSED)
        assertEquals(1, state.answered.size)
        assertEquals(state.version, state.session!!.version)
    }

    @Test fun aGuidedSession() = withProject { sshd ->
        fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
        fun press(text: String) {
            val button = hasText(text) and hasClickAction() and isEnabled()
            compose.waitUntilAtLeastOneExists(button, 90_000)
            compose.onAllNodes(button).onFirst().performScrollTo().performClick()
        }
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                    File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            compose.waitForOverview()
            compose.openProject("app")
            waitFor("Pull main")
            compose.onNode(hasContentDescription("Project options")).performClick()
            press("Owner checks")
            waitFor("4 to check · 1 not in this version yet")
            picture("4-owner-list")
            press("Start")
            waitFor("a fresh install opens the wizard")
            picture("5-owner-item")
            press("Passed")
            waitFor("Rotate the phone")
            compose.onNode(hasSetTextAction()).performTextInput("text is gone")
            press("Failed")
            waitFor("results are right")
            press("‹ All checks")
            waitFor("2 answered")
            press("Review results")
            // Robolectric never gets idle with a text field in a dialog, so the draft itself is tested above.
            waitFor("Draft issue")
            picture("6-owner-review")
            press("Post comment and tick 1")
            waitFor("Saved to #171")
            assertTrue("- [x] **Setup" in sshd.issue.readText())
        }
    }
}
