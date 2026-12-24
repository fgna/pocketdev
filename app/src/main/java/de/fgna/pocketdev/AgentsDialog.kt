package de.fgna.pocketdev

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.agent.AgentProfile
import de.fgna.pocketdev.agent.AgentType
import de.fgna.pocketdev.ssh.SshProfile

@Composable
internal fun AgentsDialog(
    state: PocketDevState,
    onStart: (AgentLaunch) -> Unit,
    onSelect: (String) -> Unit,
    onTest: (String) -> Unit,
    /** Returns what to correct, or null once saved. */
    onSave: (AgentProfile) -> String?,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<AgentProfile?>(null) }
    var removing by remember { mutableStateOf<AgentProfile?>(null) }
    var starting by remember { mutableStateOf<AgentLaunch?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Agents") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Agents are AI tools installed on one of your servers. PocketDev starts them in the SSH terminal; they sign in on the server.", style = MaterialTheme.typography.bodySmall)
                if (state.servers.isEmpty()) Text("Add a server first.")
                state.agents.agents.forEach { agent ->
                    val server = state.servers.firstOrNull { it.id == agent.serverId }
                    val launch = state.agentLaunch(agent.id)
                    HorizontalDivider()
                    Text(agent.name, style = MaterialTheme.typography.titleMedium)
                    Text("${agent.type.label} on ${server?.description ?: "a removed server"}\n${agent.command}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.agentChecks[agent.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (launch == null && server != null) Text("Check ${server.label} under Servers first.", style = MaterialTheme.typography.bodySmall)
                    if (state.agents.agents.count { it.serverId == agent.serverId } > 1) FilterChip(
                        state.agents.on(agent.serverId)?.id == agent.id, { onSelect(agent.id) }, { Text("Show in the workspace") },
                    )
                    Row {
                        TextButton(enabled = launch != null, onClick = { starting = launch }) { Text("Start") }
                        TextButton(enabled = launch != null, onClick = { onTest(agent.id) }) { Text("Test") }
                        TextButton(onClick = { editing = agent }) { Text("Edit") }
                        TextButton(onClick = { removing = agent }) { Text("Remove") }
                    }
                }
            }
        },
        confirmButton = {
            val serverId = state.profile?.id ?: state.selectedServerId
            TextButton(enabled = serverId != null, onClick = {
                val type = AgentType.CLAUDE_CODE
                editing = AgentProfile("", type.label, serverId!!, type, type.command)
            }) { Text("Add agent") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
    starting?.let { launch ->
        AlertDialog(
            onDismissRequest = { starting = null },
            title = { Text("Start ${launch.agent.name}?") },
            text = { Text("${launch.server.description}\n${launch.directory}\n\n${launch.agent.command}") },
            confirmButton = { TextButton(onClick = { starting = null; onStart(launch) }) { Text("Start agent") } },
            dismissButton = { TextButton(onClick = { starting = null }) { Text("Cancel") } },
        )
    }
    removing?.let { agent ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${agent.name}?") },
            text = { Text("Only the entry in PocketDev is removed. The program stays on the server.") },
            confirmButton = { TextButton(onClick = { removing = null; onRemove(agent.id) }) { Text("Remove agent") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    editing?.let { agent -> AgentEditor(agent, state.servers, onSave) { editing = null } }
}

@Composable
private fun AgentEditor(initial: AgentProfile, servers: List<SshProfile>, onSave: (AgentProfile) -> String?, onDismiss: () -> Unit) {
    var agent by remember { mutableStateOf(initial) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id.isEmpty()) "New agent" else "Edit agent") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Server: ${servers.firstOrNull { it.id == agent.serverId }?.description.orEmpty()}", style = MaterialTheme.typography.bodyMedium)
                ServerPicker(servers, agent.serverId) { agent = agent.copy(serverId = it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AgentType.entries.forEach { type ->
                        FilterChip(agent.type == type, {
                            // Replace only what the previous type had filled in.
                            agent = agent.copy(
                                type = type,
                                name = if (agent.name == agent.type.label) type.label.takeIf { type != AgentType.OTHER }.orEmpty() else agent.name.ifBlank { type.label.takeIf { type != AgentType.OTHER }.orEmpty() },
                                command = if (agent.command == agent.type.command) type.command else agent.command,
                            )
                        }, { Text(type.label) })
                    }
                }
                OutlinedTextField(agent.name, { agent = agent.copy(name = it.take(40)); problem = null }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(
                    agent.command, { agent = agent.copy(command = it); problem = null }, Modifier.fillMaxWidth(), label = { Text("Command") }, singleLine = true,
                    supportingText = { Text("Typed into the terminal in the project folder. Do not enter passwords or tokens here.") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                )
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { problem = onSave(agent); if (problem == null) onDismiss() }) { Text("Save agent") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
