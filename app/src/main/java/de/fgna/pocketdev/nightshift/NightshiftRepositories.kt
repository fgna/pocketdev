package de.fgna.pocketdev.nightshift

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.checks.Quiet
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton

private const val SEARCH_FROM = 8

/** What Nightshift works on, and the GitHub projects of PocketDev that can be added. */
@Composable
internal fun NightshiftRepositories(
    selected: List<String>, projects: List<String>, state: NightshiftState,
    onAdd: (String) -> Unit, onRemove: (String) -> Unit, onUpdate: () -> Unit, onBack: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var removing by remember { mutableStateOf<String?>(null) }
    // GitHub does not distinguish upper and lower case.
    val others = projects.filter { project -> selected.none { it.equals(project, ignoreCase = true) } }
    fun List<String>.found() = filter { search.trim().lowercase() in it.lowercase() }
    PocketDevPage("Repositories (${selected.size})", onBack) {
        if (state.acting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.message?.let { Quiet(it) }
        // Versions that cannot change their models cannot remove a repository either.
        if (state.board?.models == null) UpdateNightshift("The installed version cannot remove a repository yet.", state, onUpdate)
        if (selected.size + others.size >= SEARCH_FROM) OutlinedTextField(
            value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search") },
        )
        // Nightshift cannot work without a repository.
        Group("Selected", selected.found(), "✕", "Remove", !state.acting && selected.size > 1) { removing = it }
        Group("Projects", others.found(), "+", "Add", !state.acting, onAdd)
        if (projects.isEmpty()) Quiet("Projects with a GitHub repository appear here.")
        else if (others.isEmpty()) Quiet("All GitHub projects are selected.")
    }
    removing?.let { repository ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${repository.substringAfter('/')}?") },
            text = { Text("Nightshift stops working on $repository and forgets its test command. Issues, branches and folders stay.") },
            confirmButton = { TextButton(onClick = { removing = null; onRemove(repository) }) { Text("Remove") } },
            dismissButton = { QuietButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

/** Offered only if the installed version lacks something that PocketDev needs. */
@Composable
internal fun UpdateNightshift(reason: String, state: NightshiftState, onUpdate: () -> Unit) {
    val active = state.board?.active == true
    Quiet(if (active) "$reason It can be updated when the run has ended." else reason)
    SuggestedButton(!active, enabled = !active && !state.acting, onClick = onUpdate) { Text(if (state.updating) "Updating…" else "Update Nightshift") }
    if (state.updating) Quiet("This can take a minute.")
    state.updateLog?.let { SelectionContainer { Quiet(it) } }
}

@Composable
private fun Group(title: String, repositories: List<String>, sign: String, action: String, enabled: Boolean, onClick: (String) -> Unit) {
    if (repositories.isEmpty()) return
    PocketDevSectionLabel(title)
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column {
            repositories.forEachIndexed { index, repository ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Quiet(repository.substringBefore('/'))
                        Text(repository.substringAfter('/'), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    QuietButton(onClick = { onClick(repository) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "$action $repository" }) {
                        Text(sign, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
}
