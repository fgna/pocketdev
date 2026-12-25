package de.fgna.pocketdev

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.fgna.pocketdev.ssh.ShellActivity
import de.fgna.pocketdev.ui.SuggestedKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** #169: replies to password prompts stay hidden, are never kept, and one button says what is sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TerminalInputTest {
    @get:Rule val compose = createComposeRule()

    private var secret by mutableStateOf(false)
    private var session by mutableIntStateOf(0)
    private val sent = mutableListOf<String>()
    private var accept = true
    private val field get() = compose.onNode(hasSetTextAction())

    private fun show() = compose.setContent {
        key(session) {
            androidx.compose.foundation.layout.Column {
                TerminalInput(true, secret, { line, done -> sent += line; if (accept) done() }, { sent += it }, {}, { sent += "^C" })
            }
        }
    }

    private fun assertDraft(shown: String) = field.assert(hasText(shown, substring = false).or(hasTextExactly(shown, includeEditableText = true))
        .or(SemanticsMatcher("editable text is '$shown'") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text == shown
        }))

    @Test fun buttonNamesWhatIsSent() {
        show()
        compose.onNodeWithText("Enter ↵").performClick()
        assertEquals(listOf(""), sent)
        field.performTextInput("ls")
        compose.onNodeWithText("Enter ↵").assertDoesNotExist()
        compose.onNodeWithText("Send ↵").performClick()
        assertEquals(listOf("", "ls"), sent)
        assertDraft("")
    }

    @Test fun unsentOrdinaryDraftIsKept() {
        accept = false
        show()
        field.performTextInput("git status")
        compose.onNodeWithText("Send ↵").performClick()
        assertDraft("git status")
    }

    @Test fun secretPromptMasksAndForgetsTheReply() {
        accept = false
        secret = true
        show()
        field.performTextInput("hunter2")
        assertDraft("•••••••")
        compose.onNodeWithContentDescription("Show reply").performClick()
        assertDraft("hunter2")
        compose.onNodeWithText("Send ↵").performClick()
        assertEquals(listOf("hunter2"), sent)
        assertDraft("")
    }

    @Test fun repeatedPromptStartsHiddenAgain() {
        secret = true
        show()
        field.performTextInput("one")
        compose.onNodeWithContentDescription("Show reply").performClick()
        secret = false
        compose.waitForIdle()
        assertDraft("")
        secret = true
        compose.waitForIdle()
        field.performTextInput("two")
        assertDraft("•••")
    }

    @Test fun interruptAndDiscardClearAHiddenDraft() {
        show()
        compose.onNodeWithContentDescription("Hide reply").performClick()
        field.performTextInput("secret")
        assertDraft("••••••")
        compose.onNodeWithText("Discard").performClick()
        assertDraft("")
        compose.onNodeWithContentDescription("Hide reply").performClick()
        field.performTextInput("secret")
        compose.onNodeWithText("Ctrl-C").performClick()
        assertDraft("")
        assertEquals(listOf("^C"), sent)
    }

    /** #203 */
    @Test fun interruptStandsOutOnlyWhileACommandRunsAndAlwaysWorks() {
        var activity by mutableStateOf(ShellActivity.READY)
        var connected by mutableStateOf(true)
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                TerminalStatus(connected, activity)
                TerminalInput(connected, false, { _, _ -> }, {}, {}, { sent += "^C" }, commandRunning = activity == ShellActivity.RUNNING)
            }
        }
        fun shows(status: String, highlighted: Boolean) {
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Terminal status: $status").assertIsDisplayed()
            compose.onNodeWithText("Ctrl-C").assert(SemanticsMatcher.expectValue(SuggestedKey, highlighted))
        }
        shows("Ready", false)
        compose.onNodeWithText("Ctrl-C").performClick()
        activity = ShellActivity.RUNNING
        shows("Running", true)
        compose.onNodeWithText("Ctrl-C").performClick()
        assertEquals(listOf("^C", "^C"), sent)
        activity = ShellActivity.UNKNOWN
        shows("Unknown", false)
        connected = false
        for (last in ShellActivity.entries) {
            activity = last
            shows("Disconnected", false)
        }
        compose.onNodeWithText("Ctrl-C").assertIsNotEnabled()
    }

    @Test fun draftNeverReachesAnotherSession() {
        show()
        field.performTextInput("for the first program")
        session = 1
        compose.waitForIdle()
        assertDraft("")
    }
}
