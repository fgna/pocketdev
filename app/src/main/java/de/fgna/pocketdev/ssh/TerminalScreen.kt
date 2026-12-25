package de.fgna.pocketdev.ssh

/**
 * Bounded xterm-style screen for interactive SSH PTYs. Handles the display primitives used by common
 * terminal programs, including full-screen ones; unsupported controls are consumed instead of displayed.
 * Colors are intentionally omitted. Pure Kotlin, so rendering is testable without an Android device.
 */
class TerminalScreen(columns: Int = 80, rows: Int = 24) {
    private enum class Mode { TEXT, ESCAPE, CHARSET, CSI, STRING, STRING_ESCAPE }

    private var columns = columns
    private var rows = rows
    init { require(columns in 20..500 && rows in 5..300) }

    // A cell holds one visible character with its combining marks. The empty string is the second
    // half of a wide character, so columns keep matching the remote program's idea of the screen.
    private var cells = Array(rows) { blankRow() }
    private val scrollback = ArrayDeque<String>()
    private var savedMain: Array<Array<String>>? = null
    private var row = 0
    private var col = 0
    private var savedRow = 0
    private var savedCol = 0
    private var mainRow = 0
    private var mainCol = 0
    private var regionTop = 0
    private var regionBottom = rows - 1
    private val control = StringBuilder()
    private var mode = Mode.TEXT
    private var pendingCR = false
    private var highSurrogate: Char? = null
    // VT autowrap is delayed until the *next* printable character.
    private var wrapPending = false
    private val replies = StringBuilder()
    private var isCommand = false
    private var marked: Mark? = null

    private class Mark(val columns: Int, val cells: Array<Array<String>>, val scrollback: List<String>, val row: Int, val col: Int)

    /** Receives operating system commands (OSC), in order with the text around them. They are never shown. */
    var onControlString: (String) -> Unit = {}

    /** Remembers the main screen as it is now, for [rewind]. */
    @Synchronized fun mark() {
        marked = if (savedMain != null) null
            else Mark(columns, Array(rows) { cells[it].copyOf() }, scrollback.toList(), row, col)
    }

    /** Forgets everything shown since [mark]. Without a mark of the same size nothing changes. */
    @Synchronized fun rewind() {
        val mark = marked ?: return
        marked = null
        if (savedMain != null || mark.columns != columns || mark.cells.size != rows) return
        cells = mark.cells
        scrollback.clear()
        scrollback.addAll(mark.scrollback)
        row = mark.row
        col = mark.col
        pendingCR = false
        wrapPending = false
    }

    /** Programs that enable application cursor keys expect ESC O instead of ESC [ for arrows. */
    @Volatile var applicationCursorKeys = false
        private set

    /** The program wants to be told what is pasted, so that it does not take it for keystrokes. */
    @Volatile var bracketedPaste = false
        private set

    /**
     * What to send for [text]. Several lines or tabs were pasted: as keystrokes, each tab would ask Bash for a completion.
     * They are only marked if the program asked for it. As in other terminals, a line then ends with a carriage return,
     * and escape characters are left out, because they could end the paste early.
     */
    fun typed(text: String): String =
        if (!bracketedPaste || !needsMarking(text)) text
        else "\u001b[200~" + text.replace("\r\n", "\r").replace('\n', '\r').filterNot { it == '\u001b' || it == '\u009b' } + "\u001b[201~"

    fun needsMarking(text: String): Boolean = text.any { it == '\t' || it == '\n' || it == '\r' }

    /** Answers to terminal queries, to be written back to the program. Cleared by reading. */
    @Synchronized fun takeReplies(): String = replies.toString().also { replies.clear() }

    @Synchronized fun accept(chunk: String): String {
        for (ch in chunk) step(ch)
        return render()
    }

    private fun step(ch: Char) {
        when (mode) {
            Mode.TEXT -> text(ch)
            Mode.ESCAPE -> escape(ch)
            Mode.CHARSET -> mode = Mode.TEXT
            Mode.CSI -> when {
                ch in '@'..'~' -> {
                    mode = Mode.TEXT
                    csi(ch, control.toString())
                }
                ch == '\u001b' -> mode = Mode.ESCAPE
                control.length < 80 -> control.append(ch)
                // Overlong parameters are dropped, but the sequence is still consumed to its end.
            }
            // Titles, clipboard and device strings end with BEL or ESC \. Their content is never shown.
            Mode.STRING -> when {
                ch == '\u0007' -> endString()
                ch == '\u001b' -> mode = Mode.STRING_ESCAPE
                isCommand && control.length < 80 -> control.append(ch)
            }
            Mode.STRING_ESCAPE -> if (ch == '\\') endString() else {
                mode = Mode.ESCAPE
                escape(ch)
            }
        }
    }

