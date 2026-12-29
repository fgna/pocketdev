package de.fgna.pocketdev.preview

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import de.fgna.pocketdev.Output
import de.fgna.pocketdev.PocketDevState
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ui.PocketDevTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Issue452WebPreviewUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun documentRootMustBeExplicitlySelectedBeforeStarting() {
        var selected: String? = null
        compose.setContent {
            PocketDevTheme { WebPreviewControls(WebPreviewState(), "project", true, { selected = it }, {}) }
        }
        compose.onNodeWithText("Web Preview").performClick()
        compose.onNodeWithText("Start preview").assertIsNotEnabled()
        assertNull(selected)
        compose.onNode(hasSetTextAction()).performTextInput("/srv/weather-app/dist")
        compose.onNodeWithText("Start preview").performClick()
        assertEquals("/srv/weather-app/dist", selected)
    }

    @Test fun outputCandidatesAreInertUntilExplicitlySelected() {
        var selected: String? = null
        val url = "http://localhost:3000/page?q=value#part"
        compose.setContent {
            PocketDevTheme { Column { Output(PocketDevState(), "Ready $url\nhttp://example.com:3000", {}, {}, { selected = it }) } }
        }
        compose.waitForIdle()
        assertNull(selected)
        compose.onNodeWithText("Web Preview · http://example.com:3000").assertDoesNotExist()
        compose.onNodeWithText("Web Preview · $url").performClick()
        assertEquals(url, selected)
    }

    @Test fun deviceCodeLoginOutputIsPreservedWithoutForwarding() {
        val output = "Open https://github.com/login/device and enter ABCD-EFGH"
        compose.setContent {
            PocketDevTheme { Column { Output(PocketDevState(), output, {}, {}, { error("must not forward a device-code URL") }) } }
        }
        compose.onNodeWithText(output).assertExists()
        compose.onNodeWithText("Web Preview", substring = true).assertDoesNotExist()
    }

    @Test fun readyUrlOpensExternalBrowserAndStopBelongsToPreview() {
        var opened: String? = null
        var stopped = 0
        val url = "http://127.0.0.1:43123/page?q=value#part"
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) { opened = uri }
            }) {
                PocketDevTheme {
                    Column { WebPreviewControls(WebPreviewState(phase = PreviewPhase.READY, projectId = "one", projectName = "Weather", browserUrl = url), "other", true, {}, { stopped++ }) }
                }
            }
        }
        assertNull(opened)
        compose.onNodeWithText("Web Preview").assertIsNotEnabled()
        compose.onNodeWithText("Web Preview · Weather · ready").assertExists()
        compose.onNodeWithText(url).performClick()
        assertEquals(url, opened)
        compose.onNodeWithText("Stop preview").performClick()
        assertEquals(1, stopped)
    }

    @Test fun anAppAloneOffersNoPreviewButARunningOneCanBeStopped() {
        val app = ProjectConfig("weather-app", "/srv/weather-app", "", "")
        assertEquals(listOf(false, true, true, true), listOf(
            app.offersWebPreview(true), app.offersWebPreview(false), app.copy(webPage = "/").offersWebPreview(true), app.copy(serverUpdate = "make up").offersWebPreview(true),
        ))
        var stopped = 0
        compose.setContent {
            PocketDevTheme { Column { WebPreviewControls(WebPreviewState(phase = PreviewPhase.READY, projectId = "one", projectName = "Weather"), "other", true, {}, { stopped++ }, offered = false) } }
        }
        compose.onNodeWithText("Web Preview").assertDoesNotExist()
        compose.onNodeWithText("Stop preview").performClick()
        assertEquals(1, stopped)
    }
}
