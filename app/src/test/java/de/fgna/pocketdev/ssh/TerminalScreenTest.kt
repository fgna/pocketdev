package de.fgna.pocketdev.ssh

import org.junit.Assert.*
import org.junit.Test

class TerminalScreenTest {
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
