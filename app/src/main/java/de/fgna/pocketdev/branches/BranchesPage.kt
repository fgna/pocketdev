package de.fgna.pocketdev.branches

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.QuietButton

/** From so many branches on, a filter helps more than it takes space. */
private const val FILTER_FROM = 8

/** A tap switches the checkout and leads back to the project, where the output of Git is. */
@Composable
internal fun BranchesPage(state: BranchesState, busy: Boolean, onSwitch: (GitBranch) -> Unit, onRefresh: () -> Unit, onBack: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    var filter by rememberSaveable { mutableStateOf("") }
    PocketDevPage("Branches", onBack) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    busy -> "A command is running in this project. Switch when it is done."
                    state.loading && state.branches == null -> "Asking the server…"
                    state.loading -> "Asking origin…"
                    else -> "Tap a branch to switch to it. Local edits are kept."
                },
                modifier = Modifier.weight(1f).heightIn(min = 40.dp).padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = quiet,
            )
            if (!state.loading) QuietButton(onClick = onRefresh) { Text("Refresh") }
        }
        state.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        val branches = state.branches.orEmpty()
        if (branches.size >= FILTER_FROM) OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter") }, singleLine = true)
        val shown = branches.filter { filter.trim().lowercase() in it.name.lowercase() }
        if (shown.isNotEmpty()) PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
            Column {
                shown.forEachIndexed { index, branch ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !busy && !branch.current, role = Role.Button) { onSwitch(branch) }
                            .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text((if (branch.current) "✓ " else "") + branch.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            listOfNotNull(
                                "current".takeIf { branch.current }, "only on origin".takeIf { !branch.local },
                                branch.changedAtMs?.let { DateUtils.getRelativeTimeSpanString(it).toString() }, branch.subject.ifBlank { null },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else if (branches.isNotEmpty()) Text("No branch matches the filter.", color = quiet)
    }
}
