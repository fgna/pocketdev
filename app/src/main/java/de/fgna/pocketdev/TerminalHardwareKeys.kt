package de.fgna.pocketdev

import android.view.KeyCharacterMap
import android.view.KeyEvent

/** Translate Android hardware events without opening a text editor or an IME. */
internal class TerminalHardwareKeys(
    private val send: (String) -> Unit,
    private val press: (TerminalKey, Int) -> Unit,
) {
    private var accent = 0

    fun handle(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.isSystem) return false
        val altGr = event.metaState and KeyEvent.META_ALT_RIGHT_ON != 0
        val meta = event.isAltPressed && !altGr
        val modifier = 1 + (if (event.isShiftPressed) 1 else 0) +
            (if (meta) 2 else 0) + (if (event.isCtrlPressed) 4 else 0)
        val arrow = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> TerminalKey.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> TerminalKey.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> TerminalKey.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> TerminalKey.RIGHT
            else -> null
        }
        if (arrow != null) {
            accent = 0
            press(arrow, modifier)
            return true
        }

        fun cursor(final: Char) = if (modifier == 1) "\u001b[$final" else "\u001b[1;$modifier$final"
        fun function(number: Int) = if (modifier == 1) "\u001b[$number~" else "\u001b[$number;$modifier~"
        val sequence = when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007f"
            KeyEvent.KEYCODE_TAB -> if (event.isShiftPressed) "\u001b[Z" else "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_MOVE_HOME -> cursor('H')
            KeyEvent.KEYCODE_MOVE_END -> cursor('F')
            KeyEvent.KEYCODE_INSERT -> function(2)
            KeyEvent.KEYCODE_FORWARD_DEL -> function(3)
            KeyEvent.KEYCODE_PAGE_UP -> function(5)
            KeyEvent.KEYCODE_PAGE_DOWN -> function(6)
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F4 -> {
                val final = 'P' + (event.keyCode - KeyEvent.KEYCODE_F1)
                if (modifier == 1) "\u001bO$final" else cursor(final)
            }
            in KeyEvent.KEYCODE_F5..KeyEvent.KEYCODE_F12 ->
                function(FUNCTION_CODES[event.keyCode - KeyEvent.KEYCODE_F5])
            else -> null
        }
        if (sequence != null) {
            accent = 0
            val prefix = if (meta && event.keyCode in META_SIMPLE_KEYS) "\u001b" else ""
            send(prefix + sequence)
            return true
        }

        var metaState = event.metaState and CTRL_MASK.inv()
        if (meta) metaState = metaState and ALT_MASK.inv()
        val unicode = event.getUnicodeChar(metaState)
        if (unicode == 0) return false
        if (unicode and KeyCharacterMap.COMBINING_ACCENT != 0) {
            accent = unicode and KeyCharacterMap.COMBINING_ACCENT_MASK
            return true
        }
        val text = if (event.isCtrlPressed && !altGr) {
            val control = when (val char = Character.toUpperCase(unicode)) {
                in '@'.code..'_'.code -> char and 31
                ' '.code -> 0
                '?'.code -> 127
                else -> return false
            }
            control.toChar().toString()
        } else if (accent != 0) {
            val composed = KeyCharacterMap.getDeadChar(accent, unicode)
            if (composed == 0) String(Character.toChars(accent)) + String(Character.toChars(unicode))
            else String(Character.toChars(composed))
        } else String(Character.toChars(unicode))
        accent = 0
        send(if (meta) "\u001b$text" else text)
        return true
    }

    private companion object {
        const val CTRL_MASK = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_CTRL_RIGHT_ON
        const val ALT_MASK = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_RIGHT_ON
        val FUNCTION_CODES = intArrayOf(15, 17, 18, 19, 20, 21, 23, 24)
        val META_SIMPLE_KEYS = setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_TAB)
    }
}
