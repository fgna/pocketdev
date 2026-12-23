package de.fgna.pocketdev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.*
import kotlinx.coroutines.CoroutineScope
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

/** GitHub answers 414 above roughly 8 KiB. */
private const val MAX_ISSUE_URL = 7_500

private const val TLS_ERROR = "Cannot verify Forgejo. Check network, hostname and certificate expiry. Verify any replacement certificate independently before updating Settings."

/** Editable Forgejo settings shared by the setup wizard and the settings dialog. The token is never saveable. */
internal class ForgejoForm(saved: RepositorySettings) {
    var base by mutableStateOf(saved.forgejo?.base.orEmpty())
    var port by mutableStateOf((saved.forgejo?.sshPort ?: 22).toString())
    var pem by mutableStateOf(saved.forgejo?.certificate.orEmpty())
    var http by mutableStateOf(saved.forgejo?.allowHttp == true)
    var token by mutableStateOf("")
    var provider by mutableStateOf(saved.defaultProvider)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)

    fun settings(): RepositorySettings {
        val config = base.trim().removeSuffix("/").takeIf { it.isNotBlank() }?.let {
            ForgejoConfig(it, port.toIntOrNull() ?: 0, http, pem.trim())
        }
        return RepositorySettings(config, if (config == null) GitProvider.GitHub else provider)
    }

    fun changed(saved: RepositorySettings): Boolean =
        token.isNotBlank() || runCatching { settings() }.getOrNull() != saved

    fun submit(
        scope: CoroutineScope,
        saved: RepositorySettings,
        save: suspend (RepositorySettings, String?) -> String?,
        done: () -> Unit,
    ) {
        val settings = runCatching { settings() }.getOrElse {
            // Only our own validation messages are written for people.
            error = if (it is IllegalArgumentException) it.message else TLS_ERROR
            return
        }
        if (settings.forgejo == null && saved.forgejo == null && token.isNotBlank()) {
            error = "Enter the Forgejo base URL."
            return
        }
        busy = true
        error = null
        scope.launch {
            try {
                error = save(settings, token.trim().ifEmpty { null })
                if (error == null) {
                    token = ""
                    done()
                }
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberForgejoForm(saved: RepositorySettings): ForgejoForm = remember { ForgejoForm(saved) }

@Composable
internal fun ForgejoFields(form: ForgejoForm, hasToken: Boolean) {
    val plain = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(form.base, {
            form.base = it
            // Consent and trust belong to one instance and are never carried over to another.
            form.http = false
            form.pem = ""
            form.token = ""
        }, Modifier.fillMaxWidth(), enabled = !form.busy, singleLine = true, keyboardOptions = plain,
            label = { Text("Base URL") }, placeholder = { Text("https://forge.example.org") })
        OutlinedTextField(
            form.token, { form.token = it }, Modifier.fillMaxWidth(), enabled = !form.busy, singleLine = true,
            label = { Text("Access token (optional)") },
            supportingText = {
                Text(if (hasToken) "Leave empty to keep the stored token." else "Used only to check your sign-in. The read:user permission is enough.")
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(form.port, { form.port = it.filter(Char::isDigit).take(5) }, Modifier.fillMaxWidth(), enabled = !form.busy,
            singleLine = true, label = { Text("Git SSH port") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        if (form.base.trim().startsWith("http://")) {
            Text("HTTP exposes logins, the access token and diagnostics to interception and modification. Use only on a trusted network.", color = MaterialTheme.colorScheme.error)
            CheckboxRow("Allow HTTP for this instance", form.http, !form.busy) { form.http = it }
        } else {
            OutlinedTextField(form.pem, { form.pem = it }, Modifier.fillMaxWidth(), enabled = !form.busy, maxLines = 5,
                label = { Text("Private certificate or CA (PEM, optional)") },
                supportingText = { Text("Only for self-signed certificates. Compare the fingerprint with the administrator first.") })
        }
        form.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun RepositorySettingsDialog(
    saved: RepositorySettings,
    hasToken: Boolean,
    sshStatus: ServiceStatus,
    forgejoStatus: ServiceStatus,
    testSsh: () -> Unit,
    testForgejo: () -> Unit,
    dismiss: () -> Unit,
    openSetup: () -> Unit,
    save: suspend (RepositorySettings, String?) -> String?,
) {
    val scope = rememberCoroutineScope()
    val form = rememberForgejoForm(saved)
    AlertDialog(
        onDismissRequest = { if (!form.busy) dismiss() },
        title = { Text("Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ServiceStatusRow("SSH", sshStatus) {
                    if (sshStatus.state != CheckState.NOT_CONFIGURED) CheckButton(sshStatus, testSsh)
                }
                ServiceStatusRow("Forgejo", forgejoStatus) { if (hasToken) CheckButton(forgejoStatus, testForgejo) }
                TextButton(enabled = !form.busy, onClick = openSetup) { Text("Open setup wizard") }
                Text("Default for new projects", style = MaterialTheme.typography.titleMedium)
                ProviderPicker(saved, form.provider, !form.busy) { form.provider = it }
                if (saved.forgejo == null) Text("Save Forgejo first to choose it as the default.", style = MaterialTheme.typography.bodySmall)
                Text("Forgejo server", style = MaterialTheme.typography.titleMedium)
                ForgejoFields(form, hasToken)
                Text("Changing the server affects all Forgejo links and future clones. The browser and the development server keep their own certificate and host key trust.", style = MaterialTheme.typography.bodySmall)
                if (saved.forgejo != null) {
                    TextButton(enabled = !form.busy, onClick = {
                        form.base = ""
                        form.pem = ""
                        form.token = ""
                        form.http = false
                        form.provider = GitProvider.GitHub
                    }) { Text("Remove Forgejo on save") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !form.busy, onClick = { form.submit(scope, saved, save, dismiss) }) {
                Text(if (form.busy) "Checking…" else "Save")
            }
        },
        dismissButton = { TextButton(enabled = !form.busy, onClick = dismiss) { Text("Cancel") } },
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
    val uri = if (draft == null) Uri.parse(repo) else {
        val issue = Uri.parse(endpoint.issueUrl(project.githubRepository)).buildUpon().appendQueryParameter("title", draft.first).build()
        val complete = issue.buildUpon().appendQueryParameter("body", draft.second).build()
        // Web servers reject longer request lines, which would lose the reviewed draft.
        if (complete.toString().length <= MAX_ISSUE_URL) complete else {
            copyText(context, draft.second)
            Toast.makeText(context, "The draft is too long for a link. It was copied; paste it as the description.", Toast.LENGTH_LONG).show()
            issue
        }
    }
    return runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }.isSuccess
}
