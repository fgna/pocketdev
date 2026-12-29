package de.fgna.pocketdev.ssh

import org.junit.Assert.*
import org.junit.Test

/** Sequences emitted by full-screen programs such as Claude Code, vim, less and htop. */
class TerminalFullScreenTest {
    private fun screen(text: String, columns: Int = 20, rows: Int = 5) = TerminalScreen(columns, rows).apply { accept(text) }

    @Test fun charsetAndDeviceStringsAreConsumed() {
        // "ESC ( B" is part of xterm's sgr0 and used to leave a stray B behind.
        assertEquals("ok", screen("\u001b(B\u001b[mok\u001bP+q544e\u001b\\").render())
        assertEquals("ok", screen("\u001b]52;c;${"A".repeat(5000)}\u0007ok").render())
    }

    @Test fun keyboardProtocolDoesNotMoveTheCursor() {
        assertEquals("abcd", screen("ab\u001b[>1u\u001b[<u\u001b[?ucd").render())
        assertEquals("abcd", screen("ab\u001b[>4;2m\u001b[>0qcd").render())
    }

    @Test fun reverseIndexScrollsDownAtTop() {
        assertEquals("new\none\ntwo", screen("one\ntwo\u001b[H\u001bMnew").render())
    }

    @Test fun scrollRegionKeepsHeaderAndFooter() {
        val screen = screen("head\n1\n2\n3\nfoot\u001b[2;4r\u001b[4;1H\n4")
        assertEquals("head\n2\n3\n4\nfoot", screen.render())
        assertEquals("Region scrolling is not history", screen.render(), screen.renderWithScrollback())
    }

    @Test fun insertsAndDeletesLinesAndCharacters() {
        assertEquals("a\n\nb\nc", screen("a\nb\nc\u001b[2;1H\u001b[L").render())
        assertEquals("a\nc", screen("a\nb\nc\u001b[2;1H\u001b[M").render())
        assertEquals("acd", screen("abcd\u001b[1;2H\u001b[P").render())
        assertEquals("a bcd", screen("abcd\u001b[1;2H\u001b[@").render())
        assertEquals("a  d", screen("abcd\u001b[1;2H\u001b[2X").render())
    }

    @Test fun clearingScrollbackKeepsTheScreen() {
        val screen = screen((1..8).joinToString("\n"))
        assertTrue(screen.renderWithScrollback().startsWith("1\n"))
        screen.accept("\u001b[3J")
        assertEquals("4\n5\n6\n7\n8", screen.renderWithScrollback())
    }

    @Test fun wideCharactersOccupyTwoColumns() {
        assertEquals("日x本", screen("日  本\u001b[1;3Hx").render().replace(" ", ""))
        assertEquals("🙂!", screen("🙂\u001b[1;3H!").render())
        // Overwriting one half removes the whole character.
        assertEquals(" x", screen("日\u001b[1;2Hx").render())
        assertEquals("e\u0301!", screen("e\u0301!").render())
        assertEquals("a".repeat(19) + "\n日", screen("a".repeat(19) + "日").render())
    }

    @Test fun alternateScreenRestoresCursor() {
        assertEquals("$ vim\n$ next", screen("$ vim\n\u001b[?1049h\u001b[Hfile\u001b[?1049l$ next").render())
    }

    @Test fun answersQueriesOnce() {
        val screen = screen("ab\u001b[6n\u001b[c")
        assertEquals("\u001b[1;3R\u001b[?1;2c", screen.takeReplies())
        assertEquals("", screen.takeReplies())
    }

    /** #477: Codex empties the screen at the start of each drawing. Only the complete ones are for the eye. */
    @Test fun knowsWhenADrawingIsComplete() {
        val screen = TerminalScreen(40, 10)
        val shown = mutableListOf<String>()
        fun receive(chunk: String) {
            screen.consume(chunk) { shown += screen.render() }
            if (!screen.updating) shown += screen.render()
        }
        receive("\u001b[?2026h\u001b[H\u001b[Jone")
        receive(" two\u001b[?20")
        receive("26l\u001b[?2026h\u001b[H\u001b[J")
        receive("three\u001b[?2026l")
        assertEquals(listOf("one two", "three"), shown)
        receive("\u001b[?2026h\u001b[2J")
        assertTrue(screen.updating)
        screen.endUpdate()
        receive("\u001b[Hshell")
        assertEquals("shell", shown.last())
    }

    @Test fun tracksApplicationCursorKeys() {
        val screen = screen("\u001b[?1h")
        assertTrue(screen.applicationCursorKeys)
        screen.accept("\u001b[?1l")
        assertFalse(screen.applicationCursorKeys)
    }

    @Test fun shrinkingKeepsThePromptVisible() {
        val screen = screen((1..9).joinToString("\n") + "\n$ ", rows = 10)
        screen.resize(20, 5)
        assertEquals("6\n7\n8\n9\n$", screen.render())
        assertTrue(screen.renderWithScrollback().startsWith("1\n2\n"))
    }

    @Test fun survivesArbitraryControlSequences() {
        val random = java.util.Random(42)
        val alphabet = "\u001b[]()?;0123456789ABCDHJKLMPSTXrhlmnsu@\r\n\b\t日🙂a"
        repeat(200) {
            val screen = TerminalScreen(20, 5)
            repeat(20) {
                screen.accept(String(CharArray(60) { alphabet[random.nextInt(alphabet.length)] }))
                if (random.nextInt(4) == 0) screen.resize(20 + random.nextInt(60), 5 + random.nextInt(30))
            }
            screen.renderWithScrollback()
        }
    }
}
