package de.fgna.pocketdev.overview

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import de.fgna.pocketdev.CheckState
import de.fgna.pocketdev.PocketDevState
import de.fgna.pocketdev.ServerConnection
import de.fgna.pocketdev.ServiceStatus
import de.fgna.pocketdev.SettingsMenu
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.ssh.LocalPortForwardState
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ui.PocketDevTheme
import de.fgna.pocketdev.ui.SuggestedKey
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w411dp-h860dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class OverviewSummaryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val done = Step(StepState.CURRENT, "done")
    private val open = Step(StepState.PENDING, "open")
    private val steps = ProjectSteps(done, done, done)
    private val now = System.currentTimeMillis()

    private fun project(name: String, steps: ProjectSteps?, apps: List<AppSteps> = emptyList(), error: String? = null) =
        ProjectOverview(projectId = name, name = name, server = "devbox", android = true, steps = steps, apps = apps, error = error, mainAtMs = now, checkedAtMs = now)

    private val build = project("turbo-mathe", steps.copy(build = open, install = open))
    private val saugi = ApkApp("saugi", "Saugi", null)
    private val several = project(
        "lightscenes", steps, listOf(AppSteps(ApkApp("app", "LightScenes", null), true, done, done), AppSteps(saugi, true, done, open)),
    )
    private val blocked = project("diverged", steps.copy(sync = Step(StepState.BLOCKED, "Diverged from origin/main")))
    private val offline = project("offline", steps, error = "Server unreachable")
    private val current = listOf("goodvibes", "pocketdev", "nightshift").map { project(it, steps) }

    private fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun oneSentenceSaysWhatMatters() {
        fun headline(vararg projects: ProjectOverview) = OverviewSummary.of(projects.toList()).headline
        assertEquals("No projects yet", headline())
        assertEquals("Everything is up to date", headline(*current.toTypedArray()))
        assertEquals("1 project has something new", headline(build, offline, current[0]))
        assertEquals("2 projects have something new", headline(build, several))
        assertEquals("2 projects need attention", headline(build, blocked))
        assertEquals("1 project is unclear", headline(offline, current[0]))
        assertEquals("Checking…", headline(project("new", null, error = "Not checked yet").copy(checking = true), current[0]))
    }

    @Test fun aLineNamesTheReasonAndTheApp() {
        assertEquals(OverviewLine("Latest APK is not built yet", Suggestion.GET_APK), build.line)
        assertEquals(OverviewLine("Saugi: Latest APK is not installed yet", Suggestion.INSTALL, saugi), several.line)
        assertEquals(OverviewLine("Diverged from origin/main", Suggestion.NONE), blocked.line)
        assertEquals(OverviewLine("Server unreachable", Suggestion.NONE), offline.line)
        assertEquals("No idea", project("x", steps.copy(install = Step(StepState.UNKNOWN, "No idea"))).line.reason)
        // New commits concern the whole project, not one of its apps.
        assertEquals("1 new commit on main", several.copy(steps = steps.copy(sync = open, missing = 1)).line.reason)
    }

    @Test fun whatIsNewComesFirstAndOnlyOneActionStandsOut() {
        val got = mutableListOf<Pair<String, ApkApp?>>()
        val opened = mutableListOf<String>()
        compose.setContent {
            PocketDevTheme { OverviewContent(OverviewState(listOf(current[0], build, several, offline, current[1], current[2])), {}, { opened += it }, { id, app -> got += id to app }, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("2 projects have something new").assertExists()
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(1)
        compose.onAllNodes(hasText("Get APK") and hasClickAction()).assertCountEquals(2)
        picture("overview-new")
        compose.onNode(SemanticsMatcher.expectValue(SuggestedKey, true)).performClick()
        compose.onNode(SemanticsMatcher.expectValue(SuggestedKey, false)).performClick()
        assertEquals(listOf("turbo-mathe" to null, "lightscenes" to saugi), got)

        compose.onNodeWithText("goodvibes").assertDoesNotExist()
        compose.onNodeWithText("3 more are up to date").performClick()
        compose.onNodeWithText("goodvibes").performClick()
        assertEquals(listOf("goodvibes"), opened)
        compose.onNodeWithText("Sync · done").assertDoesNotExist()
        compose.onNodeWithContentDescription("Details of turbo-mathe").performClick()
        compose.onNodeWithText("Sync · done").assertExists()
        compose.onNodeWithText("Build · open").assertExists()
    }

    @Test fun moreNamesAServerThatIsNotConnected() {
        val opened = mutableListOf<String>()
        val state = PocketDevState(
            servers = listOf(SshProfile("devbox", username = "dev"), SshProfile("testbox", username = "dev", id = "two")),
            connections = mapOf("two" to ServerConnection(sshStatus = ServiceStatus(CheckState.FAILED))),
        )
        compose.setContent { PocketDevTheme { Surface(color = MaterialTheme.colorScheme.background) { SettingsMenu(state, LocalPortForwardState.Stopped, NightshiftState(), 2, false, {}, { opened += it }, {}) } } }
        picture("more-new")
        compose.onNodeWithText("2 open").assertExists()
        compose.onNodeWithText("1 of 2 not connected").performClick()
        assertEquals(listOf("Servers"), opened)
    }
}
