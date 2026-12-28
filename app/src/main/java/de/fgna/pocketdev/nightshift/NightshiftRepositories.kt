package de.fgna.pocketdev.nightshift

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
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
    selected: List<String>, manual: List<String>, projects: List<String>, state: NightshiftState,
    onAdd: (String, Boolean, String) -> Unit, onRemove: (String) -> Unit, onCancelTest: () -> Unit, onBack: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var removing by remember { mutableStateOf<String?>(null) }
    var automerge by rememberSaveable { mutableStateOf(true) }
    state.testCommandRepository?.let { repository ->
        var command by rememberSaveable(repository) { mutableStateOf("") }
        PocketDevPage("Add ${repository.substringAfter('/')}", { if (!state.acting) onCancelTest() }) {
            Quiet("No test command was found. Enter the command to run in $repository.")
            OutlinedTextField(
                value = command, onValueChange = { command = it }, enabled = !state.acting,
                label = { Text("Test command") }, placeholder = { Text("python3 scripts/check.py") },
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.acting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            SuggestedButton(command.isNotBlank(), enabled = !state.acting && command.isNotBlank(), onClick = { onAdd(repository, state.testCommandAutomerge, command) }) { Text("Add") }
            QuietButton(enabled = !state.acting, onClick = onCancelTest) { Text("Cancel") }
        }
        return
    }
    // GitHub does not distinguish upper and lower case.
    val others = projects.filter { project -> selected.none { it.equals(project, ignoreCase = true) } }
    fun List<String>.found() = filter { search.trim().lowercase() in it.lowercase() }
    PocketDevPage("Repositories (${selected.size})", onBack) {
        if (state.acting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.message?.let { Quiet(it) }
        if (selected.size + others.size >= SEARCH_FROM) OutlinedTextField(
            value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search") },
        )
        // Nightshift cannot work without a repository.
        Group("Selected", selected.found(), "✕", "Remove", !state.acting && selected.size > 1, manual) { removing = it }
        if (others.isNotEmpty() && !state.outdated) AutomergeSwitch("Merge new repositories automatically", automerge, !state.acting) { automerge = it }
        Group("Projects", others.found(), "+", "Add", !state.acting) { onAdd(it, automerge, "") }
        Quiet("Not in the list? Add it as a project with its GitHub repository under More → Projects.")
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

/** For a project that Nightshift works on. The value comes from the server and is changed there at once. */
@Composable
internal fun ProjectAutomerge(repository: String, state: NightshiftState, onAutomerge: (String, Boolean) -> Unit) {
    val board = state.board?.takeIf { state.enabled } ?: return
    // GitHub does not distinguish upper and lower case, the configuration does.
    val name = board.repositories.firstOrNull { it.equals(repository.trim(), ignoreCase = true) } ?: return
    if (state.outdated) return Quiet("Update Nightshift to choose here whether it merges automatically.")
    var changed by remember(name) { mutableStateOf(false) }
    AutomergeSwitch(
        "Nightshift merges automatically", name !in board.manual, !state.acting,
        "Off: finished work waits for your Merge. Applies at once, without Save project.",
    ) { changed = true; onAutomerge(name, it) }
    if (changed && state.acting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    if (changed) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun AutomergeSwitch(title: String, on: Boolean, enabled: Boolean, explanation: String = "", onChange: (Boolean) -> Unit) = Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(modifier = Modifier.weight(1f)) {
        Text(title)
        if (explanation.isNotEmpty()) Quiet(explanation)
    }
    Switch(checked = on, onCheckedChange = null, enabled = enabled)
}

/** Offered only if Nightshift is missing on the server or is another version than the one PocketDev brings along. */
@Composable
internal fun InstallNightshift(state: NightshiftState, onInstall: () -> Unit) {
    when {
        state.setup == NightshiftSetup.MISSING -> {
            Text("Nightshift is not on this server yet", style = MaterialTheme.typography.titleMedium)
            Quiet(
                "It lets coding agents work through your issues. It is optional and still experimental.\n\n" +
                    "PocketDev puts its files into ~/.local/lib/nightshift, the command nightshift into ~/.local/bin and the service of its board into your own systemd services. It needs no administrator rights.\n\n" +
                    "The server needs Python 3.11, git, the GitHub command line tool gh, and Claude Code or Codex. What is missing is named afterwards.",
            )
        }
        state.outdated -> {
            if (state.board?.active == true) {
                Quiet("Update available after this run")
                return
            }
            Quiet("PocketDev brings another version of Nightshift along. Settings, queue and results stay.")
        }
        else -> return
    }
    val active = state.board?.active == true
    SuggestedButton(!active, enabled = !active && !state.acting, onClick = onInstall) {
        Text(if (state.setup == NightshiftSetup.MISSING) (if (state.installing) "Installing…" else "Install Nightshift") else if (state.installing) "Updating…" else "Update Nightshift")
    }
}

@Composable
private fun Group(title: String, repositories: List<String>, sign: String, action: String, enabled: Boolean, manual: List<String> = emptyList(), onClick: (String) -> Unit) {
    if (repositories.isEmpty()) return
    PocketDevSectionLabel(title)
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column {
            repositories.forEachIndexed { index, repository ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Quiet(repository.substringBefore('/') + if (repository in manual) " · merged by you" else "")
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
