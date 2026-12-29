package de.fgna.pocketdev

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.fgna.pocketdev.overview.ProjectOverview
import de.fgna.pocketdev.overview.ProjectSteps
import de.fgna.pocketdev.overview.Step
import de.fgna.pocketdev.overview.StepState
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.WorkspaceTab
import de.fgna.pocketdev.project.WorkspaceTabSelection
import de.fgna.pocketdev.ssh.CommandUiState
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ui.PocketDevTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, shadows = [NoMagnifier::class], qualifiers = "w411dp-h860dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WorkspaceOutputFollowingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var command by mutableStateOf(CommandUiState(executedCommand = "check", running = true, startedAtMs = 1))
    private var copied: String? = null
    private var workspaceOpen by mutableStateOf(true)
    private val scroll get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    private fun range() = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
    private fun position() = range().value()
    private fun atEnd() = assertEquals(range().maxValue(), position(), 1f)
    private fun lines(end: Int) = (1..end).joinToString("\n") { "line $it" }

    private fun show(overview: List<ProjectOverview> = emptyList(), branch: String? = null) = compose.setContent {
        if (!workspaceOpen) return@setContent
        val project = ProjectConfig("example", "/srv/example", "true", "true", id = "project", actionProfileId = "android-gradle")
        val state = PocketDevState(
            project = project, projects = listOf(project), servers = listOf(SshProfile("192.0.2.10", username = "dev", hostKeySha256 = "SHA256:pinned")),
            connections = mapOf("default" to ServerConnection(hasSecret = true, sshStatus = ServiceStatus(CheckState.OK))),
            tabSelection = WorkspaceTabSelection(listOf(WorkspaceTab("tab", project.id)), "tab"),
            sessions = mapOf("tab" to ProjectSessionState(command, gitBranch = branch)),
        )
        PocketDevTheme {
            WorkspaceScreen(
                state = state, onTestSsh = {}, onTestForgejo = {}, onConfigure = {}, onNavigate = {}, tabsWithNews = emptyList(),
                onChecks = {}, onAcceptance = {}, onSelectProject = {}, onOpenTab = {}, onCloseTab = {}, onRenameTab = { _, _ -> },
                onProjectAction = {}, onGetApk = {}, onUpdateServer = {}, onRestartServer = {}, onTests = {}, overview = overview, onRefreshStatus = {},
                onSelectApp = { _, _ -> }, onUseWithoutAndroid = {}, onSetUpScriptApp = {}, onFixWrapper = {}, onDownloadArtifact = {}, onOpenArtifact = {}, onCommandChange = {},
                onCommandFavoriteChange = { _, _, _ -> }, onLoadCommandFavorite = { _, _ -> }, onRun = {}, onStop = {}, onProjectHome = {},
                onPullMain = {}, onBranch = { _, _ -> }, onCopy = { copied = it }, onUnlockGitKey = {}, onBranches = {}, onRefreshGitKey = {}, onIssueDraft = {},
            )
        }
    }

    private fun update(output: String, exit: Int? = null) {
        compose.runOnIdle { command = command.copy(stdout = output, running = exit == null, exitCode = exit) }
        compose.waitForIdle()
    }

    /** Check the last character, since asserting a tall Text is displayed says nothing about its last line. */
    private fun assertTailVisible() {
        val node = compose.onNodeWithText(command.stdout).fetchSemanticsNode()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val tail = layouts.single().getBoundingBox(command.stdout.lastIndex).translate(node.positionInRoot)
        val viewport = scroll.fetchSemanticsNode().boundsInRoot
        assertTrue("tail $tail outside viewport $viewport", tail.top >= viewport.top && tail.bottom <= viewport.bottom)
    }

    @Test fun openingAnIdleWorkspaceKeepsProjectControlsAtTheTopUntilOutputArrives() {
        command = CommandUiState()
        val unknown = Step(StepState.UNKNOWN, "Not compared")
        val project = ProjectOverview(
            "project", "example", "Server", android = true,
            steps = ProjectSteps(Step(StepState.UNKNOWN, lines(45)), unknown, unknown),
        )
        show(listOf(project), branch = "main")
        fun assertAtTop() {
            assertTrue("Project details must exceed the viewport", range().maxValue() > 0f)
            assertEquals(0f, position(), 0f)
            compose.onNodeWithContentDescription("Branch main, show branches").assertIsDisplayed()
        }
        assertAtTop()
        compose.runOnIdle { workspaceOpen = false }
        compose.waitForIdle()
        compose.runOnIdle { workspaceOpen = true }
        compose.waitForIdle()
        assertAtTop()
        // Starting a command without output must leave the controls in place too.
        compose.runOnIdle { command = CommandUiState(executedCommand = "check", running = true, startedAtMs = 1) }
        compose.waitForIdle()
        assertAtTop()
        update(lines(50))
        atEnd()
        assertTailVisible()
    }

    @Test fun longFailureShowsItsTailAndKeepsTheWholeOutputCopyable() {
        show()
        update(lines(45) + "\nFailingTest FAILED\nBUILD FAILED", 1)
        atEnd()
        assertTailVisible()
        compose.onNodeWithText("Git Issue").assertIsDisplayed()
        compose.onNodeWithText("Copy").assertIsDisplayed().performClick()
        assertEquals(command.stdout, copied)
        scroll.performTouchInput { swipeDown() }
        assertTrue(position() < range().maxValue())
    }

    @Test fun failureRevealsItsReasonAfterScrollingUpDuringTheRun() {
        show()
        update(lines(45))
        scroll.performTouchInput { swipeDown() }
        assertTrue(position() < range().maxValue())
        update(lines(50) + "\nExampleTest FAILED\nBUILD FAILED", 1)
        atEnd()
        assertTailVisible()
    }

    @Test fun runningOutputFollowsUntilScrolledAwayAndResumesAtTheEnd() {
        show()
        update(lines(45))
        atEnd()
        update(lines(50))
        atEnd()
        scroll.performTouchInput { swipeDown() }
        val reading = position()
        assertTrue(reading < range().maxValue())
        update(lines(60))
        assertEquals(reading, position(), 1f)
        scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100000f) }
        atEnd()
        update(lines(65))
        atEnd()
        assertTailVisible()
    }

    @Test fun successKeepsFollowingButDoesNotPullAnOwnerAwayFromEarlierLines() {
        show()
        update(lines(45))
        update(lines(50) + "\nBUILD SUCCESSFUL", 0)
        atEnd()
        assertTailVisible()
        // A new run follows again after its old output has been cleared.
        compose.runOnIdle { command = CommandUiState(executedCommand = "check", running = true, startedAtMs = 2) }
        update(lines(45))
        scroll.performTouchInput { swipeDown() }
        val reading = position()
        update(lines(50) + "\nBUILD SUCCESSFUL", 0)
        assertEquals(reading, position(), 1f)
    }

    @Test fun dismissingASelectionAtTheEndResumesFollowingWithoutAnotherControl() {
        show()
        update(lines(45))
        atEnd()
        scroll.performTouchInput { longClick(Offset(20.dp.toPx(), height / 2f)) }
        scroll.performTouchInput { click(Offset(20.dp.toPx(), height / 2f)) }
        update(lines(50))
        atEnd()
        assertTailVisible()
    }

    @Test fun selectedTextPausesFollowingAndCanStillBeCopiedWhileOutputArrives() {
        show()
        update(lines(45))
        scroll.performTouchInput { longClick(Offset(20.dp.toPx(), height / 2f)) }
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        compose.onNodeWithText(command.stdout).performKeyInput { withKeyDown(androidx.compose.ui.input.key.Key.CtrlLeft) { pressKey(androidx.compose.ui.input.key.Key.C) } }
        compose.waitUntil(5_000) { clipboard.primaryClip != null }
        assertEquals("line", clipboard.primaryClip!!.getItemAt(0).text.toString())
        clipboard.clearPrimaryClip()
        atEnd()
        val reading = position()
        update(lines(60))
        assertEquals(reading, position(), 1f)
        // Text updates clear Compose's selection; the updated log can still be selected and copied.
        scroll.performTouchInput { longClick(Offset(20.dp.toPx(), height / 2f)) }
        compose.onNodeWithText(command.stdout).performKeyInput { withKeyDown(androidx.compose.ui.input.key.Key.CtrlLeft) { pressKey(androidx.compose.ui.input.key.Key.C) } }
        compose.waitUntil(5_000) { clipboard.primaryClip != null }
        assertEquals("line", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }
}
