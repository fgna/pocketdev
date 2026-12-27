package de.fgna.pocketdev

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.ssh.GitHubStep
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ui.StaysOpen

/** Adds a repository by its name. If that fails, what may solve it is offered here. */
@Composable
internal fun AddProjectDialog(
    state: PocketDevState,
    access: Map<String, GitHubAccess>,
    onAdd: (repository: String, GitProvider, serverId: String?) -> Unit,
    onAdvanced: (GitProvider) -> Unit,
    onDismiss: () -> Unit,
    onCheck: (SshProfile) -> Unit,
    onCreateKey: (SshProfile, passphrase: String) -> Unit,
    onTrust: (SshProfile) -> Unit,
    onUnlock: (SshProfile) -> Unit,
) {
    var provider by rememberSaveable { mutableStateOf(state.repositories.defaultProvider) }
    var repository by rememberSaveable { mutableStateOf("") }
    var serverId by rememberSaveable { mutableStateOf(state.profile?.id) }
    // What failed last. The dialog may show something else by now.
    var tried by rememberSaveable { mutableStateOf("") }
    val busy = state.quickImportBusy
    val server = state.servers.firstOrNull { it.id == serverId }
    val choice = "$serverId $provider ${repository.trim()}"
    val problem = state.quickImportProblem?.takeIf { tried == choice }
    fun add() {
        tried = "$serverId $provider ${repository.trim()}"
        onAdd(repository, provider, serverId)
    }

    val step = access[serverId]?.step
    // Only once after each repair, so that a server that still cannot clone does not try for ever.
    var repaired by remember(choice) { mutableStateOf(true) }
    LaunchedEffect(problem, step) {
        if (problem?.retry != true) return@LaunchedEffect
        if (step == GitHubStep.READY && repaired) {
            repaired = false
            add()
        } else if (step != null && step !in listOf(GitHubStep.READY, GitHubStep.CHECKING, GitHubStep.UNKNOWN)) repaired = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = StaysOpen,
        title = { Text("Add from $provider") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ServerPicker(state.servers, serverId, !busy) { serverId = it }
                ProviderPicker(state.repositories, provider, !busy) { provider = it }
                OutlinedTextField(
                    value = repository, onValueChange = { repository = it },
                    label = { Text("$provider repository") }, placeholder = { Text("example/app") },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                )
                if (problem == null) Text(
                    "Checks ~/Projects on ${server?.label ?: "the SSH server"}. Reuses a matching checkout or clones a missing one.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) Text("Checking server…")
                problem?.let {
                    Text(it.message, color = MaterialTheme.colorScheme.error)
                    it.suggestions.forEach { name ->
                        OutlinedButton(onClick = { repository = name; add() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Add $name") }
                    }
                    if (it.showKey && server != null) GitHubServer(state, server, access[server.id], onCheck, onCreateKey, onTrust, onUnlock)
                }
            }
        },
        confirmButton = { TextButton(onClick = ::add, enabled = repository.isNotBlank() && !busy) { Text("Add project") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onAdvanced(provider) }, enabled = !busy) { Text("Advanced") }
                TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
            }
        },
    )
}
