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
import androidx.compose.ui.unit.sp

/** PocketDev's own keyboard. The keys above it, such as Ctrl-C and Tab, belong to every way of typing. */
@Composable
internal fun TerminalKeyboard(enabled: Boolean, maxHeight: Dp, onHide: () -> Unit, onSend: (String) -> Unit) {
    var shifted by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    fun type(glyph: String) {
        onSend(glyph)
        shifted = false
    }
    // On a low screen the letters scroll instead of shrinking.
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Column(
            modifier = Modifier.heightIn(max = (maxHeight - KEY_HEIGHT - 3.dp).coerceAtLeast(KEY_HEIGHT)).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val rows = if (symbols) listOf("1234567890", "!@#$%^&*()=", "[]{};:<>\"'", "äöüß+\\`?,")
                else listOf("/-_~|.:", "qwertzuiop", "asdfghjkl", "yxcvbnm")
            rows.forEachIndexed { index, row ->
                KeyRow {
                    if (index == 3 && !symbols) Key("⇧", "Shift", enabled, weight = 1.4f, selected = shifted) { shifted = !shifted }
                    for (char in row) {
                        val glyph = if (shifted) char.uppercase() else char.toString()
                        Key(glyph, glyph, enabled, characterKey = true) { type(glyph) }
                    }
                    if (index == 3) Key("⌫", "Backspace", enabled, weight = 1.4f) { onSend("\u007f") }
                }
            }
        }
        KeyRow {
            Key("Hide", "Hide keyboard", true, onClick = onHide)
            Key(if (symbols) "ABC" else "123", if (symbols) "Letters keyboard" else "Numbers and symbols keyboard", true) {
                symbols = !symbols
                shifted = false
            }
            Key("Space", "Space", enabled, weight = 3f) { type(" ") }
        }
    }
}

/** What the keyboard takes at most: five rows. */
internal val TERMINAL_KEYBOARD_HEIGHT = 252.dp
private val KEY_HEIGHT = 48.dp

@Composable
private fun KeyRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), content = content)
}

@Composable
private fun RowScope.Key(
    label: String,
    description: String,
    enabled: Boolean,
    weight: Float = 1f,
    selected: Boolean = false,
    characterKey: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.weight(weight).height(KEY_HEIGHT).clip(MaterialTheme.shapes.small)
            .background(if (selected) colors.surfaceVariant else colors.surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        val typography = MaterialTheme.typography.labelMedium
        Text(
            text = label,
            color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            style = if (characterKey) typography.copy(fontSize = 16.sp) else typography,
            maxLines = 1,
        )
    }
}
