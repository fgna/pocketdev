package de.fgna.pocketdev.ssh

data class TerminalStyle(
    val foreground: Int? = null,
    val background: Int? = null,
    val dim: Boolean = false,
    val reverse: Boolean = false,
)

data class TerminalSpan(val start: Int, val end: Int, val style: TerminalStyle)
data class TerminalDisplay(val text: String, val spans: List<TerminalSpan>, val cursor: IntRange?)

/**
 * Bounded xterm-style screen for interactive SSH PTYs. Handles the display primitives used by common
 * terminal programs, including full-screen ones; unsupported controls are consumed instead of displayed.
 * Pure Kotlin, so rendering is testable without an Android device.
 */
class TerminalScreen(columns: Int = 80, rows: Int = 24) {
    // Written spaces belong to the output; unused cells are just padding for the screen.
    private data class Cell(val glyph: String = " ", val style: TerminalStyle = TerminalStyle(), val written: Boolean = false)
    private class Line(private val cells: Array<Cell>, var wrapped: Boolean = false) : AbstractList<Cell>() {
        override val size get() = cells.size
        override fun get(index: Int) = cells[index]
        operator fun set(index: Int, cell: Cell) { cells[index] = cell }
        fun copyOf() = Line(cells.copyOf(), wrapped)
    }
    private class HistoryLine(val glyphs: List<String>, val wrapped: Boolean) {
        val text = glyphs.joinToString("")
    }
    private data class Position(val line: Long, val column: Int)
    private var style = TerminalStyle()
    private var cursorVisible = true

    private enum class Mode { TEXT, ESCAPE, CHARSET, CSI, STRING, STRING_ESCAPE }

    private var columns = columns
    private var rows = rows
    init { require(columns in 20..500 && rows in 5..300) }

    // A cell holds one visible character with its combining marks. The empty string is the second
    // half of a wide character, so columns keep matching the remote program's idea of the screen.
    private var cells = Array(rows) { blankRow() }
    private val scrollback = ArrayDeque<HistoryLine>()
    private var savedMain: Array<Line>? = null
    // Absolute line numbers do not change when history is evicted or the viewport loses height.
    private var screenTop = 0L
    private var promptStart: Position? = null
    private var outputStart: Position? = null
    private var outputEnd: Position? = null
    // A shell may redraw its prompt from column zero after a resize, overwriting an unterminated line.
    private var completedTail: HistoryLine? = null
    private var awaitingOutputAfterClear = false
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

    private class Mark(val columns: Int, val cells: Array<Line>, val scrollback: List<HistoryLine>, val row: Int, val col: Int, val screenTop: Long)

    /** Receives operating system commands (OSC), in order with the text around them. They are never shown. */
    var onControlString: (String) -> Unit = {}

    /** Remembers the main screen as it is now, for [rewind]. */
    @Synchronized fun mark() {
        marked = if (savedMain != null) null
            else Mark(columns, Array(rows) { cells[it].copyOf() }, scrollback.toList(), row, col, screenTop)
    }

    /** Forgets everything shown since [mark], preserving the current viewport size. */
    @Synchronized fun rewind() {
        val mark = marked ?: return
        marked = null
        if (savedMain != null) return
        val currentColumns = columns
        val currentRows = rows
        columns = mark.columns
        rows = mark.cells.size
        cells = mark.cells
        scrollback.clear()
        scrollback.addAll(mark.scrollback)
        row = mark.row
        col = mark.col
        screenTop = mark.screenTop
        pendingCR = false
        wrapPending = false
        resize(currentColumns, currentRows)
    }

    private fun position() = if (savedMain == null) Position(screenTop + row, if (wrapPending) columns else col)
        else Position(screenTop + mainRow, mainCol)

    /**
     * Called before [echoedCommand]. If the size changes just when Enter is typed, Bash draws the prompt and the command
     * once more below the first ones, and the output would start on top of the copy or behind it. The copy is removed.
     */
    @Synchronized internal fun removeRedrawnCommand() {
        val start = promptStart ?: return
        if (savedMain != null || start.column != 0 || start.line < screenTop) return
        val first = (start.line - screenTop).toInt()
        fun text(from: Int, to: Int) = (from until to).joinToString("") { cells[it].historyLine().text }
        if (first >= row || text(row, row + 1).isBlank()) return
        val copy = (first + 1..row).firstOrNull { text(first, it) == text(it, row + 1) } ?: return
        for (line in copy..row) cells[line] = blankRow()
        row = copy
        col = 0
        wrapPending = false
    }

