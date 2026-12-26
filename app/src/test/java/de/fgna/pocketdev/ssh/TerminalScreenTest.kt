package de.fgna.pocketdev.ssh

import org.junit.Assert.*
import org.junit.Test

class TerminalScreenTest {
    @Test fun promptRedrawAfterResizeCannotOverwriteOutputWithoutAFinalNewline() {
        val screen = TerminalScreen(40, 8)
        screen.commandStarted()
        screen.consume("  second  \r\n\r\nlast ")
        screen.commandFinished()
        screen.consume("runner$ ")
        screen.resize(32, 6)
        screen.consume("\rrunner$ \u001b[K")
        assertEquals("  second  \n\nlast ", screen.copyableOutput(ShellActivity.READY))
        screen.commandStarted()
        screen.consume("next")
        assertEquals("next", screen.copyableOutput(ShellActivity.RUNNING))
    }

    @Test fun erasedWrappedRowsKeepNewOutputLinesSeparate() {
        for (erase in listOf("\u001b[J", "\u001b[2J", "\u001b[K", "\u001b[2K", "\u001b[20X")) {
            val screen = TerminalScreen(20, 5)
            screen.consume("x".repeat(21) + "\u001b[H" + erase)
            screen.commandStarted()
            screen.consume("foo\r\nbar\r\n")
            screen.commandFinished()
            screen.consume("$ ")
            assertEquals(erase, "foo\nbar\n", screen.copyableOutput(ShellActivity.READY))
            assertEquals(erase, "foo\nbar\n$ ", screen.copyableOutput(ShellActivity.UNKNOWN))
        }
    }

    @Test fun replacingAWrappedRecalledCommandWithAShortOneKeepsOutputNewlines() {
        val screen = TerminalScreen(20, 5)
        screen.consume("$ " + "x".repeat(45) + "\u001b[H\u001b[J$ short\r\n")
        screen.commandStarted()
        screen.consume("foo\r\nbar\r\n")
        screen.commandFinished()
        screen.consume("$ ")
        assertEquals("foo\nbar\n", screen.copyableOutput(ShellActivity.READY))
        assertEquals("$ short\nfoo\nbar\n$ ", screen.copyableOutput(ShellActivity.UNKNOWN))
    }

    @Test fun anExplicitLineBreakReplacesAnOldSoftWrapEvenAtTheLastColumn() {
        val screen = TerminalScreen(20, 5)
        screen.consume("x".repeat(21) + "\u001b[H" + "a".repeat(20) + "\r\nbar\r\n")
        assertEquals("a".repeat(20) + "\nbar\n", screen.copyableOutput(ShellActivity.UNKNOWN))
    }

    @Test fun deletingTheEndOfAWrappedRowRemovesItsOldContinuation() {
        val screen = TerminalScreen(20, 5)
        screen.consume("x".repeat(21) + "\u001b[H\u001b[3G\u001b[18P\u001b[2;2H")
        assertEquals("xx\nx", screen.copyableOutput(ShellActivity.UNKNOWN))
    }

    @Test fun erasingTheEndOfAWrappedRowRemovesItsOldContinuationBeforeAnyRewrite() {
        for (erase in listOf("\u001b[K", "\u001b[2K", "\u001b[20X")) {
            val screen = TerminalScreen(20, 5)
            screen.commandStarted()
            screen.consume("x".repeat(21) + "\u001b[H" + erase + "\u001b[2;2H")
            screen.commandFinished()
            assertEquals(erase, "\nx", screen.copyableOutput(ShellActivity.READY))
            assertEquals(erase, "\nx", screen.copyableOutput(ShellActivity.UNKNOWN))
        }
    }

    @Test fun erasingOnlyTheBeginningOfAWrappedRowKeepsItsContinuation() {
        val screen = TerminalScreen(20, 5)
        screen.consume("x".repeat(21) + "\u001b[H\u001b[X\u001b[2;2H")
        assertEquals(" " + "x".repeat(20), screen.copyableOutput(ShellActivity.UNKNOWN))
    }

    @Test fun aRunningCommandCanClearTheScreenBeforePrintingShortOrLongOutput() {
        for (count in listOf(0, 2, 20, 60)) {
            for (clear in listOf("\u001b[H\u001b[2J", "\u001b[2J\u001b[H", "\u001b[H\u001b[J")) {
                val screen = TerminalScreen(20, 12)
                screen.consume("old\r\n".repeat(8) + "$ clear; command\r\n")
                screen.commandStarted()
                val output = (1..count).joinToString("") { "line $it\n" }
                screen.consume(clear)
                assertEquals("before new output", "", screen.copyableOutput(ShellActivity.RUNNING))
                screen.consume(output)
                assertEquals("running, $count lines", output, screen.copyableOutput(ShellActivity.RUNNING))
                screen.commandFinished()
                screen.consume("$ a draft")
                assertEquals("finished, $count lines", output, screen.copyableOutput(ShellActivity.READY))
            }
        }
    }

