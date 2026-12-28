package de.fgna.pocketdev.ssh

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #203: only what the shell of this session reports counts as evidence. */
class ShellLifecycleTest {
    private val screen = TerminalScreen(80, 24)
    private val lifecycle = ShellLifecycle("abc")
    private val transcript = TerminalCommandTranscript()
    private val sent = mutableListOf<String>()
    private var accepts = true

    init {
        screen.onControlString = { control ->
            lifecycle.accept(
                control, { hooks -> accepts.also { if (it) { sent += hooks; screen.mark() } } }, { screen.rewind() },
            )?.let { transcript.onActivity(it, screen) }
        }
    }

    private fun event(event: String, token: String = "abc") { screen.accept("\u001b]7203;$token;$event\u0007") }

    @Test fun copiesOnlyTheLatestCommandBetweenItsOrderedMarkers() {
        event("R")
        assertEquals("", screen.copyableOutput(lifecycle.activity))
        screen.consume("$ first\r\n\u001b]7203;abc;C\u0007one\r\n\u001b]7203;abc;R\u0007$ ")
        assertEquals("one\n", screen.copyableOutput(lifecycle.activity))
        assertEquals("$ first\none", transcript.lastCompleted)
        screen.consume("second\r\n\u001b]7203;abc;C\u0007  two  \r\n\r\nthree ")
        event("R", "other")
        assertEquals(ShellActivity.RUNNING, lifecycle.activity)
        assertEquals("  two  \n\nthree ", screen.copyableOutput(lifecycle.activity))
        event("R")
        screen.consume("$ next draft")
        assertEquals("  two  \n\nthree ", screen.copyableOutput(lifecycle.activity))
        screen.consume("\r\n\u001b]7203;abc;C\u0007\u001b]7203;abc;R\u0007$ ")
        assertEquals("a command without output replaces the old output", "", screen.copyableOutput(lifecycle.activity))
    }

    @Test fun unknownCopiesAllTerminalTextInsteadOfUnprovenBoundaries() {
        screen.consume("$ first\r\nold\r\n")
        event("C")
        screen.consume("new\r\n$ ")
        assertEquals("$ first\nold\nnew\n$ ", screen.copyableOutput(lifecycle.activity))
    }

    @Test fun followsCommandsFromPromptToPrompt() {
        assertEquals(ShellActivity.UNKNOWN, lifecycle.activity)
        assertTrue(lifecycle.initializing)
        event("S;bash")
        assertEquals(1, sent.size)
        assertTrue(lifecycle.initializing)
        assertEquals("a known shell is not a ready one", ShellActivity.UNKNOWN, lifecycle.activity)
        event("R")
        assertFalse(lifecycle.initializing)
        assertEquals(ShellActivity.READY, lifecycle.activity)
        event("C")
        screen.accept("output\n$ ")
        assertEquals("text is no evidence", ShellActivity.RUNNING, lifecycle.activity)
        event("R")
        assertEquals(ShellActivity.READY, lifecycle.activity)
    }

    @Test fun ignoresOtherSessionsAndUnprovenCommands() {
        event("C")
        assertEquals("the end of this command could not be reported", ShellActivity.UNKNOWN, lifecycle.activity)
        event("R", token = "other")
        screen.accept("\u001b]133;A\u0007")
        assertEquals(ShellActivity.UNKNOWN, lifecycle.activity)
        event("R")
        event("C")
        event("R", token = "other")
        assertEquals(ShellActivity.RUNNING, lifecycle.activity)
    }

    @Test fun unsupportedShellsStayUnknown() {
        for (shell in listOf("", "dash", "tcsh", "tmux: client")) event("S;$shell")
        assertTrue(sent.isEmpty())
        event("S;-bash")
        event("U")
        assertEquals(ShellActivity.UNKNOWN, lifecycle.activity)
        assertNull(lifecycle.hooks("sh"))
        assertEquals(lifecycle.hooks("zsh"), lifecycle.hooks("/bin/-zsh"))
    }

    @Test fun hidesTheSetupButNothingElse() {
        screen.accept("Welcome\n")
        event("S;zsh")
        screen.accept("$ __pd_ready(){ ...\n")
        event("R")
        screen.accept("$ ")
        assertEquals("Welcome\n$", screen.render())
        event("C")
        screen.accept("ls\nfile\n")
        event("R")
        assertEquals("Welcome\n$ ls\nfile", screen.render())
    }

    @Test fun startupAndHookEchoesAreHiddenBeforeTheFirstPrompt() {
        for (shell in listOf("bash", "dash")) for (resize in listOf(false, true)) {
            val startupScreen = TerminalScreen()
            val startup = ShellLifecycle("startup")
            val earlier = (1..12).joinToString("\n", postfix = "\n") { "earlier $it" }
            startupScreen.consume(earlier.replace("\n", "\r\n"))
            startupScreen.mark()
            startupScreen.onControlString = { control ->
                startup.accept(control,
                    install = { startupScreen.mark(); true },
                    installed = { startupScreen.rewind() },
                    reported = { startupScreen.rewind() },
                )
            }
            startupScreen.consume("$ cd || internal startup command\r\n")
            assertTrue(startup.initializing)
            if (resize) startupScreen.resize(40, 8)
            startupScreen.consume("\u001b]7203;startup;S;$shell\u0007")
            if (shell == "bash") {
                assertTrue(startup.initializing)
                if (resize) startupScreen.resize(60, 12)
                startupScreen.consume("$ PROMPT_COMMAND=internal hooks\r\n\u001b]7203;startup;R\u0007")
            }
            assertFalse(startup.initializing)
            startupScreen.consume("$ pwd\r\n/home/example\r\n$ ")
            assertEquals(shell, earlier + "$ pwd\n/home/example\n$", startupScreen.renderWithScrollback())
        }
    }

    @Test fun setupIsNotTypedIntoARunningProgram() {
        accepts = false
        event("S;bash")
        screen.accept("mine\n")
        event("R", token = "other")
        assertTrue(sent.isEmpty())
        assertEquals("mine", screen.render())
        assertEquals(ShellActivity.UNKNOWN, lifecycle.activity)
    }

    @Test fun echoOfTheTypedSetupIsNoReport() {
        for (text in listOf(lifecycle.report, lifecycle.reportFish) + listOf("bash", "zsh", "fish").map { lifecycle.hooks(it)!! }) {
            assertFalse(text, '\u001b' in text || '\u0007' in text)
            assertFalse("one line", '\n' in text.trimEnd('\n'))
        }
    }

    @Test fun everyShellCanReadItsHooks() {
        for (shell in listOf("bash", "zsh", "fish").filter { File("/usr/bin/$it").canExecute() }) {
            val process = ProcessBuilder(shell, "-c",lifecycle.hooks(shell)!!).redirectErrorStream(true).start()
            assertEquals(shell, "", process.inputStream.bufferedReader().readText())
            assertEquals(shell, 0, process.waitFor())
        }
    }
}
