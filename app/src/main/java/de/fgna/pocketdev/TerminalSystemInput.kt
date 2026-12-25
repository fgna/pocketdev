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

/** The PTY owns the command line. Hold only pending Android input, including IME composition. */
internal class TerminalImeBuffer {
    val editor = TextFieldState(ANCHOR)

    fun flush(send: (String) -> Unit) {
        val text = editor.text.toString()
        if (text == ANCHOR) return
        editor.edit {
            replace(0, length, ANCHOR)
            selection = TextRange(length)
        }
        // The invisible anchor lets the IME delete a character even when its local buffer is empty.
        val deletion = if (text.startsWith(ANCHOR)) "" else "\u007f"
        val typed = text.removePrefix(ANCHOR).replace('\r', ' ').replace('\n', ' ')
        send(deletion + typed)
    }

    private companion object {
        const val ANCHOR = "\u200b"
    }
}

@Composable
internal fun TerminalSystemInput(
    buffer: TerminalImeBuffer,
    systemKeyboard: Boolean,
    onSend: (String) -> Unit,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val send by rememberUpdatedState(onSend)
    LaunchedEffect(buffer, systemKeyboard) {
        if (systemKeyboard) {
            snapshotFlow { buffer.editor.text.toString() to buffer.editor.composition }.collect { (_, composition) ->
                if (composition == null) buffer.flush(send)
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
            buffer.flush(onSend)
            onEnter()
        },
        // Receive Android IME input while the remote echo remains the visible command line.
        modifier = modifier.size(1.dp).alpha(0f).semantics { hideFromAccessibility() },
    )
}
