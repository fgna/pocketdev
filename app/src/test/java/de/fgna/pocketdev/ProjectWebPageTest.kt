package de.fgna.pocketdev

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import de.fgna.pocketdev.data.ProjectConfigCodec
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.ProjectWebPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ProjectWebPageTest {
    @get:Rule val compose = createComposeRule()
    private val project = ProjectConfig(
        id = "one", name = "Board", remotePath = "/srv/board", testCommand = "true", buildCommand = "true",
        webPage = "http://192.168.1.2:8790/#key|with,marks",
    )

    @Test fun portMeansTheSshHostAndAddressesStayAsTheyAre() {
        assertEquals("http://192.168.1.2:8790/", ProjectWebPage.resolve(" 8790 ", "192.168.1.2"))
        assertEquals("http://server.lan:8790/#key", ProjectWebPage.resolve(":8790/#key", "server.lan"))
        assertEquals("http://[fd00::2]:80/", ProjectWebPage.resolve("80", "fd00::2"))
        assertEquals("https://example.org/a?b=c", ProjectWebPage.resolve("https://example.org/a?b=c", "server"))
        assertNull(ProjectWebPage.resolve("  ", "server"))
    }

    @Test fun anythingElseIsRefused() {
        listOf("0", "70000", "javascript:alert(1)", "file:///etc/passwd", "intent://x", "http://", "http://user:pw@host/", "my page").forEach {
            assertTrue(it, runCatching { ProjectWebPage.validateOptional(it) }.isFailure)
        }
    }

    @Test fun pageSurvivesReloadAndOlderRowsStillLoad() {
        val row = ProjectConfigCodec.encode(listOf(project))
        assertEquals(listOf(project), ProjectConfigCodec.decode(row))
        val older = row.split("|").dropLast(1).joinToString("|")
        assertEquals(listOf(project.copy(webPage = "")), ProjectConfigCodec.decode(older))
    }

    @Test fun editorKeepsAndValidatesThePage() {
        val editor = ProjectEditorState(name = "Board", remotePath = "/srv/board", webPage = " 8790 ")
        assertEquals("8790", editor.toProject().webPage)
        assertTrue(runCatching { editor.copy(webPage = "my page").toProject() }.isFailure)
    }

    @Test fun buttonOpensTheBrowserAndIsAbsentWithoutAPage() {
        compose.setContent {
            WebPageButton("", "server.lan")
            WebPageButton("8790", "server.lan")
        }
        compose.onAllNodesWithText("Open web page").assertCountEquals(1)
        compose.onNodeWithText("Open web page").performClick()
        val intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("http://server.lan:8790/", intent.dataString)
    }
}