    private fun endString() {
        mode = Mode.TEXT
        if (isCommand) onControlString(control.toString())
    }

    private fun text(ch: Char) {
        when (ch) {
            '\u001b' -> mode = Mode.ESCAPE
            '\r' -> { col = 0; pendingCR = true; wrapPending = false }
            '\n', '\u000b', '\u000c' -> { if (!pendingCR) col = 0; lineFeed(); pendingCR = false; wrapPending = false }
            '\b' -> { col = (col - 1).coerceAtLeast(0); pendingCR = false; wrapPending = false }
            '\t' -> { col = ((col / 8 + 1) * 8).coerceAtMost(columns - 1); pendingCR = false; wrapPending = false }
            else -> when {
                ch < ' ' || ch in '\u007f'..'\u009f' -> Unit
                ch.isHighSurrogate() -> highSurrogate = ch
                ch.isLowSurrogate() -> highSurrogate?.let {
                    highSurrogate = null
                    print(String(charArrayOf(it, ch)), Character.toCodePoint(it, ch))
                }
                else -> print(ch.toString(), ch.code)
            }
        }
    }

    private fun print(glyph: String, codePoint: Int) {
        pendingCR = false
        val width = width(codePoint)
        if (width == 0) {
            var target = if (wrapPending) col else col - 1
            if (target > 0 && cells[row][target].isEmpty()) target--
            // Bounded: a hostile stream must not grow one cell without limit.
            if (target >= 0 && cells[row][target].length < 16) cells[row][target] += glyph
            return
        }
        if (wrapPending || (width == 2 && col == columns - 1)) {
            col = 0
            lineFeed()
            wrapPending = false
        }
        clearWide(row, col)
        if (width == 2) clearWide(row, col + 1)
        cells[row][col] = glyph
        if (width == 2) cells[row][col + 1] = ""
        if (col + width > columns - 1) {
            col = columns - 1
            wrapPending = true
        } else col += width
    }

    /** Overwriting half of a wide character removes the other half as well. */
    private fun clearWide(r: Int, c: Int) {
        val line = cells[r]
        if (line[c].isEmpty() && c > 0) { line[c - 1] = " "; line[c] = " " }
        if (c + 1 < columns && line[c + 1].isEmpty()) line[c + 1] = " "
    }

    private fun escape(ch: Char) {
        mode = Mode.TEXT
        when (ch) {
            '[' -> { mode = Mode.CSI; control.clear() }
            ']', 'P', 'X', '^', '_' -> { mode = Mode.STRING; isCommand = ch == ']'; control.clear() }
            '(', ')', '*', '+', '-', '.', '/', '#', '%', ' ' -> mode = Mode.CHARSET
            '7' -> { savedRow = row; savedCol = col }
            '8' -> { row = savedRow; col = savedCol; wrapPending = false }
            'D' -> { lineFeed(); wrapPending = false }
            'E' -> { col = 0; lineFeed(); wrapPending = false }
            'M' -> { if (row == regionTop) scrollDown(regionTop, 1) else row = (row - 1).coerceAtLeast(0); wrapPending = false }
            'c' -> { reset() }
        }
    }

    @Synchronized fun resize(newColumns: Int, newRows: Int): String {
        require(newColumns in 20..500 && newRows in 5..300)
        if (newColumns == columns && newRows == rows) return render()
        // Losing height must not hide the prompt: move the lines above it into the history instead.
        val overflow = (row - newRows + 1).coerceAtLeast(0)
        if (overflow > 0) {
            if (savedMain == null) repeat(overflow) { remember(cells[it]) }
            cells = Array(rows) { cells.getOrNull(it + overflow) ?: blankRow() }
            row -= overflow
            savedRow = (savedRow - overflow).coerceAtLeast(0)
        }
        cells = resizeBuffer(cells, newColumns, newRows)
        savedMain = savedMain?.let { resizeBuffer(it, newColumns, newRows) }
        columns = newColumns
        rows = newRows
        col = col.coerceAtMost(columns - 1)
        savedRow = savedRow.coerceAtMost(rows - 1)
        savedCol = savedCol.coerceAtMost(columns - 1)
        mainRow = mainRow.coerceAtMost(rows - 1)
        mainCol = mainCol.coerceAtMost(columns - 1)
        regionTop = 0
        regionBottom = rows - 1
        wrapPending = false
        return render()
    }

