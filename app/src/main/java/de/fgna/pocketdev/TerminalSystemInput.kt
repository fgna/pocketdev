package de.fgna.pocketdev

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/**
 * The PTY owns the command line. This holds only the word that the Android keyboard is still composing, and what of it
 * has already been sent: most keyboards compose every word, and the shell should see each letter.
 */
internal class TerminalImeBuffer {
    // The invisible anchor lets the IME delete a character even when its local buffer is empty.
    val editor = TextFieldState(ANCHOR)
    private var sent = ANCHOR

    /** Sends the difference to what the program already has. */
    fun sync(send: (String) -> Unit, type: (String) -> Unit) {
        val text = editor.text.toString()
        var same = sent.commonPrefixWith(text).length
        // Never half of a surrogate pair.
        if (same > 0 && sent[same - 1].isHighSurrogate()) same--
        val removed = sent.codePointCount(same, sent.length)
        val added = text.substring(same)
        sent = text
        if (removed > 0) send(DELETE.repeat(removed))
        if (added.isNotEmpty()) type(added)
    }

    /** Sends what is left and starts over, before a key or once a word is complete. */
    fun flush(send: (String) -> Unit, type: (String) -> Unit) {
        sync(send, type)
        sent = ANCHOR
        if (editor.text.toString() != ANCHOR) editor.edit {
            replace(0, length, ANCHOR)
            selection = TextRange(length)
        }
    }

    private companion object {
        const val ANCHOR = "\u200b"
        const val DELETE = "\u007f"
    }
}

@Composable
internal fun TerminalSystemInput(
    buffer: TerminalImeBuffer,
    systemKeyboard: Boolean,
    onSend: (String) -> Unit,
    onType: (String) -> Unit,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val send by rememberUpdatedState(onSend)
    val enter by rememberUpdatedState(onEnter)
    // Some keyboards write a line break instead of pressing Send.
    val type by rememberUpdatedState { text: String -> if (text == "\n") enter() else onType(text) }
    LaunchedEffect(buffer, systemKeyboard) {
        if (systemKeyboard) {
            snapshotFlow { buffer.editor.text.toString() to buffer.editor.composition }.collect { (_, composition) ->
                if (composition == null) buffer.flush(send, type) else buffer.sync(send, type)
            }
        }
    }
    BasicTextField(
        state = buffer.editor,
        // Keep hardware focus without starting an IME session until a touch asks for it.
        readOnly = !systemKeyboard,
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            imeAction = ImeAction.Send,
        ),
        onKeyboardAction = KeyboardActionHandler {
            buffer.flush(send, type)
            onEnter()
        },
        // Receive Android IME input while the remote echo remains the visible command line.
        modifier = modifier.size(1.dp).alpha(0f).semantics { hideFromAccessibility() },
    )
}
