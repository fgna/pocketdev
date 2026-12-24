package de.fgna.pocketdev

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
internal fun ServersDialog(
    state: PocketDevState,
    onSelect: (String) -> Unit,
    onEdit: (String?) -> Unit,
    onCheck: (String) -> Unit,
    /** Returns why the server has to stay, or null. */
    onRemove: (String) -> String?,
    onDismiss: () -> Unit,
) {
    var removing by remember { mutableStateOf<SshProfile?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Servers") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Servers are the machines PocketDev reaches over SSH. Projects, terminals and files belong to one of them.", style = MaterialTheme.typography.bodySmall)
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                state.servers.forEach { server ->
                    val connection = state.connection(server.id)
                    val projects = state.projects.count { it.serverId == server.id }
                    HorizontalDivider()
                    ServiceStatusRow(server.label, connection.sshStatus)
                    Text(
                        server.account + when (projects) { 0 -> ""; 1 -> " · 1 project"; else -> " · $projects projects" },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.servers.size > 1) FilterChip(
                        state.selectedServerId == server.id, { onSelect(server.id) }, { Text("Use for new projects and without a project") },
                    )
                    Row {
                        CheckButton(connection.sshStatus) { onCheck(server.id) }
                        TextButton(onClick = { onEdit(server.id) }) { Text("Edit") }
                        TextButton(onClick = { problem = null; removing = server }) { Text("Remove") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onEdit(null) }) { Text("Add server") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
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
