package de.fgna.pocketdev

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import de.fgna.pocketdev.project.Capability
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.ProjectReadiness
import de.fgna.pocketdev.project.RepositorySettings
import de.fgna.pocketdev.ssh.SshProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class SetupWizardTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val server = SshProfile("server.example.org", username = "me", hostKeySha256 = "SHA256:fixture")
    private fun connected() = PocketDevState(
        servers = listOf(server), selectedServerId = server.id, editorServerId = server.id,
        connections = mapOf(server.id to ServerConnection(sshStatus = ServiceStatus(CheckState.OK))),
    )
    private fun click(text: String) {
        val node = compose.onNode(hasText(text) and hasClickAction())
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun sshOnlyCanFinishWithoutProjectOrHostingSetup() {
        var finished = false
        var imported = false
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent {
                SetupWizard(connected(), {}, {}, { _, _ -> error("Forgejo must stay optional") }, {},
                    onAddProject = { imported = true }, onCheckProject = { error("No project to check") },
                    onGitHosting = {}, onFinish = { finished = true })
            } }
            click("Next")
            compose.onNodeWithText("First project (optional)").assertExists()
            compose.onNodeWithText("Add or import project").assertIsEnabled()
            click("Finish")
            assertTrue(finished)
            assertFalse(imported)
        }
    }

    @Test fun firstProjectUsesExistingImportAndShowsReadinessAndRepairRoutes() {
        val project = ProjectConfig("app", "/srv/app", "", "", "example/app")
        var state by mutableStateOf(connected())
        var checks = 0
        var hosting = false
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent {
                SetupWizard(state, {}, {}, { _, _ -> null }, {}, onAddProject = {
                    state = state.copy(projects = listOf(project), project = project,
                        projectReadiness = mapOf(project.id to ProjectReadiness(Capability.READY, Capability.READY, Capability.READY)))
                }, onCheckProject = { assertEquals(project.id, it); checks++ },
                    onGitHosting = { hosting = true }, onFinish = {})
            } }
            click("Next")
            click("Add or import project")
            compose.onNodeWithText("Git checkout · Ready").assertExists()
            compose.onNodeWithText("GitHub Git access · Ready").assertExists()
            compose.onNodeWithText("GitHub CLI · Authenticated").assertExists()
            assertEquals(1, checks)
            state = state.copy(projectReadiness = mapOf(project.id to ProjectReadiness(Capability.READY, Capability.READY, Capability.MISSING)))
            compose.onNodeWithText("GitHub CLI · Missing gh").assertExists()
            compose.onNodeWithText("Copy login command").assertDoesNotExist()
            state = state.copy(projectReadiness = mapOf(project.id to ProjectReadiness(Capability.READY, Capability.READY, Capability.UNAUTHENTICATED)))
            compose.onNodeWithText("GitHub CLI · Not authenticated").assertExists()
            click("Copy login command")
            val clipboard = org.robolectric.RuntimeEnvironment.getApplication().getSystemService(android.content.ClipboardManager::class.java)
            assertEquals("gh auth login --hostname github.com --web", clipboard.primaryClip!!.getItemAt(0).text.toString())
            click("Git hosting settings")
            assertTrue(hosting)
            assertEquals(1, checks)
        }
    }

    @Test fun forgejoRemainsOptionalAndCanBeSavedAndTested() {
        var saved: RepositorySettings? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent {
                SetupWizard(connected(), {}, {}, { settings, _ -> saved = settings; null }, {},
                    onAddProject = {}, onCheckProject = {}, onGitHosting = {}, onFinish = {})
            } }
            click("Next")
            click("Forgejo (optional)")
            compose.onNode(hasSetTextAction() and hasText("Base URL")).performScrollTo().performTextInput("https://forge.example.org")
            click("Save and test Forgejo")
            compose.waitUntil(5_000) { saved != null }
            assertEquals("https://forge.example.org", saved!!.forgejo!!.base)
            click("Finish")
        }
    }
}
