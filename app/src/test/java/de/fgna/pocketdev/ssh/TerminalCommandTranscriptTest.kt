package de.fgna.pocketdev.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalCommandTranscriptTest {
    @Test fun previousCompletedCommandStaysAvailableUntilTheNextOneFinishes() {
        val screen = TerminalScreen(32, 5)
        val transcript = TerminalCommandTranscript()
        screen.consume("banner\r\n")
        transcript.onActivity(ShellActivity.READY, screen)
        screen.consume("fish> echo hello\r\n")
        transcript.onActivity(ShellActivity.RUNNING, screen)
        assertNull(transcript.lastCompleted)
        screen.consume("\u001b[32mhello\u001b[0m\r\n")
        transcript.onActivity(ShellActivity.READY, screen)
        screen.consume("fish> sleep 1\r\n")
        transcript.onActivity(ShellActivity.RUNNING, screen)
        assertEquals("fish> echo hello\nhello", transcript.lastCompleted)
        transcript.onActivity(ShellActivity.READY, screen)
        assertEquals("fish> sleep 1", transcript.lastCompleted)
    }

    @Test fun copyRemovesAccountPromptButPreservesAddressesAndRecentLines() {
        for (prompt in listOf("dev.user@: ", "dev.user@workstation:~$ ", "dev.user@workstation ~/work> ")) {
            val screen = TerminalScreen(80, 5)
            val transcript = TerminalCommandTranscript("dev.user")
            val command = "echo dev.user@example.com"
            transcript.onActivity(ShellActivity.READY, screen)
            screen.consume("\u001b[32m$prompt\u001b[0m$command\r\n")
            transcript.onActivity(ShellActivity.RUNNING, screen)
            screen.consume("dev.user@example.com\r\n")
            transcript.onActivity(ShellActivity.READY, screen)

            assertEquals("$command\ndev.user@example.com", transcript.lastCompleted)
            assertEquals("$prompt$command", screen.display().text.lineSequence().first())
        }
    }

    @Test fun capturesOutputThatScrollsOffTheViewport() {
        val screen = TerminalScreen(32, 5)
        val transcript = TerminalCommandTranscript()
        transcript.onActivity(ShellActivity.READY, screen)
        screen.consume("$ count\r\n")
        transcript.onActivity(ShellActivity.RUNNING, screen)
        for (index in 1..16) screen.consume("line $index\r\n")
        screen.resize(32, 8)
        transcript.onActivity(ShellActivity.READY, screen)
        assertEquals(listOf("$ count") + (1..16).map { "line $it" }, transcript.lastCompleted?.lines())
    }

    /** #373: what Bash sends if the size changes just when Enter is typed. */
    @Test fun aCommandThatBashDrawsTwiceIsNotPartOfItsOutput() {
        for (command in listOf("printf 'one\\n'", "printf 'one\\n' # longer than one row of this screen")) {
            val line = "me@host:~$ $command"
            for (redrawn in listOf("\r\n\r\u001b[K\r$line\u001b[?2004l\r", "\r\n\u001b[?2004l\r\r\u001b[K\r$line")) {
                val screen = TerminalScreen(32, 8)
                val transcript = TerminalCommandTranscript("me")
                transcript.onActivity(ShellActivity.READY, screen)
                screen.consume(line + redrawn)
                transcript.onActivity(ShellActivity.RUNNING, screen)
                screen.consume("one\r\n")
                transcript.onActivity(ShellActivity.READY, screen)
                assertEquals("one\n", screen.copyableOutput(ShellActivity.READY))
                assertEquals("$command\none", transcript.lastCompleted)
                assertEquals(line + "one", screen.display().text.trimEnd().replace("\n", ""))
            }
        }
    }

    @Test fun clearAndNextCommandKeepTheTwoCopyActionsDistinct() {
        val screen = TerminalScreen(20, 5)
        val transcript = TerminalCommandTranscript()
        transcript.onActivity(ShellActivity.READY, screen)
        screen.consume("$ clear; echo something long\r\n")
        transcript.onActivity(ShellActivity.RUNNING, screen)
        screen.consume("\u001b[H\u001b[2Jvalue  \r\n")
        transcript.onActivity(ShellActivity.READY, screen)
        assertEquals("value  \n", screen.copyableOutput(ShellActivity.READY))
        screen.consume("$ next\r\n")
        transcript.onActivity(ShellActivity.RUNNING, screen)
        screen.consume("new")
        assertEquals("new", screen.copyableOutput(ShellActivity.RUNNING))
        assertEquals("$ clear; echo something long\nvalue  ", transcript.lastCompleted)
    }

    @Test fun clearingAtThePromptMovesTheCommandStartWithoutAnotherReadyMarker() {
        for (clear in listOf("\u001b[H\u001b[2J", "\u001b[2J\u001b[H", "\u001b[H\u001b[J")) {
            val screen = TerminalScreen(32, 8)
            val transcript = TerminalCommandTranscript()
            transcript.onActivity(ShellActivity.READY, screen)
            screen.consume("$ old\r\n")
            transcript.onActivity(ShellActivity.RUNNING, screen)
            screen.consume("one\r\ntwo\r\n")
            transcript.onActivity(ShellActivity.READY, screen)
            screen.consume("$ " + clear + "$ new\r\n")
            transcript.onActivity(ShellActivity.RUNNING, screen)
            assertEquals("$ old\none\ntwo", transcript.lastCompleted)
            screen.consume("fresh\r\n")
            transcript.onActivity(ShellActivity.READY, screen)
            assertEquals("$ new\nfresh", transcript.lastCompleted)
            assertEquals("fresh\n", screen.copyableOutput(ShellActivity.READY))
        }
    }
}