    private fun resizeBuffer(source: Array<Array<String>>, newColumns: Int, newRows: Int): Array<Array<String>> =
        Array(newRows) { r -> Array(newColumns) { c -> source.getOrNull(r)?.getOrNull(c) ?: " " } }

    private fun blankRow(): Array<String> = Array(columns) { " " }

    private fun lineFeed() {
        when {
            row == regionBottom -> scrollUp(regionTop, 1)
            row < rows - 1 -> row++
        }
    }

    private fun remember(line: Array<String>) {
        if (scrollback.size >= MAX_SCROLLBACK) scrollback.removeFirst()
        scrollback.addLast(line.joinToString("").trimEnd())
    }

    /** Lines leaving the top of the full main screen become history; partial regions discard them. */
    private fun scrollUp(top: Int, count: Int) = repeat(count.coerceAtMost(regionBottom - top + 1)) {
        if (savedMain == null && top == 0) remember(cells[0])
        for (r in top until regionBottom) cells[r] = cells[r + 1]
        cells[regionBottom] = blankRow()
    }

    private fun deleteLines(top: Int, count: Int) = repeat(count.coerceAtMost(regionBottom - top + 1)) {
        for (r in top until regionBottom) cells[r] = cells[r + 1]
        cells[regionBottom] = blankRow()
    }

    private fun scrollDown(top: Int, count: Int) = repeat(count.coerceAtMost(regionBottom - top + 1)) {
        for (r in regionBottom downTo top + 1) cells[r] = cells[r - 1]
        cells[top] = blankRow()
    }

    private fun clear() {
        cells = Array(rows) { blankRow() }
        row = 0
        col = 0
        wrapPending = false
    }

    private fun reset() {
        savedMain = null
        regionTop = 0
        regionBottom = rows - 1
        applicationCursorKeys = false
        bracketedPaste = false
        clear()
    }

    private fun csi(command: Char, params: String) {
        // A private or intermediate byte selects a different command that shares the final letter,
        // such as the keyboard protocol's "CSI > 1 u", which must not be read as "restore cursor".
        val prefix = params.firstOrNull()?.takeIf { it in '<'..'?' }
        val body = if (prefix == null) params else params.drop(1)
        if (body.any { it in ' '..'/' }) return
        val values = body.split(';').map { it.substringBefore(':').toIntOrNull() ?: 0 }
        fun value(index: Int = 0) = values.getOrElse(index) { 0 }
        fun count() = value().coerceIn(1, 1000)

        if (prefix == '?') {
            when (command) {
                'h', 'l' -> values.forEach { privateMode(it, command == 'h') }
                'J', 'K' -> erase(command, value())
            }
            return
        }
        if (prefix != null) return

        // Only cursor positioning and editing commands cancel autowrap. Queries, unknown codes and SGR do not.
        if (command in "ABCDEFGHfdJKLMPX@STsu`ae") wrapPending = false
        when (command) {
            'A' -> row = (row - count()).coerceAtLeast(if (row >= regionTop) regionTop else 0)
            'B', 'e' -> row = (row + count()).coerceAtMost(if (row <= regionBottom) regionBottom else rows - 1)
            'C', 'a' -> col = (col + count()).coerceAtMost(columns - 1)
            'D' -> col = (col - count()).coerceAtLeast(0)
            'E' -> { row = (row + count()).coerceAtMost(rows - 1); col = 0 }
            'F' -> { row = (row - count()).coerceAtLeast(0); col = 0 }
            'G', '`' -> col = (count() - 1).coerceAtMost(columns - 1)
            'd' -> row = (count() - 1).coerceAtMost(rows - 1)
            'H', 'f' -> {
                row = (value(0).coerceAtLeast(1) - 1).coerceAtMost(rows - 1)
                col = (value(1).coerceAtLeast(1) - 1).coerceAtMost(columns - 1)
            }
            'J', 'K' -> erase(command, value())
            'L' -> if (row in regionTop..regionBottom) { scrollDown(row, count()); col = 0 }
            'M' -> if (row in regionTop..regionBottom) { deleteLines(row, count()); col = 0 }
            'P' -> editRow { line -> repeat(count().coerceAtMost(columns - col)) { line.removeAt(col); line.add(" ") } }
            '@' -> editRow { line -> repeat(count().coerceAtMost(columns - col)) { line.add(col, " "); line.removeAt(columns) } }
            'X' -> blank(row, col, (col + count()).coerceAtMost(columns))
            'S' -> scrollUp(regionTop, count())
            'T' -> scrollDown(regionTop, count())
            'r' -> {
                val top = value(0).coerceAtLeast(1) - 1
                val bottom = (value(1).takeIf { it > 0 } ?: rows).coerceAtMost(rows) - 1
                if (top < bottom) {
                    regionTop = top
                    regionBottom = bottom
                    row = 0
                    col = 0
                    wrapPending = false
                }
            }
            's' -> { savedRow = row; savedCol = col }
            'u' -> { row = savedRow; col = savedCol }
            'n' -> when (value()) {
                5 -> reply("\u001b[0n")
                6 -> reply("\u001b[${row + 1};${col + 1}R")
            }
            'c' -> if (value() == 0) reply("\u001b[?1;2c")
        }
    }

