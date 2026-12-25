package de.fgna.pocketdev.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun PocketDevHairlineSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content,
    )
}

@Composable
fun PocketDevSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

enum class PocketDevIndicatorState {
    Neutral,
    Active,
    Warning,
}

@Composable
fun PocketDevContextStrip(
    label: String,
    modifier: Modifier = Modifier,
    state: PocketDevIndicatorState = PocketDevIndicatorState.Neutral,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = when (state) {
            PocketDevIndicatorState.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
            PocketDevIndicatorState.Active -> MaterialTheme.colorScheme.primary
            PocketDevIndicatorState.Warning -> MaterialTheme.colorScheme.error
        }
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(color, CircleShape),
        )
        PocketDevSectionLabel(label)
    }
}

/** For what is always possible. The accent color is left to what makes sense right now. */
@Composable
fun QuietButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) = TextButton(
    onClick, modifier, enabled, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant), content = content,
)

/** Stands out only while its action is the sensible next one. */
@Composable
fun SuggestedButton(suggested: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val marked = modifier.semantics { this.suggested = suggested }
    if (suggested) Button(onClick, marked, enabled, content = content) else OutlinedButton(onClick, marked, enabled, content = content)
}

/** Lets tests see what stands out. */
val SuggestedKey = SemanticsPropertyKey<Boolean>("Suggested")
internal var SemanticsPropertyReceiver.suggested by SuggestedKey

@Composable
fun PocketDevCompactMeta(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
