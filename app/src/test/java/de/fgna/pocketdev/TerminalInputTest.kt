package de.fgna.pocketdev

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.awaitCancellation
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

    @Test fun touchKeyboardSendsCompletionKeysWithoutSubmitting() {
        compose.setContent {
            var expanded by androidx.compose.runtime.remember { mutableStateOf(false) }
            Column {
                TerminalLiveInput(
                    enabled = true, keyboardOpen = expanded, maxKeyboardHeight = 270.dp,
                    onShowSystemKeyboard = {},
                    onToggleKeyboard = { expanded = !expanded },
                    onSend = { sent += it },
                    onArrow = { key, modifier -> sent += key.sequence(false, modifier) },
                    onEnter = { sent += "\r" },
                )
            }
        }
        compose.onNodeWithText("g").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show PocketDev keyboard").performClick()
        val arrows = listOf("Arrow left", "Arrow up", "Arrow down", "Arrow right").map {
            compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot()
        }
        assertTrue(arrows.all { it.top == arrows.first().top })
        assertTrue(arrows.zipWithNext().all { (left, right) -> left.right <= right.left })
        compose.onNodeWithText("g").performClick()
        compose.onNodeWithContentDescription("Complete with Tab").performClick()
        compose.onNodeWithText("Alt+→").performClick()
        compose.onNodeWithContentDescription("Arrow right").performClick()
        assertEquals(listOf("g", "\t", "\u001b[1;3C", "\u001b[C"), sent)
        compose.onNodeWithContentDescription("Hide keyboard").performClick()
        compose.onNodeWithText("g").assertDoesNotExist()
        compose.onNodeWithContentDescription("Enter").performClick()
        assertEquals("\r", sent.last())
    }

    @Test fun expandedKeyboardPinsSpaceLayerAndHideBelowTheSpecialKeys() {
        compose.setContent {
            var expanded by androidx.compose.runtime.remember { mutableStateOf(true) }
            Column {
                TerminalLiveInput(
                    enabled = true, keyboardOpen = expanded, maxKeyboardHeight = 270.dp,
                    onShowSystemKeyboard = {},
                    onToggleKeyboard = { expanded = !expanded },
                    onSend = { sent += it }, onArrow = { _, _ -> }, onEnter = {},
                )
            }
        }
        val accents = listOf("ä", "ö", "ü", "ß")
        val controls = listOf("CTRL-D", "CTRL-C", "CTRL-X")
        (accents + controls).forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        val toggle = compose.onNodeWithText("123")
        val space = compose.onNodeWithContentDescription("Space").getUnclippedBoundsInRoot()
        val layer = toggle.getUnclippedBoundsInRoot()
        val hide = compose.onNodeWithText("Hide").getUnclippedBoundsInRoot()
        assertTrue(hide.right <= layer.left && layer.right <= space.left)
        assertEquals(space.bottom, hide.bottom)

        toggle.performClick()
        (accents + controls).forEach { compose.onNodeWithText(it).performClick() }
        assertEquals(accents + listOf("\u0004", "\u0003", "\u0018"), sent)
        compose.onNodeWithText("ABC").performClick()
        (accents + controls).forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("Hide").performClick()
        compose.onNodeWithText("PocketDev").assertExists()
    }

    @Test fun resizingForKeyboardKeepsThePromptInTheViewportWithoutNewOutput() {
        val history = (1..45).joinToString("\n") { "History line $it" } + "\n"
        val transcript = history + "fish> git sw" + (1..22).joinToString("") { "\nSuggestion $it" }
        compose.setContent {
            var expanded by androidx.compose.runtime.remember { mutableStateOf(false) }
            var systemKeyboardShown by androidx.compose.runtime.remember { mutableStateOf(false) }
            Column(Modifier.height(if (systemKeyboardShown) 250.dp else 440.dp)) {
                TerminalOutput(
                    text = AnnotatedString(transcript), cursorOffset = history.length + 10, follow = true,
                    modifier = Modifier.weight(1f).testTag("terminal-viewport"),
                )
                TerminalLiveInput(
                    enabled = true, keyboardOpen = expanded, maxKeyboardHeight = 240.dp,
                    onShowSystemKeyboard = { systemKeyboardShown = !systemKeyboardShown },
                    onToggleKeyboard = { expanded = !expanded },
                    onSend = {}, onArrow = { _, _ -> }, onEnter = {},
                )
            }
        }
        fun promptViewportHeight(): Dp {
            val viewport = compose.onNodeWithTag("terminal-viewport").getUnclippedBoundsInRoot()
            val output = compose.onNodeWithText(transcript)
            val layout = mutableListOf<TextLayoutResult>()
            output.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            val top = output.getUnclippedBoundsInRoot().top
            val line = layout.single().getLineForOffset(history.length)
            with(compose.density) {
                val promptTop = top + layout.single().getLineTop(line).toDp()
                val promptBottom = top + layout.single().getLineBottom(line).toDp()
                assertTrue("Prompt is above the visible area", promptTop >= viewport.top)
                assertTrue("Prompt is below the visible area", promptBottom <= viewport.bottom)
            }
            return viewport.bottom - viewport.top
        }

        val initialHeight = promptViewportHeight()
        compose.onNodeWithText("PocketDev").performClick()
        assertTrue(promptViewportHeight() < initialHeight)
        compose.onNodeWithText("Hide").performClick()
        assertEquals(initialHeight, promptViewportHeight())
        compose.onNodeWithContentDescription("Show system keyboard").performClick()
        compose.onNodeWithText("Hide").assertDoesNotExist()
        assertTrue(promptViewportHeight() < initialHeight)
        compose.onNodeWithContentDescription("Show system keyboard").performClick()
        assertEquals(initialHeight, promptViewportHeight())
    }

    @Test fun systemKeyboardStartsOnRequestAndSendsTextLive() {
        var requested by mutableStateOf(false)
        var connection: InputConnection? = null
        compose.setContent {
            InterceptPlatformTextInput(interceptor = { request, _ ->
                connection = request.createInputConnection(EditorInfo())
                try {
                    awaitCancellation()
                } finally {
                    connection = null
                }
            }) {
                val focus = androidx.compose.runtime.remember { FocusRequester() }
                TerminalSystemInput(
                    buffer = androidx.compose.runtime.remember { TerminalImeBuffer() },
                    systemKeyboard = requested,
                    onSend = { sent += it },
                    onEnter = { sent += "\r" },
                    modifier = Modifier.focusRequester(focus),
                )
                androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
        compose.runOnIdle {
            assertNull(connection)
            requested = true
        }
        compose.runOnIdle { checkNotNull(connection).commitText("git ", 1) }
        compose.runOnIdle { checkNotNull(connection).setComposingText("st", 1) }
        compose.runOnIdle {
            assertEquals(listOf("git "), sent)
            checkNotNull(connection).commitText("status", 1)
        }
        compose.runOnIdle { checkNotNull(connection).deleteSurroundingText(1, 0) }
        compose.runOnIdle { checkNotNull(connection).performEditorAction(EditorInfo.IME_ACTION_SEND) }
        compose.runOnIdle {
            assertEquals(listOf("git ", "status", "\u007f", "\r"), sent)
            requested = false
        }
        compose.runOnIdle { assertNull(connection) }
    }

    @Test fun hardwareKeysUseTerminalSequences() {
        val hardware = TerminalHardwareKeys({ sent += it }, { key, modifier -> sent += key.sequence(true, modifier) })
        fun press(keyCode: Int, modifiers: Int = 0) = hardware.handle(
            android.view.KeyEvent(0, 0, android.view.KeyEvent.ACTION_DOWN, keyCode, 0, modifiers),
        )
        assertTrue(press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.META_ALT_ON))
        assertTrue(press(android.view.KeyEvent.KEYCODE_TAB, android.view.KeyEvent.META_SHIFT_ON))
        assertTrue(press(android.view.KeyEvent.KEYCODE_ENTER))
        assertEquals(listOf("\u001bOC", "\u001b[1;3C", "\u001b[Z", "\r"), sent)
    }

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

    @Test fun draftNeverReachesAnotherSession() {
        show()
        field.performTextInput("for the first program")
        session = 1
        compose.waitForIdle()
        assertDraft("")
    }
}