    /** Called at the shell's pre-command marker, after the echoed command line. */
    @Synchronized fun commandStarted() {
        promptStart = null
        outputStart = position()
        outputEnd = null
        completedTail = null
        awaitingOutputAfterClear = false
    }

    /** Called before the next prompt is printed, even when output has no final newline. */
    @Synchronized fun commandFinished() {
        if (outputStart != null) {
            resumeOutputAfterClear()
            val end = position()
            outputEnd = end
            completedTail = if (end.column == 0) null else (savedMain ?: cells)[(end.line - screenTop).toInt()].historyLine()
        }
    }

    private fun resumeOutputAfterClear() {
        if (awaitingOutputAfterClear && savedMain == null) {
            outputStart = position()
            awaitingOutputAfterClear = false
        }
    }

    /** The retained output of the last command, or the whole terminal when the shell cannot report commands. */
    @Synchronized fun copyableOutput(activity: ShellActivity): String {
        if (activity == ShellActivity.UNKNOWN) {
            val lines = if (savedMain == null) scrollback.toList() else emptyList()
            val visible = cells.map { it.historyLine() }
            val last = maxOf(visible.indexOfLast { it.text.isNotEmpty() }, row)
            return (lines + visible.take(last + 1)).joinText()
        }
        if (awaitingOutputAfterClear) return ""
        val start = outputStart ?: return ""
        return textBetween(start, outputEnd ?: position(), completedTail)
    }

    @Synchronized internal fun markPrompt() {
        promptStart = position()
    }

    @Synchronized internal fun echoedCommand() = promptStart?.let { textBetween(it, position()) }

    private fun textBetween(start: Position, end: Position, tail: HistoryLine? = null): String {
        val firstLine = screenTop - scrollback.size
        val lines = scrollback.toList() + (savedMain ?: cells).map { it.historyLine() }
        return buildString {
            lines.forEachIndexed { index, current ->
                val number = firstLine + index
                val line = if (number == end.line && tail != null) tail else current
                if (number >= start.line && number <= end.line) {
                    val from = if (number == start.line) start.column.coerceAtMost(line.glyphs.size) else 0
                    val until = if (number == end.line) end.column.coerceAtMost(line.glyphs.size) else line.glyphs.size
                    if (until > from) append(line.glyphs.subList(from, until).joinToString(""))
                    if (number < end.line && !line.wrapped) append('\n')
                }
            }
        }
    }

    private fun Line.historyLine() = HistoryLine(take(indexOfLast { it.written } + 1).map { it.glyph }, wrapped)

