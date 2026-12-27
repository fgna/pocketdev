package de.fgna.pocketdev.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputPromptDetectorTest {
    @Test fun manualAndCredentialRepliesStartMasked() {
        assertTrue(InputPromptDetector.maskByDefault(null))
        for (line in listOf("GitHub token:", "API key:", "Access token:", "Enter password:")) {
            assertEquals(line, InputPromptDetector.detect(line))
            assertTrue(InputPromptDetector.maskByDefault(line))
        }
        assertEquals("Value:", InputPromptDetector.detect("Value: "))
        assertEquals(false, InputPromptDetector.maskByDefault("Name:"))
        assertNull(InputPromptDetector.detect("GitHub token: supplied"))
        assertNull(InputPromptDetector.detect("Token: done\n"))
    }

    @Test fun keytoolStderrWithWarningAndAdjacentConfirmation() {
        var state = CommandUiState(running = true)
        fun stderr(chunk: String) {
            state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, chunk))
        }
        stderr("Enter keystore pass")
        assertEquals(0L, state.inputPromptGeneration)
        stderr("word:  ")
        stderr("[WARNING: Input")
        stderr(" may be visible on screen]")
        assertEquals("Enter keystore password:", state.inputPrompt)
        assertEquals(1L, state.inputPromptGeneration)
        stderr("Re-enter new pass")
        stderr("word: ")
        assertEquals("Re-enter new password:", state.inputPrompt)
        assertTrue(InputPromptDetector.maskByDefault(state.inputPrompt))
        assertEquals(2L, state.inputPromptGeneration)
        assertEquals("Re-enter new password:", InputPromptDetector.detect(
            "Enter keystore password:  Re-enter new password: "))
    }

    @Test fun manualInputIsBoundToOneExecutionAndAllowsEmptyLines() {
        val output = java.io.StringWriter()
        var current = true
        val handle = CommandInputHandle(output.buffered(), { current }, {})
        assertTrue(handle.sendLine(""))
        assertTrue(handle.sendLine("synthetic"))
        current = false
        assertEquals(false, handle.sendLine("stale"))
        assertEquals("\nsynthetic\n", output.toString())
    }

    @Test fun recognizesShortUnterminatedPrompts() {
        assertEquals("Name:", InputPromptDetector.detect("Previous output\nName: "))
        assertEquals("Reply 2:", InputPromptDetector.detect("Reply 2: "))
        assertEquals("Enter passphrase:", InputPromptDetector.detect("Enter passphrase: "))
        assertEquals("Password:", InputPromptDetector.detect("Password: "))
    }

    @Test fun recognizesAptConfirmationPrompts() {
        assertEquals("Do you want to continue? [Y/n]", InputPromptDetector.detect("Reading package lists...\nDo you want to continue? [Y/n] "))
        assertEquals("Do you want to continue? [y/N]", InputPromptDetector.detect("Do you want to continue? [y/N]"))
        assertNull(InputPromptDetector.detect("Do you want to continue? [Y/n]\n"))
        assertNull(InputPromptDetector.detect("Do you want to continue? [Y/n] done"))
        assertNull(InputPromptDetector.detect("The following packages will be installed:"))
    }

    @Test fun splitAptConfirmationOpensOnce() {
        var state = CommandUiState(running = true)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDOUT, "Do you want to cont"))
        assertEquals(0L, state.inputPromptGeneration)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDOUT, "inue? [Y/n] "))
        assertEquals("Do you want to continue? [Y/n]", state.inputPrompt)
        assertEquals(1L, state.inputPromptGeneration)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "status update\n"))
        assertEquals(1L, state.inputPromptGeneration)
        state = CommandStateReducer.reduce(state, CommandEvent.Completed(0))
        assertNull(state.inputPrompt)
    }

    @Test fun avoidsCompletedLinesAndUnrelatedOutput() {
        assertNull(InputPromptDetector.detect("Name: \n"))
        assertNull(InputPromptDetector.detect("build successful"))
        assertNull(InputPromptDetector.detect("error: "))
        assertNull(InputPromptDetector.detect("x".repeat(121) + ": "))
    }

    @Test fun splitPromptsOnlyTriggerWhenComplete() {
        var state = CommandUiState(running = true)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "Nam"))
        assertEquals(0L, state.inputPromptGeneration)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "e: "))
        assertEquals("Name:", state.inputPrompt)
        assertEquals(1L, state.inputPromptGeneration)
        repeat(5) {
            state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDOUT, "progress\n"))
        }
        assertEquals(1L, state.inputPromptGeneration)
        assertTrue(state.running)
        state = CommandStateReducer.reduce(state, CommandEvent.Completed(0))
        assertNull(state.inputPrompt)
    }

    @Test fun repeatedIdenticalPromptCreatesNewGeneration() {
        var state = CommandUiState(running = true)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "Reply: "))
        assertEquals(1L, state.inputPromptGeneration)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "\n"))
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "Reply: "))
        assertEquals(2L, state.inputPromptGeneration)
    }

    @Test fun startingNextCommandResetsPromptGeneration() {
        var state = CommandUiState(running = true)
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDERR, "Password: "))
        assertEquals(1L, state.inputPromptGeneration)
        state = CommandStateReducer.reduce(state, CommandEvent.Connecting)
        assertEquals(0L, state.inputPromptGeneration)
        assertNull(state.inputPrompt)
    }

    @org.junit.Test fun terminalMasksOnlyWhileASecretIsAsked() {
        for (line in listOf("[sudo] password for me: ", "Password:", "GitHub token: ", "Enter passphrase for key '/home/me/.ssh/id': ")) {
            org.junit.Assert.assertTrue(line, InputPromptDetector.asksForSecret(line))
        }
        for (line in listOf("", "Name: ", "me@host:~/password-tool$ ", "password accepted")) {
            org.junit.Assert.assertFalse(line, InputPromptDetector.asksForSecret(line))
        }
    }

    @Test fun offersTheTextFieldForLikelyQuestionsOnly() {
        for (line in listOf("Overwrite? [y/N] ", "Name: ", ">>> ", "sqlite> ", "Press ENTER to continue", "#? "))
            org.junit.Assert.assertTrue(line, InputPromptDetector.asksForLine(line))
        for (line in listOf("", "Building 45%", "<====---> 45% EXECUTING [12s", "Downloading file.zip"))
            org.junit.Assert.assertFalse(line, InputPromptDetector.asksForLine(line))
    }
}
