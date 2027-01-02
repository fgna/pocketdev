package de.fgna.pocketdev

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ui.PocketDevTheme
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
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

    /** #260: one tap copies command output without sending keys or disturbing the draft. */
    @Test fun copiesTheLastOutputIncludingScrollbackAndARunningCommand() = LocalSshd().use { sshd ->
        FakeAndroidKeyStore.install()
        val app = RuntimeEnvironment.getApplication()
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        vm.setTextField(true)
        vm.add(TerminalPlace("t", "app", sshd.profile, sshd.home.path))
        compose.setContent { PocketDevTheme { PtyTerminalScreen(vm) {} } }
        val terminal = vm.state.value.selected!!.controller
        val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
        // SSH posts to Android's main looper separately from Compose's frame clock.
        fun waitFor(condition: () -> Boolean) = try {
            compose.waitUntil(60_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                condition()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            // #373: happens now and then on GitHub only, so the state has to be in the log.
            val seen = terminal.state.value
            throw AssertionError("Still waiting. ${seen.activity}, error=${seen.error}, to copy: ${seen.copyableOutput.toList()}\nTerminal: ${seen.output.takeLast(1500)}", error)
        }
        fun copy(expected: String) {
            compose.waitForIdle()
            assertEquals("Live output before Copy", expected, terminal.state.value.copyableOutput)
            compose.onNodeWithText("Copy").assertIsEnabled().performClick()
            compose.waitForIdle()
            waitFor { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == expected }
            assertEquals(expected, clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
        fun completed(expected: String) = waitFor {
            terminal.state.value.activity == de.fgna.pocketdev.ssh.ShellActivity.READY && terminal.state.value.copyableOutput == expected
        }
        try {
            waitFor { terminal.state.value.activity == de.fgna.pocketdev.ssh.ShellActivity.READY }
            compose.onNodeWithText("Copy").assertIsNotEnabled()
            terminal.sendLine("printf 'first output\\n'")
            completed("first output\n")
            copy("first output\n")
            terminal.sendLine("printf '  second  \\n\\nlast '")
            completed("  second  \n\nlast ")
            compose.onNode(hasSetTextAction()).performTextInput("an unsent draft")
            copy("  second  \n\nlast ")
            compose.onNode(hasSetTextAction()).assert(hasText("an unsent draft"))

            val longOutput = (1..80).joinToString("") { "line $it\n" }
            terminal.sendLine("for i in {1..80}; do printf 'line %s\\n' \"\$i\"; done")
            completed(longOutput)
            copy(longOutput)

            terminal.sendLine("printf 'in progress'; read -r reply; printf '\\nfinished\\n'")
            waitFor { terminal.state.value.activity == de.fgna.pocketdev.ssh.ShellActivity.RUNNING && terminal.state.value.copyableOutput == "in progress" }
            // The menu still has the previous completed command while Copy follows the live one.
            val previous = requireNotNull(terminal.state.value.lastCommandAndOutput)
            assertTrue(previous.endsWith(longOutput.trimEnd()))
            compose.onNodeWithContentDescription("Copy terminal text").performClick()
            compose.onNodeWithText("Last command and output").assertIsEnabled().performClick()
            waitFor { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == previous }
            copy("in progress")
            assertEquals(de.fgna.pocketdev.ssh.ShellActivity.RUNNING, terminal.state.value.activity)
            assertEquals("an unsent draft", terminal.draft.value)
            // An echoed probe confirms the server has processed earlier writes and still waits in the same read.
            terminal.send("probe")
            waitFor { terminal.state.value.copyableOutput == "in progressprobe" }
            assertEquals(de.fgna.pocketdev.ssh.ShellActivity.RUNNING, terminal.state.value.activity)
            terminal.send("\r")
            completed("in progressprobe\n\nfinished\n")

            terminal.sendLine(":")
            completed("")
            compose.onNodeWithText("Copy").assertIsNotEnabled()
            assertEquals("in progress", clipboard.primaryClip!!.getItemAt(0).text.toString())
        } finally {
            vm.close(vm.state.value.selectedId!!)
        }
    }

    @Test fun copyWithUnknownStatusTakesTheWholeTerminal(): Unit = LocalSshd(options = "ForceCommand /bin/sh -i").use { sshd ->
        FakeAndroidKeyStore.install()
        val app = RuntimeEnvironment.getApplication()
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        vm.setTextField(true)
        vm.add(TerminalPlace("t", "app", sshd.profile, sshd.home.path))
        compose.setContent { PocketDevTheme { PtyTerminalScreen(vm) {} } }
        val terminal = vm.state.value.selected!!.controller
        val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
        try {
            compose.waitUntil(60_000) { terminal.state.value.display != null }
            // Set the prompt separately so the startup resize cannot clip the command under test.
            terminal.sendLine("PS1='COPY-PROMPT> '")
            compose.waitUntil(60_000) { terminal.state.value.copyableOutput.endsWith("COPY-PROMPT> ") }
            compose.waitForIdle()
            terminal.sendLine("printf 'unknown-output\\n'")
            compose.waitUntil(60_000) {
                terminal.state.value.copyableOutput.let { it.contains("\nunknown-output\n") && it.endsWith("COPY-PROMPT> ") }
            }
            compose.onNodeWithContentDescription("Terminal status: Unknown").assertExists()
            compose.onNode(hasSetTextAction()).performTextInput("keep this")
            val output = terminal.state.value.copyableOutput
            assertTrue(output, output.contains("printf 'unknown-output\\n'"))
            assertTrue(output.contains("\nunknown-output\n"))
            compose.onNodeWithText("Copy").performClick()
            compose.waitUntil(5_000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == output }
            compose.onNode(hasSetTextAction()).assert(hasText("keep this"))
        } finally {
            vm.close(vm.state.value.selectedId!!)
        }
    }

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

        // #477: what a program is still drawing stays out of sight, unless it never says that it is done.
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val watching = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch { terminal.state.collect { seen += it.output } }
        terminal.sendLive("printf '\\033[?2026hha'; sleep 0.3; printf 'lf\\033[?2026l\\n\\033[?2026hun'; sleep 3; echo done\r")
        waitFor { seen.any { it.endsWith("\nun") } }
        assertTrue(seen.any { it.endsWith("\nhalf") })
        assertFalse(seen.any { it.endsWith("\nha") })
        waitFor { "undone" in terminal.state.value.output }
        watching.cancel()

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

    /** #276 */
    @Test fun aNewTerminalAsksForTheServerIfThereAreSeveral() = LocalSshd().use { sshd ->
        FakeAndroidKeyStore.install()
        val app = RuntimeEnvironment.getApplication()
        val one = sshd.profile.copy(name = "build-box")
        val two = sshd.profile.copy(name = "web-box", id = "two")
        for (server in listOf(one, two)) SshProfileRepository(app).save(server, sshd.clientKey)
        val project = File(sshd.home, "app").apply { mkdirs() }
        val vm = TerminalsViewModel(app)
        vm.add(TerminalPlace("t", "app", one, project.path))
        val signedIn = ServerConnection(hasSecret = true)
        var state by androidx.compose.runtime.mutableStateOf(PocketDevState(servers = listOf(one), connections = mapOf(one.id to signedIn)))
        compose.setContent { PocketDevTheme { PtyTerminalScreen(vm, state::terminalServers) {} } }
        fun new() = compose.onNodeWithContentDescription("New terminal").performClick()
        new()
        assertTrue(vm.state.value.open.map { it.place }.let { it.size == 2 && it[0] == it[1] })

        state = PocketDevState(
            servers = listOf(two, one, one.copy(name = "new-box", id = "three", hostKeySha256 = ""), one.copy(name = "old-box", id = "four")),
            connections = mapOf(one.id to signedIn, "two" to signedIn, "three" to signedIn),
        )
        compose.waitForIdle()
        org.junit.Assert.assertEquals(listOf("build-box", "web-box", "new-box", "old-box"), state.terminalServers(one.id).map { it.profile.label })
        new()
        compose.onNode(hasText("new-box") and hasText("Check it under Servers first")).assertIsNotEnabled()
        compose.onNode(hasText("old-box") and hasText("No sign-in data")).assertIsNotEnabled()
        compose.onNode(hasText("web-box") and hasText("Home directory")).performClick()
        val other = vm.state.value.selected!!
        // Compose's own waiting does not run what comes back to Android's main thread.
        fun waitFor(condition: () -> Boolean) = compose.waitUntil(30_000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); condition() }
        waitFor { other.controller.state.value.activity == de.fgna.pocketdev.ssh.ShellActivity.READY }
        // The path itself would be wrapped on this narrow screen.
        other.controller.sendLine("[ \"\$PWD\" = '${sshd.home.path}' ] && echo at\"\"home")
        waitFor { "athome" in other.controller.state.value.output }
        compose.onNodeWithText("Terminal · build-box", substring = true).assertExists()
        compose.onNodeWithText("web-box", substring = true).assertExists()
        picture("terminal-servers")
        compose.onNodeWithContentDescription("New terminal").assertIsDisplayed()
        // Another terminal on the current server also starts at home.
        compose.onNodeWithText("Terminal · build-box", substring = true).performScrollTo().performClick()
        new()
        compose.onNode(hasText("build-box") and hasText("~")).performClick()
        org.junit.Assert.assertEquals("~", vm.state.value.selected!!.place.directory)
        vm.state.value.open.forEach { vm.close(it.id) }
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
