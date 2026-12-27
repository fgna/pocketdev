package de.fgna.pocketdev.nightshift

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.checks.Quiet
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton

private val BoardItem.key get() = "$repository#$number"

/** The open issues an agent can work on, to queue several at once, and what the others lack. */
@Composable
internal fun NightshiftReady(candidates: List<BoardItem>, state: NightshiftState, onQueue: (List<BoardItem>) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    // Nothing is chosen in advance, because every issue uses capacity.
    var chosen by rememberSaveable { mutableStateOf(listOf<String>()) }
    val (ready, others) = candidates.partition { it.gap.isNullOrEmpty() }
    val selected = ready.filter { it.key in chosen }
    PocketDevPage("Queue issues", onBack) {
        if (state.acting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.message?.let { Quiet(it) }
        if (ready.isEmpty()) Quiet("No other issue is ready for an agent. Add an issue on GitHub or prepare an existing one.")
        else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) { PocketDevSectionLabel("Ready") }
                val all = selected.size == ready.size
                QuietButton(onClick = { chosen = if (all) emptyList() else ready.map { it.key } }, enabled = !state.acting) { Text(if (all) "Select none" else "Select all") }
            }
            Issues(ready) { item ->
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(item.key in chosen, enabled = !state.acting, role = Role.Checkbox) { on -> chosen = if (on) chosen + item.key else chosen - item.key }
                        .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = item.key in chosen, onCheckedChange = null, enabled = !state.acting, colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.onSurfaceVariant))
                    About(item)
                }
            }
            SuggestedButton(selected.isNotEmpty(), modifier = Modifier.fillMaxWidth(), enabled = selected.isNotEmpty() && !state.acting, onClick = { onQueue(selected) }) {
                Text(if (selected.isEmpty()) "Queue" else "Queue ${selected.size}")
            }
        }
        if (others.isNotEmpty()) {
            PocketDevSectionLabel("Not ready")
            Issues(others) { item ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open on GitHub") { open(context, item.url) }.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) { About(item) }
                    Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics { })
                }
            }
            Quiet("Tap an issue to see it on GitHub." + if (others.all { it.forOwner }) "" else " What only lacks something can be queued anyway in the list Open.")
        }
    }
}

@Composable
private fun Issues(items: List<BoardItem>, row: @Composable (BoardItem) -> Unit) = PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
    Column {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            row(item)
        }
    }
}

@Composable
private fun About(item: BoardItem) = Column {
    Quiet((listOf("${item.repository.substringAfter('/')} #${item.number}") + item.labels).joinToString(" · "))
    Text(item.title, style = MaterialTheme.typography.bodyLarge)
    if (!item.gap.isNullOrEmpty()) Quiet(item.gap.replaceFirstChar(Char::uppercase))
}
