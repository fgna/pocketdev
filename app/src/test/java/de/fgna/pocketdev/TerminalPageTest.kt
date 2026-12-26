package de.fgna.pocketdev

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ui.PocketDevTheme
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** #238: the ways of typing into a terminal, on the page and against a real shell. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerminalPageTest {
    @get:Rule val compose = createComposeRule()

    private fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
        compose.waitForIdle()
        File(folder).mkdirs()
        File(folder, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun typesLiveOrThroughTheTextField() = LocalSshd().use { sshd ->
        FakeAndroidKeyStore.install()
        val app = RuntimeEnvironment.getApplication()
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        vm.setPocketDevKeyboard(true)
        vm.add(TerminalPlace("t", "app", sshd.profile, sshd.home.path))
        compose.setContent { PocketDevTheme { PtyTerminalScreen(vm) {} } }
        val terminal = vm.state.value.selected!!.controller
        fun waitFor(condition: () -> Boolean) = compose.waitUntil(60_000) { condition() }
        waitFor { terminal.state.value.activity == de.fgna.pocketdev.ssh.ShellActivity.READY }
        compose.onNodeWithText("Command or reply").assertDoesNotExist()

        // The keyboard opens on a tap, and Ctrl-C stays in sight with it.
        compose.onNode(SemanticsMatcher("opens the keyboard") { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == "Show terminal keyboard" })
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        for (key in listOf("e", "c", "h", "o", "Space")) compose.onNodeWithContentDescription(key).performClick()
        waitFor { "echo" in terminal.state.value.output }
        compose.onNodeWithText("Ctrl-C").assertIsDisplayed()
        compose.onNodeWithText("Hide").assertIsDisplayed()
        picture("terminal-live")
        compose.onNodeWithContentDescription("k").performClick()
        compose.onNodeWithText("Enter ↵").performClick()
        waitFor { terminal.state.value.output.lines().any { it.trim() == "k" } }

        // A question for a secret gets its own hidden field, without what waits in the text field.
        compose.onNodeWithText("Use text field").performClick()
        compose.onNodeWithText("Hide").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("a long command")
        picture("terminal-field")
        compose.onNodeWithText("Type live").performClick()
        compose.onNodeWithText("Hide").assertIsDisplayed()
        terminal.sendLive("read -sp 'Password: ' x; echo \"[\$x]\"\r")
        waitFor { terminal.state.value.secretPrompt }
        compose.onNodeWithText("Hidden reply").assertIsDisplayed()
        picture("terminal-secret")
        compose.onNode(hasSetTextAction()).performTextInput("pw")
        compose.onNodeWithText("Send ↵").performClick()
        waitFor { "[pw]" in terminal.state.value.output }
        compose.waitForIdle()
        compose.onNodeWithText("Hidden reply").assertDoesNotExist()
        compose.onNodeWithText("Use text field").performClick()
        compose.onNode(hasSetTextAction()).assert(hasText("a long command"))
        assertTrue(TerminalsViewModel(app).state.value.useTextField)
        assertFalse(terminal.state.value.secretPrompt)
        vm.close(vm.state.value.selectedId!!)
    }

    /** #256 */
    @Test fun aHiddenQuestionComesIntoSightWithItsOwnEmptyField() = LocalSshd().use { sshd ->
        FakeAndroidKeyStore.install()
        val app = RuntimeEnvironment.getApplication()
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        vm.setTextField(true)
        vm.add(TerminalPlace("t", "app", sshd.profile, sshd.home.path))
        compose.setContent { PocketDevTheme { PtyTerminalScreen(vm) {} } }
        val terminal = vm.state.value.selected!!.controller
        fun waitFor(condition: () -> Boolean) = compose.waitUntil(60_000) { condition() }
        fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        val running = de.fgna.pocketdev.ssh.ShellActivity.RUNNING
        waitFor { terminal.state.value.activity == de.fgna.pocketdev.ssh.ShellActivity.READY }

        terminal.sendLine("sleep 4; read -p 'Overwrite? [y/N] ' a; read -sp 'Password: ' x; echo \"[\$a\$x]\"")
        waitFor { terminal.state.value.activity == running && shown("A command is running") }
        compose.onNodeWithText("A command is running").assertIsNotEnabled()
        picture("terminal-busy")
        waitFor { terminal.state.value.takesLine && shown("Command or reply") }
        compose.onNode(hasSetTextAction()).assertIsEnabled()

        compose.onNode(hasSetTextAction()).performTextInput("sudo next")
        terminal.send("y\r")
        waitFor { shown("Hidden reply") }
        compose.onNodeWithText("Enter ↵").assertIsDisplayed()
        picture("terminal-asked")
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("pw")
        compose.onNodeWithText("Send ↵").performClick()
        waitFor { "[ypw]" in terminal.state.value.output }
        waitFor { shown("Command or reply") }
        compose.onNode(hasSetTextAction()).assert(hasText("sudo next"))
        vm.close(vm.state.value.selectedId!!)
    }
}
