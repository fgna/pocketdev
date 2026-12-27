package de.fgna.pocketdev

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.WorkspaceTab
import de.fgna.pocketdev.project.WorkspaceTabSelection
import de.fgna.pocketdev.ssh.CommandUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** #255: any part of the command output can be selected and copied, without a button or a mode for it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, shadows = [NoMagnifier::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real character widths.
class WorkspaceOutputTest {
    @get:Rule val compose = createComposeRule()

    private val output = "first line\n    indented  text\nthird line" + (4..60).joinToString("") { "\nline $it" }
    private val state = PocketDevState(
        tabSelection = WorkspaceTabSelection(listOf(WorkspaceTab("tab", "project")), "tab"),
        sessions = mapOf("tab" to ProjectSessionState(CommandUiState(exitCode = 0))),
    )
    private var copiedByButton: String? = null
    private val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)

    private fun show() = compose.setContent {
        Column(Modifier.width(360.dp).height(300.dp).verticalScroll(rememberScrollState())) {
            Output(state, output, { copiedByButton = it }, {})
        }
    }

    private fun copySelection(): String {
        compose.waitForIdle()
        compose.onNodeWithText(output).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        compose.waitUntil(5_000) { clipboard.primaryClip != null }
        return clipboard.primaryClip!!.getItemAt(0).text.toString()
    }

    @Test fun aLongPressSelectsOneWord() {
        show()
        compose.onNodeWithText(output).performTouchInput { longClick(Offset(3f, 6f)) }
        assertEquals("first", copySelection())
    }

    @Test fun aSelectionAcrossLinesKeepsSpacesAndLineBreaks() {
        show()
        val line = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { layout ->
            compose.onNodeWithText(output).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layout)
        }.single()
        fun at(text: String) = line.getBoundingBox(output.indexOf(text) + 1).center
        compose.onNodeWithText(output).performTouchInput {
            down(at("line"))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveTo(at("indented"))
            moveTo(at("third"))
            up()
        }
        assertEquals("line\n    indented  text\nthird", copySelection())
    }

    @Test fun scrollingAndCopyingEverythingWorkAsBefore() {
        show()
        compose.onNodeWithText("Copy").assertIsDisplayed().performClick()
        assertEquals(output, copiedByButton)
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        compose.onNodeWithText("Copy").assertIsNotDisplayed()
        assertNull(clipboard.primaryClip)
    }
}
