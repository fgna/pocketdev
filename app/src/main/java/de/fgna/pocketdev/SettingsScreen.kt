package de.fgna.pocketdev

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.ssh.LocalPortForwardState
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.MORE_PAGE
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton

/** What is not needed all the time: files, the terminal and the settings. The titles are also the destinations used for navigation. */
enum class SettingsPage(val title: String) {
    MENU(MORE_PAGE), PROJECTS("Projects"), SERVERS("Servers"), GIT("Git hosting"), TUNNEL("SSH tunnel"),
    /** Not only "Nightshift", which is the main page. */
    NIGHTSHIFT("Nightshift settings"),
}

@Composable
internal fun SettingsMenu(state: PocketDevState, tunnel: LocalPortForwardState, nightshift: NightshiftState, onNavigate: (String) -> Unit, onSetup: () -> Unit) {
    PocketDevPage(SettingsPage.MENU.title, onBack = null, onNavigate = onNavigate) {
        Entry("Files", "Move files between phone and server") { onNavigate("Files") }
        Entry(
            "Terminal",
            if (state.terminalAvailable) "In ${state.currentWorkingDirectory}"
            else if (state.command.running) "Available when the running command has ended" else "Available once the server is connected",
            enabled = state.terminalAvailable,
        ) { onNavigate("Terminal") }
        PocketDevSectionLabel("Settings", Modifier.padding(top = 8.dp))
        fun count(number: Int, name: String) = if (number == 1) "1 $name" else "$number ${name}s"
        val failed = state.servers.count { state.connection(it.id).sshStatus.state == CheckState.FAILED }
        Entry(SettingsPage.PROJECTS.title, count(state.projects.size, "project")) { onNavigate(SettingsPage.PROJECTS.title) }
        Entry(
            SettingsPage.SERVERS.title,
            when {
                failed > 0 -> "${count(state.servers.size, "server")} · $failed not connected"
                state.servers.size == 1 -> "${state.servers.single().label} · ${state.connection(state.servers.single().id).sshStatus.label}"
                else -> count(state.servers.size, "server")
            },
            attention = failed > 0,
        ) { onNavigate(SettingsPage.SERVERS.title) }
        Entry(
            SettingsPage.GIT.title,
            if (state.repositories.forgejo == null) "GitHub" else "GitHub and Forgejo · ${state.forgejoStatus.label}",
            attention = state.forgejoStatus.state == CheckState.FAILED,
        ) { onNavigate(SettingsPage.GIT.title) }
        Entry(
            SettingsPage.TUNNEL.title,
            when (tunnel) {
                is LocalPortForwardState.Starting -> "Starting"
                is LocalPortForwardState.Active -> "Active"
                is LocalPortForwardState.Failed -> "Failed and stopped"
                else -> "Stopped"
            },
            attention = tunnel is LocalPortForwardState.Failed,
        ) { onNavigate(SettingsPage.TUNNEL.title) }
        Entry("Nightshift", if (nightshift.enabled) "On" else "Off") { onNavigate(SettingsPage.NIGHTSHIFT.title) }
        Entry("Setup wizard", "Server and Forgejo step by step", onClick = onSetup)
    }
}

@Composable
private fun Entry(title: String, detail: String, attention: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    detail, style = MaterialTheme.typography.bodySmall,
                    color = if (attention) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ProjectsPage(
    state: PocketDevState,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
) {
    PocketDevPage(SettingsPage.PROJECTS.title, onBack, onNavigate) {
        SuggestedButton(state.projects.isEmpty(), modifier = Modifier.fillMaxWidth(), onClick = onNew) { Text("Add project") }
        if (state.projects.isEmpty()) Text("No projects configured yet.", style = MaterialTheme.typography.bodyMedium)
        state.projects.forEach { project ->
            val server = state.servers.takeIf { it.size > 1 }?.firstOrNull { it.id == project.serverId }?.let { " · ${it.label}" }.orEmpty()
            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Open project") { onSelect(project.id) }) {
                Row(modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text((if (project.id == state.project?.id) "✓ ${project.name}" else project.name) + server, style = MaterialTheme.typography.titleMedium)
                        Text(project.remotePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    QuietButton(onClick = { onEdit(project.id) }) { Text("Edit") }
                }
            }
        }
    }
}

@Composable
internal fun ServerEditorPage(
    state: PocketDevState,
    onChange: ((ProfileEditorState) -> ProfileEditorState) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    PocketDevPage(
        if (state.editorServerId == null) "Add server" else "Edit server", onBack = onDismiss,
        buttons = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
            Button(onClick = onSave) { Text("Save") }
        },
    ) { SshProfileFields(state.editor, state.keepsStoredSecret, onChange) }
}

@Composable
internal fun NightshiftPage(
    state: PocketDevState,
    nightshift: NightshiftState,
    onEnabled: (Boolean) -> Unit,
    onServer: (String) -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
) {
    PocketDevPage("Nightshift", onBack, onNavigate) {
        PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().toggleable(nightshift.enabled, role = Role.Switch, onValueChange = onEnabled)) {
            Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Show Nightshift at the top", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = nightshift.enabled, onCheckedChange = null)
            }
        }
        Text(
            "Nightshift lets coding agents work through your queued issues and pull requests on the server. PocketDev shows its board and controls it.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.servers.isEmpty()) Text("Add the server on which it is installed under Servers.", color = MaterialTheme.colorScheme.error)
        if (nightshift.enabled && state.servers.size > 1) {
            Text("Server", style = MaterialTheme.typography.titleMedium)
            ServerPicker(state.servers, nightshift.serverId.takeIf { id -> state.servers.any { it.id == id } } ?: state.servers.first().id, select = onServer)
        }
    }
}
