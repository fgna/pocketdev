package de.fgna.pocketdev

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.RepositoryHosting
import de.fgna.pocketdev.project.RepositoryProvider

@Composable
internal fun RepositoryProviderPicker(
    selected: RepositoryProvider,
    forgejoConfigured: Boolean,
    onSelect: (RepositoryProvider) -> Unit,
    enabled: Boolean = true,
) {
    if (!forgejoConfigured && selected == RepositoryProvider.GITHUB) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selected == RepositoryProvider.GITHUB, onClick = { onSelect(RepositoryProvider.GITHUB) },
            label = { Text("GitHub") }, enabled = enabled)
        if (forgejoConfigured || selected == RepositoryProvider.FORGEJO) {
            FilterChip(selected = selected == RepositoryProvider.FORGEJO, onClick = { onSelect(RepositoryProvider.FORGEJO) },
                label = { Text("Forgejo") }, enabled = enabled && forgejoConfigured)
        }
    }
}

@Composable
internal fun RepositoryHostingDialog(
    initial: RepositoryHosting,
    onSave: (RepositoryHosting) -> String?,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf(initial.forgejoUrl) }
    var sshHost by remember { mutableStateOf(initial.forgejoSshHost) }
    var sshPort by remember { mutableStateOf(initial.forgejoSshPort.toString()) }
    var allowHttp by remember { mutableStateOf(initial.allowHttp) }
    var cloneOverWeb by remember { mutableStateOf(initial.cloneOverWeb) }
    var caPath by remember { mutableStateOf(initial.forgejoCaPath) }
    var defaultProvider by remember { mutableStateOf(initial.defaultProvider) }
    var error by remember { mutableStateOf<String?>(null) }
    val settings = RepositoryHosting(url.trim().trimEnd('/'), sshHost.trim(), sshPort.toIntOrNull() ?: 0, allowHttp, defaultProvider, cloneOverWeb, if (url.startsWith("https://")) caPath.trim() else "")
    val resolved = settings.copy(defaultProvider = settings.newProjectProvider)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Repository hosting") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it; error = null }, label = { Text("Forgejo server URL (optional)") },
                    placeholder = { Text("https://forgejo.example") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row {
                    Checkbox(allowHttp, { allowHttp = it; error = null })
                    Text("Allow unencrypted HTTP")
                }
                if (allowHttp) Text("HTTP can expose credentials and repository content on the network. Use only on a trusted network.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(sshHost, { sshHost = it }, label = { Text("Forgejo SSH host (optional)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(sshPort, { sshPort = it }, label = { Text("Forgejo SSH port") }, singleLine = true)
                Row {
                    Checkbox(cloneOverWeb, { cloneOverWeb = it; error = null })
                    Text("Clone using HTTP(S) instead of SSH")
                }
                if (url.startsWith("https://")) OutlinedTextField(caPath, { caPath = it },
                    label = { Text("Trusted CA/certificate path on server (optional)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Text("Install the verified PEM certificate on the development server for HTTPS Git clones. The browser has its own certificate trust settings. Git authentication remains on the development server.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Default for new projects", style = MaterialTheme.typography.titleSmall)
                RepositoryProviderPicker(resolved.defaultProvider, settings.forgejoConfigured, { defaultProvider = it })
                if (!settings.forgejoConfigured) Text("GitHub", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = onSave(resolved)
                if (error == null) onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
