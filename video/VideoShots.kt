package de.fgna.pocketdev.overview

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.fgna.pocketdev.*
import de.fgna.pocketdev.data.*
import de.fgna.pocketdev.project.*
import de.fgna.pocketdev.ssh.*
import de.fgna.pocketdev.ui.PocketDevTheme
import java.io.File
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import org.json.*
import de.fgna.pocketdev.nightshift.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** Pictures of the real screens with sample data for the how-to video. Not a test. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h800dp-night-420dpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoShots {
    @get:Rule val compose = createComposeRule()
    private val out = File(System.getenv("POCKETDEV_SCREENSHOTS")!!)
    private fun save(name: String, node: SemanticsNodeInteraction) = File(out, "$name.png").outputStream().use {
        node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    private fun picture(name: String) { compose.waitForIdle(); save(name, compose.onAllNodes(isRoot())[0]) }
    private fun dialog(name: String) { if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeBy(600); compose.waitForIdle(); save("$name-dialog", compose.onNode(isDialog())) }
    private fun place(name: String, node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot.let {
        File(out, "$name.txt").writeText("${it.center.x} ${it.center.y}")
    }
    private fun screen(content: @Composable () -> Unit) = compose.setContent { PocketDevTheme { Surface(color = MaterialTheme.colorScheme.background) { content() } } }

    @Test fun setup() {
        val server = SshProfile("devbox.example.org", username = "dev", hostKeySha256 = "x")
        var state by mutableStateOf(PocketDevState())
        var trust by mutableStateOf(false)
        screen {
            SetupWizard(state, {}, {}, { _, _ -> null }, {}, {}, {}, {}, {})
            if (trust) SshFingerprintDialog("SHA256:q3Vx8nT0bKf2LrYw7sHcJ5mPzEa1uDgR9oWtNi4XvQk", "devbox.example.org:22", {}, {})
        }
        picture("setup-0")
        val host = "devbox.example.org"
        for (n in 1..6) { state = state.copy(editor = ProfileEditorState(host = host.take(n * 3))); picture("setup-$n") }
        state = state.copy(editor = ProfileEditorState(host = host, username = "dev")); picture("setup-7")
        state = state.copy(editor = ProfileEditorState(host = host, username = "dev", secret = "sample-secret")); picture("setup-8")
        place("setup-save", compose.onNodeWithText("Save and test"))
        trust = true; dialog("trust")
        place("trust-ok", compose.onNodeWithText("Trust and connect"))
        trust = false
        state = PocketDevState(servers = listOf(server), editorServerId = server.id, selectedServerId = server.id, editor = ProfileEditorState(host = host, username = "dev"),
            connections = mapOf(server.id to ServerConnection(sshStatus = ServiceStatus(CheckState.OK))))
        picture("setup-9")
        println("NODES " + compose.onAllNodesWithText("SSH server", substring = true).fetchSemanticsNodes().size)
    }

    @Test fun overview() {
        val now = System.currentTimeMillis()
        val done = Step(StepState.CURRENT, "done")
        fun p(name: String, steps: ProjectSteps, android: Boolean = true, apk: String? = null) = ProjectOverview(name, name, "devbox", android, steps, mainAtMs = now, checkedAtMs = now, localApk = apk)
        val fresh = ProjectSteps(done, done, done)
        val others = listOf(p("recipe-box", fresh), p("trail-map", fresh), p("notes", fresh), p("website", fresh, false))
        val new = p("weather-app", ProjectSteps(Step(StepState.PENDING, "3 new commits on main"), Step(StepState.PENDING, "outdated"), Step(StepState.PENDING, "outdated"), missing = 3))
        var list by mutableStateOf(listOf(p("weather-app", fresh)) + others)
        var work by mutableStateOf(emptyMap<String, String>())
        screen { OverviewContent(OverviewState(list), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}, work = work) }
        picture("overview-current")
        list = others; picture("overview-before")
        list = listOf(p("weather-app", fresh)) + others
        list = listOf(new) + others; picture("overview-new")
        place("overview-get", compose.onNodeWithText("Get APK"))
        for ((n, text) in listOf("Getting APK: Check changes", "Getting APK: Tests", "Getting APK: Build", "Downloading APK").withIndex()) { work = mapOf("weather-app" to text); picture("overview-work-$n") }
        work = emptyMap()
        list = listOf(p("weather-app", ProjectSteps(done, done, Step(StepState.PENDING, "Latest APK is not installed yet")), apk = "/apk")) + others
        picture("overview-open"); place("overview-open", compose.onNodeWithText("Open APK"))
    }

    @Test fun nightshift() {
        val app = RuntimeEnvironment.getApplication()
        FakeAndroidKeyStore.install()
        val model = NightshiftViewModel(app)
        val week = (java.time.ZonedDateTime.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY)).withHour(6).withMinute(0).toEpochSecond())
        fun card(number: Int, title: String, column: String, step: String? = null) = JSONObject().put("repo", "example/weather-app").put("number", number).put("title", title).put("column", column).apply { step?.let { put("step", it) } }
        fun board(active: Boolean, note: String, used: Int, vararg cards: JSONObject) = NightshiftState(enabled = true, board = NightshiftBoard.parse(JSONObject()
            .put("cards", JSONArray(cards.toList())).put("repos", JSONArray(listOf("example/weather-app")))
            .put("run", JSONObject().put("active", active)).put("spare", JSONObject().put("on", true).put("note", note).put("at", week))
            .put("quota", JSONObject().put("codex", JSONObject().put("at", System.currentTimeMillis() / 1000).put("windows", JSONArray().put(JSONObject().put("name", "week").put("used", used).put("resets", week))))), ""))
        val a = "Show rain for the next hour"; val b = "Remember the last city"; val c = "Fix the wind unit"
        var state by mutableStateOf(board(false, "Codex has 34% of its week left. Resets {at}.", 66, card(21, a, "queued"), card(22, b, "queued"), card(23, c, "queued")))
        screen { NightshiftScreen(model, state, emptyList(), {}) }
        picture("night-0")
        state = board(false, "Starts within 10 minutes, because the week of Codex ends soon.", 66, card(21, a, "queued"), card(22, b, "queued"), card(23, c, "queued")); picture("night-1")
        for ((n, step) in listOf("writing", "testing", "reviewing").withIndex()) { state = board(true, "", 70 + n * 4, card(21, a, "running", step), card(22, b, "queued"), card(23, c, "queued")); picture("night-${n + 2}") }
        state = board(false, "", 97, card(21, a, "merged"), card(22, b, "merged"), card(23, c, "merged")); picture("night-5")
    }
}

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h800dp-night-420dpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoShotsAdd {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun add(): Unit = ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
        val server = SshProfile("devbox", username = "dev", hostKeySha256 = "x")
        var state by mutableStateOf(PocketDevState(servers = listOf(server)))
        scenario.onActivity { it.setContent { PocketDevTheme { AddProjectDialog(state, emptyMap(), { _, _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}) } } }
        fun dialog(name: String) { compose.waitForIdle(); File(System.getenv("POCKETDEV_SCREENSHOTS")!!, "$name-dialog.png").outputStream().use {
            compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val name = "example/weather-app"
        dialog("add-0")
        for (n in 1..5) { compose.onNode(hasSetTextAction()).performTextReplacement(name.take(n * 4)); dialog("add-$n") }
        compose.onNodeWithText("Add project").fetchSemanticsNode().boundsInRoot.let { File(System.getenv("POCKETDEV_SCREENSHOTS")!!, "add-ok.txt").writeText("${it.center.x} ${it.center.y}") }
        state = state.copy(quickImportBusy = true); dialog("add-6")
    }
}

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h800dp-night-420dpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoShotsWorkspace {
    @get:Rule val compose = createEmptyComposeRule()

    /** The program codex is a stand-in that prints a few lines and waits for the next picture after each. */
    @Test fun workspace(): Unit = LocalSshd().use { sshd ->
        val app = RuntimeEnvironment.getApplication()
        forgetEarlierApplication()
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
        val lines = listOf("• Reading the code and the open issues", "• No similar issue found", "• Wrote the goal and 3 acceptance criteria", "• Added the label effort: low", "\nCreated issue #21:\nShow rain for the next hour")
        val setup = ProcessBuilder("bash", "-c", "git init -q --bare -b main o.git; git clone -q o.git weather-app 2>/dev/null; cd weather-app; git config user.name t; git config user.email t@example.org; touch gradlew; mkdir app; echo 'plugins { id(\"com.android.application\") }' > app/build.gradle.kts; git add .; git commit -q -m one; git push -q -u origin HEAD").directory(sshd.home).start()
        check(setup.waitFor() == 0)
        // With a ready Git key, the workspace does not mention it.
        fun atHome(command: String) = check(ProcessBuilder("bash", "-c", command).apply { environment()["HOME"] = sshd.home.path }.redirectErrorStream(true).redirectOutput(File(sshd.home, "setup.log")).start().waitFor() == 0)
        atHome(GitSshAgent.wrap("mkdir -p ~/.ssh && ssh-keygen -q -t ed25519 -N '' -f ~/.ssh/id_ed25519 && ssh-add ~/.ssh/id_ed25519"))
        val bin = File(sshd.home, "bin").apply { mkdirs() }
        File(bin, "codex").apply {
            writeText("#!/bin/bash\n" + lines.mapIndexed { n, line -> "while [ ! -e '${sshd.home}/go$n' ]; do sleep .05; done; printf '$line\\n'" }.joinToString("\n") + "\nwhile [ ! -e '${sshd.home}/go9' ]; do sleep .05; done\n")
            setExecutable(true)
        }
        File(sshd.home, ".profile").writeText("PATH='$bin':\$PATH\n")
        SshProfileRepository(app).save(sshd.profile.copy(loginShell = true), sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("weather-app", File(sshd.home, "weather-app").path, "./gradlew test", "./gradlew assembleDebug", id = "w", actionProfileId = "android-gradle"))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            val out = File(System.getenv("POCKETDEV_SCREENSHOTS")!!)
            fun picture(name: String) { compose.waitForIdle(); scenario.onActivity { activity ->
                val view = activity.window.decorView
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } }
            compose.waitForOverview()
            compose.openProject("weather-app")
            val run = hasText("Run") and hasClickAction()
            compose.waitUntilAtLeastOneExists(run, 60_000)
            Thread.sleep(2500)
            picture("work-0")
            val command = "codex exec \"New issue: show rain\""
            for ((n, end) in listOf(5, 10, 15, 20, command.length).withIndex()) { compose.onNode(hasSetTextAction()).performTextReplacement(command.take(end)); picture("work-${n + 1}") }
            compose.waitUntilAtLeastOneExists(run and isEnabled(), 60_000)
            compose.onNode(run).fetchSemanticsNode().boundsInRoot.let { File(out, "work-run.txt").writeText("${it.center.x} ${it.center.y}") }
            compose.onNode(run).performClick()
            for ((n, line) in lines.withIndex()) {
                File(sshd.home, "go$n").createNewFile()
                compose.waitUntilAtLeastOneExists(hasText(line.trim().substringAfterLast('\n').trim(), substring = true), 60_000)
                picture("work-1$n")
            }
            File(sshd.home, "go9").createNewFile()
            compose.waitUntilAtLeastOneExists(run and isEnabled(), 60_000)
            Thread.sleep(1500)
            picture("work-15")
            atHome("pkill -f '[s]sh-agent -a ${sshd.home}/' || true")
        }
    }
}
