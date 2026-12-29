package de.fgna.pocketdev

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.awaitCancellation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.ssh.ShellActivity
import de.fgna.pocketdev.ui.SuggestedKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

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
                TerminalInput(true, secret, { line, done -> sent += line; if (accept) done() }, { sent += it }, { _, _ -> }, { sent += "^C" }, onNoSecret = { secret = false })
            }
        }
    }

    private fun assertDraft(shown: String) = field.assert(hasText(shown, substring = false).or(hasTextExactly(shown, includeEditableText = true))
        .or(SemanticsMatcher("editable text is '$shown'") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text == shown
        }))

    @Test fun copyMenuUsesCompletedCommandAndRecentLines() {
        val lines = (1..22).map { "Line $it" }
        var state by mutableStateOf(PtyTerminalState(output = lines.joinToString("\n")))
        compose.setContent { TerminalCopyMenu(state) { sent += it } }
        fun openMenu() = compose.onNodeWithContentDescription("Copy terminal text").performClick()
        openMenu()
        compose.onNodeWithText("Last command and output").assertIsNotEnabled()
        for (count in listOf(5, 10, 20)) {
            compose.onNodeWithText("Last $count lines").performClick()
            assertEquals(lines.takeLast(count).joinToString("\n"), sent.last())
            openMenu()
        }
        compose.runOnIdle {
            state = state.copy(
                lastCommandAndOutput = "fish> pwd\n/tmp", activity = ShellActivity.RUNNING, output = "fish> sleep 1",
            )
        }
        compose.onNodeWithText("Last command and output").performClick()
        assertEquals("fish> pwd\n/tmp", sent.last())
        openMenu()
        compose.onNodeWithText("Last 20 lines").performClick()
        assertEquals("fish> sleep 1", sent.last())
    }

    @Test fun keysAreTheSameWithAndWithoutTheTextField() {
        compose.setContent {
            Column(Modifier.width(360.dp)) {
                TerminalKeys(
                    true, false, { sent += it }, { key, modifier -> sent += key.sequence(false, modifier) },
                    onInterrupt = { sent += "^C" }, onPaste = { sent += "paste" }, onEnter = { sent += "\r" },
                )
            }
        }
        // In reach without scrolling, also on a narrow phone.
        for (key in listOf("Ctrl-C", "Tab", "→", "Enter ↵")) compose.onNodeWithText(key).assertIsDisplayed().performClick()
        assertEquals(listOf("^C", "\t", "\u001b[C", "\r"), sent)
        sent.clear()
        for (key in listOf("Alt →", "Paste", "⇧Tab", "Ctrl-X")) compose.onNodeWithText(key).performScrollTo().performClick()
        assertEquals(listOf("\u001b[1;3C", "paste", "\u001b[Z", "\u0018"), sent)
    }

    @Test fun pocketDevKeyboardTypesAndKeepsItsKeysLargeEnough() {
        var height by mutableStateOf(TERMINAL_KEYBOARD_HEIGHT)
        var hidden = false
        compose.setContent { Column(Modifier.width(360.dp)) { TerminalKeyboard(true, height, { hidden = true }) { sent += it } } }
        for (key in listOf("g", "Shift", "G", "g", "Space", "Backspace")) compose.onNodeWithContentDescription(key).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("g", "G", "g", " ", "\u007f"), sent)
        compose.onNodeWithText("123").performClick()
        for (key in listOf("ä", "1")) compose.onNodeWithText(key).performClick()
        assertEquals(listOf("ä", "1"), sent.takeLast(2))
        compose.onNodeWithText("ABC").performClick()
        // On a low screen the letters scroll, and Hide stays visible.
        height = 120.dp
        compose.waitForIdle()
        compose.onNodeWithText("m").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals("m", sent.last())
        compose.onNodeWithText("Hide").assertIsDisplayed().performClick()
        assertTrue(hidden)
    }

    /** A question for a secret that is none must not end the typing. */
    @Test fun aWrongAlarmCanBeDismissed() {
        secret = true
        show()
        compose.onNodeWithText("Not a secret").performClick()
        compose.waitForIdle()
        assertFalse(secret)
        compose.onNodeWithText("Not a secret").assertDoesNotExist()
    }

    /** #256: no mode has to be switched on for it, and a tap still opens the keyboard. */
    @OptIn(ExperimentalTestApi::class)
    @Config(shadows = [NoMagnifier::class])
    @Test fun aLongPressSelectsTextToCopy() {
        var taps = 0
        compose.setContent {
            TerminalOutput(AnnotatedString("Compiling the app\nDone"), null, Modifier.height(200.dp).pointerInput(Unit) { detectTapGestures { taps++ } })
        }
        val clipboard = org.robolectric.RuntimeEnvironment.getApplication().getSystemService(android.content.ClipboardManager::class.java)
        val word = androidx.compose.ui.geometry.Offset(12f, 6f)
        val output = compose.onNodeWithText("Compiling", substring = true)
        output.performTouchInput { click(word) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(1, taps) }
        output.performTouchInput { longClick(word) }
        compose.waitForIdle()
        output.performKeyInput { withKeyDown(androidx.compose.ui.input.key.Key.CtrlLeft) { pressKey(androidx.compose.ui.input.key.Key.C) } }
        compose.waitUntil(5_000) { clipboard.primaryClip != null }
        assertEquals("Compiling", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertEquals(1, taps)
    }

    /** #477: a new line must not be shown once with the page still at its old place. */
    @Test fun thePageFollowsNewLinesWhileItIsMeasured() {
        var lines by mutableIntStateOf(60)
        val scroll = androidx.compose.foundation.ScrollState(0)
        compose.setContent {
            TerminalOutput(AnnotatedString((1..lines).joinToString("\n") { "Line $it" }), null, Modifier.height(200.dp), scroll)
        }
        compose.waitForIdle()
        // Called right after the measuring, before anything else can move the page.
        val measured = java.util.Collections.synchronizedSet(mutableSetOf<Pair<Int, Int>>())
        val watching = androidx.compose.runtime.snapshots.Snapshot.registerApplyObserver { _, _ -> measured += scroll.value to scroll.maxValue }
        for (count in listOf(63, 61)) {
            compose.runOnIdle { lines = count }
            compose.waitForIdle()
        }
        watching.dispose()
        assertEquals("Not every change was seen: $measured", 3, measured.map { it.second }.toSet().size)
        assertEquals(emptyList<Pair<Int, Int>>(), measured.filter { (at, bottom) -> at != bottom })
    }

    @Test fun resizingForKeyboardKeepsThePromptInTheViewportWithoutNewOutput() {
        val history = (1..45).joinToString("\n") { "History line $it" } + "\n"
        val transcript = history + "fish> git sw" + (1..22).joinToString("") { "\nSuggestion $it" }
        var expanded by mutableStateOf(false)
        var systemKeyboardShown by mutableStateOf(false)
        compose.setContent {
            Column(Modifier.height(if (systemKeyboardShown) 250.dp else 440.dp)) {
                TerminalOutput(
                    text = AnnotatedString(transcript), cursorOffset = history.length + 10,
                    modifier = Modifier.weight(1f).testTag("terminal-viewport"),
                )
                if (expanded) TerminalKeyboard(true, 240.dp, { expanded = false }) {}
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
        compose.runOnIdle { expanded = true }
        assertTrue(promptViewportHeight() < initialHeight)
        compose.onNodeWithText("Hide").performClick()
        assertEquals(initialHeight, promptViewportHeight())
        compose.runOnIdle { systemKeyboardShown = true }
        compose.onNodeWithText("Hide").assertDoesNotExist()
        assertTrue(promptViewportHeight() < initialHeight)
        compose.runOnIdle { systemKeyboardShown = false }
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
                    onType = { sent += it },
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
            assertEquals("each letter is sent at once", listOf("git ", "st"), sent)
            checkNotNull(connection).setComposingText("sta😀", 1)
        }
        // The keyboard replaces the word by its suggestion.
        compose.runOnIdle { checkNotNull(connection).commitText("status", 1) }
        compose.runOnIdle { checkNotNull(connection).deleteSurroundingText(1, 0) }
        compose.runOnIdle { checkNotNull(connection).commitText("a\n\tb", 1) }
        compose.runOnIdle { checkNotNull(connection).performEditorAction(EditorInfo.IME_ACTION_SEND) }
        compose.runOnIdle {
            assertEquals(listOf("git ", "st", "a😀", "\u007f", "tus", "\u007f", "a\n\tb", "\r"), sent)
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

    @Test fun theHiddenKeyboardIsNotOfferedAndAnEarlierChoiceDoesNotCount() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val vm = TerminalsViewModel(app)
        var menu by mutableStateOf(false)
        compose.setContent {
            val state by vm.state.collectAsState()
            if (menu) SettingsMenu(PocketDevState(), NightshiftState(), 0, state.usePocketDevKeyboard, vm::setPocketDevKeyboard, {}, {})
            else TerminalKeyboardSetting(state.usePocketDevKeyboard, vm::setPocketDevKeyboard)
        }
        compose.onNodeWithText("Off: the Android keyboard is used", substring = false).assertExists()
        compose.onNodeWithText("PocketDev terminal keyboard").assertIsOff().performClick()
        compose.onNodeWithText("PocketDev terminal keyboard").assertIsOn()
        assertFalse(TerminalsViewModel(app).state.value.usePocketDevKeyboard)
        menu = true
        compose.onNodeWithText("Setup wizard").assertExists()
        compose.onNodeWithText("PocketDev terminal keyboard").assertDoesNotExist()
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

    /** #256: the field is for the program that waits for a line, not for any running command. */
    @Test fun theFieldIsInactiveWhileACommandRunsWithoutAQuestion() {
        var running by mutableStateOf(false)
        var takesLine by mutableStateOf(true)
        compose.setContent {
            Column { TerminalInput(true, false, { line, done -> sent += line; done() }, {}, { _, _ -> }, {}, commandRunning = running, takesLine = takesLine) }
        }
        fun suggested(text: String, value: Boolean) = compose.onNodeWithText(text).assert(SemanticsMatcher.expectValue(SuggestedKey, value))
        field.performTextInput("next")
        suggested("Send ↵", true)
        running = true
        takesLine = false
        compose.waitUntil(5_000) { compose.onAllNodesWithText("A command is running").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("A command is running").assertIsNotEnabled()
        suggested("Send ↵", false).assertIsNotEnabled()
        suggested("Ctrl-C", true).assertIsEnabled()

        // The program asks: the draft is still there, and only Send stands out.
        takesLine = true
        compose.waitForIdle()
        assertDraft("next")
        suggested("Ctrl-C", false)
        suggested("Send ↵", true).performClick()
        assertEquals(listOf("next"), sent)
    }

    /** #203 */
    @Test fun interruptStandsOutOnlyWhileACommandRunsAndAlwaysWorks() {
        var activity by mutableStateOf(ShellActivity.READY)
        var connected by mutableStateOf(true)
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                TerminalStatus(connected, activity)
                TerminalInput(connected, false, { _, _ -> }, {}, { _, _ -> }, { sent += "^C" }, commandRunning = activity == ShellActivity.RUNNING)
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

/** Robolectric has no surface for the magnifier of Android's text selection. */
@Implements(android.widget.Magnifier::class)
class NoMagnifier {
    @Implementation fun show(x: Float, y: Float) = Unit
    @Implementation fun show(x: Float, y: Float, magnifierX: Float, magnifierY: Float) = Unit
    @Implementation fun update() = Unit
    @Implementation fun dismiss() = Unit
}
