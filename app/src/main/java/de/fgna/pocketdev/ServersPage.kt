package de.fgna.pocketdev

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.SshVersions
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton

/** Takes no space while there is nothing to choose. */
@Composable
internal fun ServerPicker(servers: List<SshProfile>, selected: String?, enabled: Boolean = true, select: (String) -> Unit) {
    if (servers.size < 2) return
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        servers.forEach { server ->
            FilterChip(selected == server.id, { select(server.id) }, { Text(server.label) }, enabled = enabled)
        }
    }
}

@Composable
internal fun ServersPage(
    state: PocketDevState,
    onSelect: (String) -> Unit,
    onEdit: (String?) -> Unit,
    onCheck: (String) -> Unit,
    /** Returns why the server has to stay, or null. */
    onRemove: (String) -> String?,
    onCreateKey: (String) -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
) {
    var removing by remember { mutableStateOf<SshProfile?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf<SshProfile?>(null) }
    PocketDevPage(SettingsPage.SERVERS.title, onBack, onNavigate) {
        SuggestedButton(state.servers.isEmpty(), modifier = Modifier.fillMaxWidth(), onClick = { onEdit(null) }) { Text("Add server") }
        Text("Servers are the machines PocketDev reaches over SSH. Projects, terminals and files belong to one of them.", style = MaterialTheme.typography.bodySmall)
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.servers.forEach { server ->
            val connection = state.connection(server.id)
            val projects = state.projects.count { it.serverId == server.id }
            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ServiceStatusRow(server.label, connection.sshStatus)
                    Text(
                        server.account + when (projects) { 0 -> ""; 1 -> " · 1 project"; else -> " · $projects projects" },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (connection.sshStatus.state == CheckState.OK) SshVersions.of(server)?.let {
                        Text("${it.software}\n${it.algorithms}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val newKey = state.newKeys[server.id]
                    val busy = newKey?.state == CheckState.CHECKING
                    newKey?.let { ServiceStatusRow("New key", it) }
                    if (state.servers.size > 1) FilterChip(
                        state.selectedServerId == server.id, { onSelect(server.id) }, { Text("Use for new projects and without a project") },
                    )
                    Row {
                        CheckButton(connection.sshStatus) { onCheck(server.id) }
                        QuietButton(onClick = { onEdit(server.id) }, enabled = !busy) { Text("Edit") }
                        QuietButton(onClick = { problem = null; removing = server }, enabled = !busy) { Text("Remove") }
                    }
                    QuietButton(onClick = { creating = server }, enabled = !busy) { Text("Create new key") }
                }
            }
        }
    }
    creating?.let { server ->
        AlertDialog(
            onDismissRequest = { creating = null },
            title = { Text("Create a new key?") },
            text = {
                Text(
                    "${server.account}\n\nPocketDev creates an SSH key on this phone and adds its public part to ~/.ssh/authorized_keys of this account. " +
                        "The private part never leaves the phone.\n\nPocketDev only uses it if signing in with it works. Your password and other keys keep working on the server.",
                )
            },
            confirmButton = { TextButton(onClick = { creating = null; onCreateKey(server.id) }) { Text("Create key") } },
            dismissButton = { TextButton(onClick = { creating = null }) { Text("Cancel") } },
        )
    }
    removing?.let { server ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${server.label}?") },
            text = { Text("${server.account}\n\nPocketDev forgets the credentials and the trusted fingerprint. Nothing changes on the server.") },
            confirmButton = { TextButton(onClick = { removing = null; problem = onRemove(server.id) }) { Text("Remove server") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}
