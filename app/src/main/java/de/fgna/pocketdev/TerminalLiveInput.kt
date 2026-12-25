package de.fgna.pocketdev

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun TerminalLiveInput(
    enabled: Boolean,
    keyboardOpen: Boolean,
    maxKeyboardHeight: Dp,
    onShowSystemKeyboard: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onSend: (String) -> Unit,
    onArrow: (TerminalKey, Int) -> Unit,
    onEnter: () -> Unit,
) {
    KeyRow {
        if (keyboardOpen) Key("Esc", "Escape", 42.dp, enabled) { onSend("\u001b") }
        else {
            Key("Keyboard", "Show system keyboard", 42.dp, enabled, weight = 1.4f, onClick = onShowSystemKeyboard)
            Key("PocketDev", "Show PocketDev keyboard", 42.dp, enabled, weight = 1.4f, onClick = onToggleKeyboard)
        }
        Key("Tab", "Complete with Tab", 42.dp, enabled) { onSend("\t") }
        if (keyboardOpen) {
            Key("⇧Tab", "Shift Tab", 42.dp, enabled) { onSend("\u001b[Z") }
            Key("Alt+→", "Accept one word or move by word", 42.dp, enabled) { onArrow(TerminalKey.RIGHT, 3) }
        } else Key("→", "Arrow right", 42.dp, enabled) { onArrow(TerminalKey.RIGHT, 1) }
        Key("Enter", "Enter", 42.dp, enabled, weight = 1.15f, onClick = onEnter)
    }
    if (!keyboardOpen) return

    var shifted by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    fun type(glyph: String) {
        onSend(glyph)
        shifted = false
    }

    val keyHeight = ((maxKeyboardHeight - 21.dp) / 7).coerceIn(26.dp, 40.dp)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Column(
            modifier = Modifier.heightIn(max = (maxKeyboardHeight - keyHeight - 3.dp).coerceAtLeast(0.dp))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            KeyRow {
                Key("←", "Arrow left", keyHeight, enabled) { onArrow(TerminalKey.LEFT, 1) }
                Key("↑", "Arrow up", keyHeight, enabled) { onArrow(TerminalKey.UP, 1) }
                Key("↓", "Arrow down", keyHeight, enabled) { onArrow(TerminalKey.DOWN, 1) }
                Key("→", "Arrow right", keyHeight, enabled) { onArrow(TerminalKey.RIGHT, 1) }
            }
            val rows = if (symbols) listOf("1234567890", "!@#$%^&*()=", "[]{};:<>\"'", "äöüß+\\`?,")
                else listOf("/-_~|.:", "qwertzuiop", "asdfghjkl", "yxcvbnm")
            rows.forEachIndexed { index, row ->
                KeyRow {
                    if (index == 3 && !symbols) Key("⇧", "Shift", keyHeight, enabled, weight = 1.4f, selected = shifted) { shifted = !shifted }
                    for (char in row) {
                        val glyph = if (shifted) char.uppercase() else char.toString()
                        Key(glyph, glyph, keyHeight, enabled) { type(glyph) }
                    }
                    if (index == 3) Key("⌫", "Backspace", keyHeight, enabled, weight = 1.4f) { onSend("\u007f") }
                }
            }
            if (symbols) KeyRow {
                Key("CTRL-D", "Control D", keyHeight, enabled) { onSend("\u0004") }
                Key("CTRL-C", "Control C", keyHeight, enabled) { onSend("\u0003") }
                Key("CTRL-X", "Control X", keyHeight, enabled) { onSend("\u0018") }
            }
        }
        KeyRow {
            Key("Hide", "Hide keyboard", keyHeight, true, onClick = onToggleKeyboard)
            Key(if (symbols) "ABC" else "123", if (symbols) "Letters keyboard" else "Numbers and symbols keyboard", keyHeight, true) {
                symbols = !symbols
                shifted = false
            }
            Key("Space", "Space", keyHeight, enabled, weight = 3f) { type(" ") }
        }
    }
}

@Composable
private fun KeyRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), content = content)
}

@Composable
private fun RowScope.Key(
    label: String,
    description: String,
    height: Dp,
    enabled: Boolean,
    weight: Float = 1f,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.weight(weight).height(height).clip(MaterialTheme.shapes.small)
            .background(if (selected) colors.surfaceVariant else colors.surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) colors.onSurface else colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}
