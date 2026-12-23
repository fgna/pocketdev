package de.fgna.pocketdev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ProviderPicker(settings: RepositorySettings, selected: GitProvider, enabled: Boolean = true, select: (GitProvider) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GitProvider.entries.filter { it == GitProvider.GitHub || settings.forgejo != null }.forEach { provider ->
            FilterChip(selected == provider, { select(provider) }, { Text(provider.name) }, enabled = enabled)
        }
    }
    if (selected == GitProvider.Forgejo && settings.forgejo == null) {
        Text(RepositorySettings.MISSING, color = MaterialTheme.colorScheme.error)
    }
}

private const val TLS_ERROR = "Cannot verify Forgejo. Check network, hostname and certificate expiry. Verify any replacement certificate independently before updating Settings."

@Composable
internal fun RepositorySettingsDialog(saved: RepositorySettings, dismiss: () -> Unit, save: (RepositorySettings) -> Unit) {
    val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf(saved.forgejo?.base.orEmpty()) }
    var port by remember { mutableStateOf((saved.forgejo?.sshPort ?: 22).toString()) }
    var pem by remember { mutableStateOf(saved.forgejo?.certificate.orEmpty()) }
    var http by remember { mutableStateOf(saved.forgejo?.allowHttp == true) }
    var provider by remember { mutableStateOf(saved.defaultProvider) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Repository settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Default for new projects")
                ProviderPicker(saved, provider, !busy) { provider = it }
                Text("Save Forgejo first to enable it as a default. Changing the server affects all Forgejo links and future clones.")
                OutlinedTextField(base, {
                    base = it
                    http = false
                    pem = ""
                }, enabled = !busy, singleLine = true, label = { Text("Forgejo base URL") })
                OutlinedTextField(port, { port = it }, enabled = !busy, singleLine = true, label = { Text("Git SSH port") })
                if (base.trim().startsWith("http://")) {
                    Text("HTTP exposes logins and diagnostics to interception and modification. Use only on a trusted network.", color = MaterialTheme.colorScheme.error)
                    Row {
                        Checkbox(http, { http = it }, enabled = !busy)
                        Text("Allow HTTP for this instance")
                    }
                } else {
                    Text("For private HTTPS, verify the certificate fingerprint separately before pasting the public certificate. Leave blank for system trust.")
                    OutlinedTextField(pem, { pem = it }, enabled = !busy, maxLines = 5, label = { Text("Verified certificate or CA (PEM)") })
                }
                Text("The browser must trust HTTPS separately. Verify the Git SSH host key on the server. For HTTPS checkouts configure Git’s URL-specific sslCAInfo there.")
                if (saved.forgejo != null) {
                    TextButton(enabled = !busy, onClick = {
                        base = ""
                        pem = ""
                        http = false
                        provider = GitProvider.GitHub
                    }) { Text("Remove Forgejo on save") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val settings = runCatching {
                    val config = base.trim().removeSuffix("/").takeIf { base.isNotBlank() }?.let {
                        ForgejoConfig(it, port.toIntOrNull() ?: 0, http, pem.trim())
                    }
                    RepositorySettings(config, if (config == null) GitProvider.GitHub else provider)
                }.getOrElse {
                    error = if (it is IllegalArgumentException) it.message else TLS_ERROR
                    return@TextButton
                }
                busy = true
                scope.launch {
                    val config = settings.forgejo
                    val verified = config == null || config == saved.forgejo ||
                        withContext(Dispatchers.IO) { runCatching { ForgejoTls.check(config) }.isSuccess }
                    busy = false
                    if (!verified) error = TLS_ERROR
                    else runCatching { save(settings) }.onSuccess { dismiss() }.onFailure { error = it.message }
                }
            }) { Text(if (busy) "Checking…" else "Save") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("Cancel") } },
    )
}

internal suspend fun openRepository(context: Context, settings: RepositorySettings, project: ProjectConfig, draft: Pair<String, String>? = null): Boolean {
    val endpoint = settings.endpoint(project.provider)
    val repo = endpoint.web(project.githubRepository)
    val config = endpoint.forgejo
    if (config != null && !withContext(Dispatchers.IO) { runCatching { ForgejoTls.check(config) }.isSuccess }) {
        Toast.makeText(context, TLS_ERROR, Toast.LENGTH_LONG).show()
        return false
    }
    val uri = if (draft == null) Uri.parse(repo) else Uri.parse(endpoint.issueUrl(project.githubRepository)).buildUpon()
        .appendQueryParameter("title", draft.first).appendQueryParameter("body", draft.second).build()
    return runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }.isSuccess
}
