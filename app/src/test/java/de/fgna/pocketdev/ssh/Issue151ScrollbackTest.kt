package de.fgna.pocketdev.ssh

import org.junit.Assert.*
import org.junit.Test

class Issue151ScrollbackTest {
    @Test fun retainsScrolledLinesAndStripsAnsi() {
        val screen = TerminalScreen(20, 5)
        screen.accept("\u001b[31mfirst\u001b[0m\nsecond\nthird\nfourth\nfifth\nsixth")
        assertEquals("first\nsecond\nthird\nfourth\nfifth\nsixth", screen.renderWithScrollback())
        assertFalse(screen.render().contains("first"))
    }

    @Test fun historyIsBounded() {
        val screen = TerminalScreen(20, 5)
        repeat(1100) { screen.accept("line-$it\n") }
        val text = screen.renderWithScrollback()
        assertFalse(text.lines().contains("line-0"))
        assertTrue(text.lines().contains("line-1099"))
        assertTrue(text.lines().size <= 1005)
    }

    @Test fun alternateScreenDoesNotPolluteHistory() {
        val screen = TerminalScreen(20, 5)
        screen.accept("main\n2\n3\n4\n5\n6")
        val before = screen.renderWithScrollback()
        screen.accept("\u001b[?1049h")
        repeat(10) { screen.accept("alternate\n") }
        assertFalse(screen.renderWithScrollback().contains("main"))
        screen.accept("\u001b[?1049l")
        assertEquals(before, screen.renderWithScrollback())
    }
}
