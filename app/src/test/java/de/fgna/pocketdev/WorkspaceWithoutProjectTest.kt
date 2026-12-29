package de.fgna.pocketdev

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.WorkspaceTab
import de.fgna.pocketdev.project.WorkspaceTabSelection
import de.fgna.pocketdev.ssh.CommandUiState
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
class WorkspaceWithoutProjectTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val visited = mutableListOf<String>()

    private val projects = listOf("weather-app", "trail-map", "notes", "radar").map { ProjectConfig(it, "/srv/$it", "", "", id = it) }

    private fun state(projects: List<ProjectConfig> = this.projects, home: String? = "/home/dev", command: CommandUiState = CommandUiState()) = PocketDevState(
        servers = listOf(SshProfile("192.0.2.10", username = "dev", hostKeySha256 = "SHA256:pinned", name = "devbox")),
        connections = mapOf("default" to ServerConnection(hasSecret = true, sshStatus = ServiceStatus(CheckState.OK))),
        selectedServerId = "default", projects = projects, recentProjectIds = listOf("deleted") + projects.map { it.id },
        sessions = mapOf(SERVER_SESSION_ID to ProjectSessionState(command = command, workingDirectory = home)),
    )

    private fun show(state: PocketDevState) = compose.setContent {
        PocketDevTheme {
            WorkspaceScreen(
                state = state, onTestSsh = {}, onTestForgejo = {}, onConfigure = {}, onNavigate = { visited += it }, tabsWithNews = emptyList(),
                onChecks = {}, onAcceptance = {}, onSelectProject = {}, onOpenTab = { visited += it }, onCloseTab = {}, onRenameTab = { _, _ -> },
                onProjectAction = {}, onGetApk = { visited += "recover" }, onUpdateServer = {}, onRestartServer = {}, onTests = {}, overview = emptyList(), onRefreshStatus = {},
                onSelectApp = { _, _ -> }, onUseWithoutAndroid = {}, onSetUpScriptApp = {}, onFixWrapper = { visited += "fix" }, onDownloadArtifact = {}, onOpenArtifact = {}, onCommandChange = {},
                onCommandFavoriteChange = { _, _, _ -> }, onLoadCommandFavorite = { _, _ -> }, onRun = {}, onStop = {}, onProjectHome = {},
                onPullMain = {}, onBranch = { _, _ -> }, onCopy = {}, onUnlockGitKey = {}, onBranches = {}, onRefreshGitKey = {}, onIssueDraft = {},
            )
        }
    }

    private fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun suggested() = compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).fetchSemanticsNodes().size

    @Test fun interruptedGetApkHasOneNextActionInTheWorkspace() {
        val project = projects.first()
        val job = de.fgna.pocketdev.workflow.ApkCheckpoint(java.util.UUID.randomUUID().toString(), de.fgna.pocketdev.workflow.ApkStage.BUILD, "", "hash", "source", "tools", true)
        val recovery = de.fgna.pocketdev.data.ApkRecovery(checkpoint = job)
        show(state().copy(project = project,
            tabSelection = WorkspaceTabSelection(listOf(WorkspaceTab("tab", project.id)), "tab"),
            sessions = mapOf("tab" to ProjectSessionState(command = CommandUiState(command = "sh build.sh"), workingDirectory = project.remotePath)),
            apkRecoveries = mapOf(project.id to recovery)))
        compose.onNodeWithText(recovery.message).assertExists()
        compose.onNodeWithText("Reconnect Get APK").performClick()
        compose.onNodeWithText("Run").assertIsNotEnabled()
        compose.onNodeWithText("Get APK").assertDoesNotExist()
        assertEquals(1, suggested())
        assertEquals(listOf("recover"), visited)
    }

    @Test fun recoveredGetApkIsVisibleInTheWorkspace() {
        val project = projects.first()
        val workflow = de.fgna.pocketdev.workflow.ApkWorkflow(
            (de.fgna.pocketdev.workflow.ApkStage.entries - de.fgna.pocketdev.workflow.ApkStage.UPDATE).map {
                de.fgna.pocketdev.workflow.StageState(it, de.fgna.pocketdev.workflow.StageStatus.PASSED)
            }, recovered = true)
        show(state().copy(project = project,
            tabSelection = WorkspaceTabSelection(listOf(WorkspaceTab("tab", project.id)), "tab"),
            sessions = mapOf("tab" to ProjectSessionState(workflow = workflow, workingDirectory = project.remotePath))))
        compose.onNodeWithText("Get APK recovered").assertExists()
        compose.onNodeWithText("Reconnect Get APK").assertDoesNotExist()
    }

    /** #339 */
    @Test fun recentProjectsAreOneTapAway() {
        show(state())
        picture("empty-with")
        assertEquals("nothing stands out", 0, suggested())
        listOf("No output yet.", "Projects", "radar", "Add a project").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("dev@", substring = true).assertDoesNotExist()
        compose.onNodeWithText("/home/dev", substring = true).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextEquals("Command", "")
        for (entry in listOf("trail-map", "All projects", "Terminal")) compose.onNode(hasText(entry) and hasClickAction()).performClick()
        assertEquals(listOf("trail-map", "Overview", "Terminal"), visited)
    }

    @Test fun withoutProjectsTheFirstStepIsClear() {
        show(state(emptyList()))
        picture("empty-without")
        assertEquals(1, suggested())
        compose.onNodeWithText("All projects").assertDoesNotExist()
        compose.onNode(hasText("Add a project") and SemanticsMatcher.expectValue(SuggestedKey, true)).performClick()
        assertEquals(listOf("Projects"), visited)
    }

    @Test fun aTypedCommandIsTheOnlySuggestion() {
        show(state(emptyList(), command = CommandUiState(command = "uptime")))
        compose.onNode(hasText("Run") and SemanticsMatcher.expectValue(SuggestedKey, true)).assertExists()
        assertEquals(1, suggested())
    }

    @Test fun outputOfACommandIsShown() {
        show(state(command = CommandUiState(executedCommand = "uptime", stdout = "up 3 days", exitCode = 0)))
        compose.onNodeWithText("✓ uptime").assertExists()
        compose.onNodeWithText("up 3 days").assertExists()
    }

    @Test fun aBlockedGradleWrapperIsFixedWithOneTap() {
        val project = projects.first().copy(githubRepository = "example/weather-app", testCommand = "(cd android && ./gradlew test)", buildCommand = "(cd android && ./gradlew assembleDebug)")
        show(state().copy(
            project = project, tabSelection = WorkspaceTabSelection(listOf(WorkspaceTab("tab", project.id)), "tab"),
            sessions = mapOf("tab" to ProjectSessionState(
                command = CommandUiState(command = "./gradlew lint", executedCommand = "./gradlew lint", stderr = "bash: line 87: ./gradlew: Permission denied", exitCode = 126),
                workingDirectory = project.remotePath, gitBranch = "main", blockedWrapper = "android/gradlew",
            )),
        ))
        picture("blocked-wrapper")
        compose.onNodeWithText("android/gradlew is not executable in this project. The fix commits only this change and pushes it to main.").assertExists()
        compose.onNode(hasText("Make it executable") and hasClickAction()).performClick()
        assertEquals(listOf("fix"), visited)
    }

    @Test fun theTerminalWaitsForTheServer() {
        show(state(home = null))
        compose.onNode(hasText("Terminal") and hasClickAction()).assertIsNotEnabled()
    }

    @Test fun openedProjectsAreRemembered() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val repository = ProjectConfigRepository(app)
        projects.take(3).forEach { repository.upsert(it) }
        assertEquals("known before anything was remembered", listOf("notes"), repository.recent())
        val vm = PocketDevViewModel(app, SavedStateHandle())
        listOf("weather-app", "trail-map", "weather-app").forEach(vm::selectProject)
        vm.state.value.tabSelection.tabs.forEach { vm.closeTab(it.id) }
        assertEquals(listOf("weather-app", "trail-map"), vm.state.value.recentProjectIds.take(2))
        assertEquals(vm.state.value.recentProjectIds, PocketDevViewModel(app, SavedStateHandle()).state.value.recentProjectIds)
        assertEquals("", vm.state.value.command.command)
    }
}