    @Test fun clearingAtThePromptLeavesNoCopyableOutputFromErasedRows() {
        val screen = TerminalScreen(20, 12)
        screen.consume("$ command\r\n")
        screen.commandStarted()
        screen.consume("foo\r\nbar\r\n")
        screen.commandFinished()
        screen.consume("$ \u001b[H\u001b[2J")
        assertEquals("", screen.copyableOutput(ShellActivity.READY))
        screen.consume("$ a draft")
        assertEquals("", screen.copyableOutput(ShellActivity.READY))
        assertEquals("$ a draft", screen.copyableOutput(ShellActivity.UNKNOWN))
    }

    @Test fun clearingAtThePromptRetainsOnlyOutputStillInScrollback() {
        val screen = TerminalScreen(20, 5)
        screen.consume("$ command\r\n")
        screen.commandStarted()
        val lines = (1..12).map { "line $it\n" }
        screen.consume(lines.joinToString(""))
        screen.commandFinished()
        screen.consume("$ \u001b[H\u001b[2J$ a draft")
        assertEquals(lines.take(8).joinToString(""), screen.copyableOutput(ShellActivity.READY))
        screen.consume("\u001b[3J")
        assertEquals("", screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun clearingDuringACommandKeepsItsHistoryAndItsNewOutput() {
        val screen = TerminalScreen(20, 5)
        screen.consume("$ command\r\n")
        screen.commandStarted()
        val lines = (1..12).map { "line $it\n" }
        screen.consume(lines.joinToString(""))
        screen.consume("\u001b[H\u001b[2Jfoo\r\nbar\r\n")
        val retained = lines.take(8).joinToString("") + "foo\nbar\n"
        assertEquals(retained, screen.copyableOutput(ShellActivity.RUNNING))
        screen.commandFinished()
        screen.consume("$ a draft")
        assertEquals(retained, screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun clearingAnAlternateScreenDoesNotDiscardTheMainOutputRange() {
        val screen = TerminalScreen(20, 5)
        screen.commandStarted()
        screen.consume("kept\r\n")
        screen.commandFinished()
        screen.consume("$ \u001b[?1049h\u001b[H\u001b[2Jother\u001b[?1049l")
        assertEquals("kept\n", screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun copiesOutputBeyondTheViewportAndAcrossHeightAndWidthChanges() {
        val screen = TerminalScreen(32, 8)
        screen.consume("$ command\r\n")
        screen.commandStarted()
        val output = (1..20).joinToString("") { "  line $it  \n" }
        screen.consume(output)
        assertEquals(output, screen.copyableOutput(ShellActivity.RUNNING))
        screen.resize(20, 5)
        assertEquals(output, screen.copyableOutput(ShellActivity.RUNNING))
        screen.commandFinished()
        screen.consume("$ a draft\r\n\r\n\r\n")
        screen.resize(40, 10)
        assertEquals(output, screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun evictedOutputStartsWithWhatIsStillRetained() {
        val screen = TerminalScreen(20, 5)
        screen.consume("$ command\r\n")
        screen.commandStarted()
        val lines = (1..1200).map { "line $it  " }
        screen.consume(lines.joinToString("\n", postfix = "\n"))
        screen.commandFinished()
        screen.consume("$ ")
        assertEquals(lines.takeLast(1004).joinToString("\n", postfix = "\n"), screen.copyableOutput(ShellActivity.READY))
        screen.consume("\u001b[3J")
        assertEquals(lines.takeLast(4).joinToString("\n", postfix = "\n"), screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun copiesExplicitSpacesAndNewlinesButDoesNotInsertNewlinesAtSoftWraps() {
        val screen = TerminalScreen(20, 5)
        screen.commandStarted()
        val output = "  " + "x".repeat(45) + "  \n\n  \nlast  "
        screen.consume(output)
        screen.commandFinished()
        screen.consume("$ ")
        assertEquals(output, screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun boundariesUseColumnsRatherThanUtf16Offsets() {
        val screen = TerminalScreen(20, 5)
        screen.consume("界e\u0301🙂 ")
        screen.commandStarted()
        screen.consume(" 界e\u0301🙂  ")
        screen.commandFinished()
        screen.consume("$ ")
        assertEquals(" 界e\u0301🙂  ", screen.copyableOutput(ShellActivity.READY))
    }

    @Test fun unknownIncludesHistoryAndHasNoSyntheticCursorSpace() {
        val screen = TerminalScreen(20, 5)
        assertEquals("", screen.copyableOutput(ShellActivity.UNKNOWN))
        val output = "welcome\n$ command\n" + "x".repeat(50) + "  \n\n$ "
        screen.consume(output)
        assertEquals(output, screen.copyableOutput(ShellActivity.UNKNOWN))
    }

    @Test fun marksOnlyPastedTextAndOnlyOnRequest() {
        val screen = TerminalScreen()
        val block = "cat <<E\n\troot\r\nE"
        assertEquals("nobody asked", block, screen.typed(block))
        screen.accept("\u001b[?2004h")
        assertEquals("\u001b[200~cat <<E\r\troot\rE\u001b[201~", screen.typed(block))
        assertEquals("a typed line", "git status", screen.typed("git status"))
        assertEquals("the end marker cannot be part of the text", "\u001b[200~a\t[201~rm x\u001b[201~", screen.typed("a\t\u001b[201~rm x"))
        screen.accept("\u001b[?2004l")
        assertEquals("a command is running", block, screen.typed(block))
        screen.accept("\u001b[?2004h\u001bc")
        assertEquals("reset", block, screen.typed(block))
    }

    @Test fun fishSuggestionCanBeStyledBeyondTheCursor() {
        val screen = TerminalScreen(32, 5)
        screen.consume("> git sw\u001b[38;5;245mitch main\u001b[0m\u001b[9D")
        val frame = screen.display()
        assertEquals("> git switch main", frame.text)
        assertEquals(8..8, frame.cursor)
        assertEquals(TerminalSpan(8, 17, TerminalStyle(foreground = 0x8A8A8A)), frame.spans.single())
        assertEquals("> git sw", screen.textBeforeCursor())

        screen.consume("\u001b[K\u001b[?25l")
        assertEquals("> git sw", screen.display().text)
        assertTrue(screen.display().spans.isEmpty())
        assertNull(screen.display().cursor)
    }

    @Test fun cursorAddressingAndErase() {
        val screen = TerminalScreen(20, 5)
        screen.accept("hello\u001b[2;3Hworld")
        assertTrue(screen.render().contains("  world"))
        screen.accept("\u001b[2;3H\u001b[K")
        assertFalse(screen.render().contains("world"))
        assertTrue(screen.render().contains("hello"))
    }

    @Test fun splitControlSequenceAndAlternateScreen() {
        val screen = TerminalScreen(20, 5)
        screen.accept("original")
        screen.accept("\u001b[?10")
        screen.accept("49h")
        assertEquals("", screen.render())
        screen.accept("alternate")
        assertEquals("alternate", screen.render())
        screen.accept("\u001b[?1049l")
        assertEquals("original", screen.render())
    }

    @Test fun scrollAndBoundedCursorMovement() {
        val screen = TerminalScreen(20, 5)
        screen.accept("one\ntwo\nthree\nfour\nfive\nsix")
        assertEquals("two\nthree\nfour\nfive\nsix", screen.render())
        screen.accept("\u001b[999;999H!")
        assertTrue(screen.render().contains("!"))
    }

    @Test fun resizeUpdatesWrappingAndBoundsWithoutLosingVisibleContent() {
        val screen = TerminalScreen(20, 5)
        screen.accept("kept")
        screen.resize(30, 6)
        screen.accept("\u001b[5;30H!")
        assertTrue(screen.render().lines().last().endsWith("!"))
        assertTrue(screen.render().startsWith("kept"))

        screen.resize(20, 5)
        assertTrue(screen.render().lines().size <= 5)
        assertTrue(screen.render().lines().all { it.length <= 20 })
        screen.accept("\u001b[5;20H?")
        assertTrue(screen.render().lines().last().endsWith("?"))
    }

    @Test fun writingToLastColumnDoesNotScrollUntilNextCharacter() {
        val screen = TerminalScreen(20, 5)
        screen.accept("one\\ntwo\\nthree\\nfour\\n".replace("\\n", "\n"))
        screen.accept("x".repeat(20))
        // The last cell is still on row five; no early scroll should occur.
        assertEquals("one\ntwo\nthree\nfour\n" + "x".repeat(20), screen.render())
        screen.accept("y")
        assertEquals("two\nthree\nfour\n" + "x".repeat(20) + "\ny", screen.render())
    }

    @Test fun cursorMovementAndCarriageReturnCancelPendingWrap() {
        val screen = TerminalScreen(20, 5)
        screen.accept("a".repeat(20))
        screen.accept("\rZ")
        assertEquals("Z" + "a".repeat(19), screen.render())
        screen.accept("\u001b[1;20H!")
        assertEquals("Z" + "a".repeat(18) + "!", screen.render())
        screen.accept("\u001b[1;1H?")
        assertEquals("?" + "a".repeat(18) + "!", screen.render())
    }

    @Test fun sgrDoesNotCancelPendingWrap() {
        val screen = TerminalScreen(20, 5)
        screen.accept("q".repeat(20))
        screen.accept("\u001b[31mX")
        assertEquals("q".repeat(20) + "\nX", screen.render())
    }

    @Test fun unknownStatusQueriesDoNotCancelPendingWrap() {
        val screen = TerminalScreen(20, 5)
        screen.accept("a".repeat(20))
        screen.accept("\u001b[5nX")
        assertEquals("a".repeat(20) + "\nX", screen.render())
    }

    @Test fun titleEscapeIsNotDisplayed() {
        val screen = TerminalScreen(20, 5)
        screen.accept("\u001b]0;secret title\u0007hello")
        assertEquals("hello", screen.render())
    }
}