    private fun reply(text: String) {
        if (replies.length < 1024) replies.append(text)
    }

    private fun privateMode(code: Int, enabled: Boolean) {
        when (code) {
            1 -> applicationCursorKeys = enabled
            2004 -> bracketedPaste = enabled
            47, 1047, 1049 -> if (enabled && savedMain == null) {
                savedMain = cells
                mainRow = row
                mainCol = col
                clear()
            } else if (!enabled) savedMain?.let { main ->
                cells = main
                savedMain = null
                row = mainRow
                col = mainCol
                regionTop = 0
                regionBottom = rows - 1
                wrapPending = false
            }
        }
    }

    private fun erase(command: Char, scope: Int) {
        if (command == 'K') {
            when (scope) {
                0 -> blank(row, col, columns)
                1 -> blank(row, 0, col + 1)
                2 -> blank(row, 0, columns)
            }
        } else when (scope) {
            0 -> { blank(row, col, columns); for (r in row + 1 until rows) blank(r, 0, columns) }
            1 -> { for (r in 0 until row) blank(r, 0, columns); blank(row, 0, col + 1) }
            2 -> for (r in 0 until rows) blank(r, 0, columns)
            3 -> if (savedMain == null) scrollback.clear()
        }
    }

    private fun blank(r: Int, from: Int, until: Int) {
        if (from >= until) return
        clearWide(r, from)
        clearWide(r, until - 1)
        for (c in from until until) cells[r][c] = " "
    }

    private fun editRow(change: (MutableList<String>) -> Unit) {
        clearWide(row, col)
        cells[row] = cells[row].toMutableList().also(change).toTypedArray()
    }

    /** The text in front of the cursor, where a waiting program has printed its question. */
    @Synchronized fun textBeforeCursor(): String =
        cells[row].take(if (wrapPending) columns else col).joinToString("")

    /** History belongs to the main screen, never to an alternate-screen application. */
    @Synchronized fun renderWithScrollback(): String =
        if (savedMain != null || scrollback.isEmpty()) render()
        else scrollback.joinToString("\n") + "\n" + render()

    @Synchronized fun render(): String = cells.joinToString("\n") { it.joinToString("").trimEnd() }.trimEnd()

    private companion object {
        const val MAX_SCROLLBACK = 1000

        /** Terminal column width: 0 for combining marks, 2 for East Asian wide characters and emoji. */
        fun width(codePoint: Int): Int {
            when (Character.getType(codePoint).toByte()) {
                Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> return 0
                else -> Unit
            }
            return if (codePoint in 0x1100..0x115F || codePoint in 0x2E80..0x303E || codePoint in 0x3041..0xA4CF ||
                codePoint in 0xAC00..0xD7A3 || codePoint in 0xF900..0xFAFF || codePoint in 0xFE30..0xFE6F ||
                codePoint in 0xFF00..0xFF60 || codePoint in 0xFFE0..0xFFE6 || codePoint in 0x1F300..0x1F64F ||
                codePoint in 0x1F680..0x1F6FF || codePoint in 0x1F900..0x1F9FF || codePoint in 0x1FA70..0x1FAFF ||
                codePoint in 0x20000..0x3FFFD) 2 else 1
        }
    }
}