    private fun List<HistoryLine>.joinText() = buildString {
        this@joinText.forEachIndexed { index, line ->
            append(line.text)
            if (index < this@joinText.lastIndex && !line.wrapped) append('\n')
        }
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

    /**
     * The program is still drawing (synchronized update, mode 2026). It often empties the screen first, so that
     * nothing should be shown before it is done.
     */
    @Volatile var updating = false
        private set
    private var updateCompleted = false

    /** The program did not say in time that it is done, or it is gone. */
    @Synchronized fun endUpdate() { updating = false }

    /** Answers to terminal queries, to be written back to the program. Cleared by reading. */
    @Synchronized fun takeReplies(): String = replies.toString().also { replies.clear() }

    @Synchronized fun accept(chunk: String): String {
        consume(chunk)
        return render()
    }

    /** [onComplete] is called if the program begins to draw again within [chunk], while the screen is still complete. */
    @Synchronized fun consume(chunk: String, onComplete: () -> Unit = {}) {
        updateCompleted = false
        for (ch in chunk) {
            val before = updating
            // The next drawing only starts after this character, which itself changes nothing on the screen.
            step(ch)
            if (before && !updating) updateCompleted = true
            if (!before && updating && updateCompleted) onComplete()
        }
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
        resumeOutputAfterClear()
        pendingCR = false
        val width = width(codePoint)
        if (width == 0) {
            var target = if (wrapPending) col else col - 1
            if (target > 0 && cells[row][target].glyph.isEmpty()) target--
            // Bounded: a hostile stream must not grow one cell without limit.
            if (target >= 0) {
                val cell = cells[row][target]
                if (cell.glyph.length < 16) cells[row][target] = cell.copy(glyph = cell.glyph + glyph)
            }
            return
        }
        if (wrapPending || (width == 2 && col == columns - 1)) {
            col = 0
            lineFeed(wrapped = true)
            wrapPending = false
        }
        // A rewritten row acquires a continuation only if the new text actually wraps.
        if (col == 0) cells[row].wrapped = false
        clearWide(row, col)
        if (width == 2) clearWide(row, col + 1)
        cells[row][col] = Cell(glyph, style, written = true)
        if (width == 2) cells[row][col + 1] = Cell("", style, written = true)
        if (col + width > columns - 1) {
            col = columns - 1
            wrapPending = true
        } else col += width
    }

    /** Overwriting half of a wide character removes the other half as well. */
    private fun clearWide(r: Int, c: Int) {
        val line = cells[r]
        if (line[c].glyph.isEmpty() && c > 0) { line[c - 1] = Cell(); line[c] = Cell() }
        if (c + 1 < columns && line[c + 1].glyph.isEmpty()) line[c + 1] = Cell()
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

    private fun resizeBuffer(source: Array<Line>, newColumns: Int, newRows: Int): Array<Line> =
        Array(newRows) { r -> Line(Array(newColumns) { c -> source.getOrNull(r)?.getOrNull(c) ?: Cell() }, source.getOrNull(r)?.wrapped ?: false) }

    private fun blankRow() = Line(Array(columns) { Cell() })

    private fun lineFeed(wrapped: Boolean = false) {
        resumeOutputAfterClear()
        cells[row].wrapped = wrapped
        when {
            row == regionBottom -> scrollUp(regionTop, 1)
            row < rows - 1 -> row++
        }
    }

    private fun remember(line: Line) {
        if (scrollback.size >= MAX_SCROLLBACK) scrollback.removeFirst()
        scrollback.addLast(line.historyLine())
        screenTop++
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
        viewportErased()
    }

    /** Cleared output cannot include the prompt that will be redrawn in the same cells. */
    private fun viewportErased() {
        if (savedMain != null) return
        // Ctrl-L redraws the prompt at the top without another shell marker.
        if (promptStart != null) promptStart = Position(screenTop, 0)
        val start = outputStart ?: return
        val end = outputEnd
        if (end == null) {
            // A running command can clear and continue at a new cursor position. Keep any earlier history.
            if (start.line >= screenTop) {
                outputStart = position()
                // Some programs move home before erasing, others afterwards. Wait for the next output.
                awaitingOutputAfterClear = true
            }
        } else if (start.line >= screenTop) {
            completedTail = null
            outputStart = null
            outputEnd = null
            awaitingOutputAfterClear = false
        } else if (end.line >= screenTop) {
            completedTail = null
            outputEnd = Position(screenTop, 0)
        }
    }

    private fun reset() {
        savedMain = null
        regionTop = 0
        regionBottom = rows - 1
        applicationCursorKeys = false
        bracketedPaste = false
        updating = false
        cursorVisible = true
        style = TerminalStyle()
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
            'P' -> editRow { line -> repeat(count().coerceAtMost(columns - col)) { line.removeAt(col); line.add(Cell()) } }
            '@' -> editRow { line -> repeat(count().coerceAtMost(columns - col)) { line.add(col, Cell()); line.removeAt(columns) } }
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
            'm' -> rendition(body)
            'n' -> when (value()) {
                5 -> reply("\u001b[0n")
                6 -> reply("\u001b[${row + 1};${col + 1}R")
            }
            'c' -> if (value() == 0) reply("\u001b[?1;2c")
        }
    }

    private fun rendition(parameters: String) {
        val codes = parameters.split(';').map { if (it.isEmpty()) 0 else it.toIntOrNull() ?: -1 }
        var index = 0
        while (index < codes.size) {
            when (val code = codes[index++]) {
                0 -> style = TerminalStyle()
                2 -> style = style.copy(dim = true)
                22 -> style = style.copy(dim = false)
                7 -> style = style.copy(reverse = true)
                27 -> style = style.copy(reverse = false)
                in 30..37 -> style = style.copy(foreground = palette(code - 30))
                in 90..97 -> style = style.copy(foreground = palette(code - 90 + 8))
                in 40..47 -> style = style.copy(background = palette(code - 40))
                in 100..107 -> style = style.copy(background = palette(code - 100 + 8))
                39 -> style = style.copy(foreground = null)
                49 -> style = style.copy(background = null)
                38, 48 -> {
                    val color = when (codes.getOrNull(index++)) {
                        5 -> codes.getOrNull(index++)?.takeIf { it in 0..255 }?.let(::palette)
                        2 -> {
                            val rgb = codes.drop(index).take(3)
                            index += 3
                            if (rgb.size == 3 && rgb.all { it in 0..255 }) {
                                (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
                            } else null
                        }
                        else -> null
                    }
                    if (color != null) {
                        style = if (code == 38) style.copy(foreground = color) else style.copy(background = color)
                    }
                }
            }
        }
    }

    private fun reply(text: String) {
        if (replies.length < 1024) replies.append(text)
    }

    private fun privateMode(code: Int, enabled: Boolean) {
        when (code) {
            1 -> applicationCursorKeys = enabled
            2004 -> bracketedPaste = enabled
            2026 -> updating = enabled
            25 -> cursorVisible = enabled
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
            0 -> {
                blank(row, col, columns)
                for (r in row + 1 until rows) blank(r, 0, columns)
                if (row == 0 && col == 0) viewportErased()
            }
            1 -> {
                for (r in 0 until row) blank(r, 0, columns)
                blank(row, 0, col + 1)
                if (row == rows - 1 && col == columns - 1) viewportErased()
            }
            2 -> {
                for (r in 0 until rows) blank(r, 0, columns)
                viewportErased()
            }
            3 -> if (savedMain == null) scrollback.clear()
        }
    }

    private fun blank(r: Int, from: Int, until: Int) {
        if (from >= until) return
        clearWide(r, from)
        clearWide(r, until - 1)
        for (c in from until until) cells[r][c] = Cell()
        if (until == columns) cells[r].wrapped = false
    }

    private fun editRow(change: (MutableList<Cell>) -> Unit) {
        clearWide(row, col)
        val edited = cells[row].toMutableList().also(change)
        cells[row] = Line(edited.toTypedArray(), cells[row].wrapped && edited.last().written)
    }

    /** The text in front of the cursor, where a waiting program has printed its question. */
    @Synchronized fun textBeforeCursor(): String =
        cells[row].take(if (wrapPending) columns else col).joinToString("") { it.glyph }

    /** History belongs to the main screen, never to an alternate-screen application. */
    @Synchronized fun renderWithScrollback(): String =
        if (savedMain != null || scrollback.isEmpty()) render()
        else scrollback.joinToString("\n") { it.text.trimEnd() } + "\n" + render()

    @Synchronized fun render(): String = cells.joinToString("\n") { it.joinToString("") { cell -> cell.glyph }.trimEnd() }.trimEnd()

    /** Styled viewport. Keep plain output available for copying and existing consumers. */
    @Synchronized fun display(): TerminalDisplay {
        val text = StringBuilder()
        val spans = mutableListOf<TerminalSpan>()
        val plain = TerminalStyle()
        var cursor: IntRange? = null
        if (savedMain == null) scrollback.forEach { text.append(it.text.trimEnd()).append('\n') }
        val lastTextRow = cells.indexOfLast { line -> line.any { it.glyph != " " || it.style.background != null || it.style.reverse } }
        val lastRow = maxOf(lastTextRow, if (cursorVisible) row else -1)
        for (r in 0..lastRow) {
            val line = cells[r]
            val cursorColumn = if (cursorVisible && r == row) {
                if (line[col].glyph.isEmpty()) col - 1 else col
            } else -1
            val lastCell = maxOf(cursorColumn, line.indexOfLast { it.glyph != " " || it.style.background != null || it.style.reverse })
            for (c in 0..lastCell) {
                val cell = line[c]
                if (cell.glyph.isEmpty()) continue
                val start = text.length
                text.append(cell.glyph)
                val end = text.length
                if (c == cursorColumn) cursor = start until end
                if (cell.style == plain) continue
                val previous = spans.lastOrNull()
                if (previous != null && previous.end == start && previous.style == cell.style) {
                    spans[spans.lastIndex] = previous.copy(end = end)
                } else spans += TerminalSpan(start, end, cell.style)
            }
            if (r < lastRow) text.append('\n')
        }
        return TerminalDisplay(text.toString(), spans, cursor)
    }

    private companion object {
        const val MAX_SCROLLBACK = 1000

        private val BASIC_COLORS = intArrayOf(
            0x171A1B, 0xE07073, 0x81BD84, 0xDBC174, 0x7EACF3, 0xC69AD8, 0x76BEBF, 0xD5DADB,
            0x8B9699, 0xFF9698, 0xAFF0AB, 0xF9DD99, 0xA7C6FF, 0xE9BAF8, 0x9DE7E7, 0xFFFFFF,
        )

        fun palette(index: Int): Int {
            if (index < 16) return BASIC_COLORS[index]
            if (index >= 232) return (8 + 10 * (index - 232)) * 0x010101
            val cube = index - 16
            fun level(value: Int) = if (value == 0) 0 else 55 + value * 40
            return (level(cube / 36) shl 16) or (level(cube / 6 % 6) shl 8) or level(cube % 6)
        }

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
