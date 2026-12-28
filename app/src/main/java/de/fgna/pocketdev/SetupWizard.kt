package de.fgna.pocketdev

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.RepositorySettings
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import java.util.Date

/** Guided first-time setup. Every step can be skipped, retried and reopened without losing saved values. */
@Composable
internal fun SetupWizard(
    state: PocketDevState,
    onEditor: ((ProfileEditorState) -> ProfileEditorState) -> Unit,
    onSaveServer: () -> Unit,
    onSaveForgejo: suspend (RepositorySettings, String?) -> String?,
    onTestForgejo: () -> Unit,
    onAddProject: () -> Unit,
    onCheckProject: (String) -> Unit,
    onGitHosting: () -> Unit,
    onFinish: () -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var showForgejo by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler { if (step > 0) step = 0 else onFinish() }
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Set up PocketDev", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            Text("Step ${step + 1} of 2", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val forgejo = rememberForgejoForm(state.repositories)
        val sshStatus = state.editorServerId?.let { state.connection(it).sshStatus } ?: ServiceStatus()
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (step == 0) {
                Text("Your development server", style = MaterialTheme.typography.titleLarge)
                Text("Follow your projects, coding agents and builds from your phone. PocketDev connects directly over SSH. Nothing needs to be installed on the server for it.", style = MaterialTheme.typography.bodyMedium)
                SshProfileFields(state.editor, state.keepsStoredSecret, onEditor)
                ServiceStatusRow("SSH server", sshStatus)
            } else {
                Text("First project (optional)", style = MaterialTheme.typography.titleLarge)
                Text("SSH is enough for terminal and file transfers. Add or import a project to prepare Git-based delivery; you can also do this later under More → Projects.", style = MaterialTheme.typography.bodyMedium)
                SuggestedButton(state.projects.isEmpty(), onClick = onAddProject, enabled = sshStatus.state == CheckState.OK) {
                    Text("Add or import project")
                }
                if (state.project?.provider == GitProvider.GitHub && !state.project.githubRepository.isBlank()) {
                    ProjectReadinessCard(state, onCheckProject, onGitHosting)
                }
                QuietButton(onClick = { showForgejo = !showForgejo }) { Text("Forgejo (optional)") }
                if (showForgejo) {
                    Text("Only for projects on your own Forgejo server.", style = MaterialTheme.typography.bodyMedium)
                    ForgejoFields(forgejo, state.hasForgejoToken)
                    ServiceStatusRow("Forgejo", state.forgejoStatus)
                    QuietButton(enabled = !forgejo.busy && state.forgejoStatus.state != CheckState.CHECKING, onClick = {
                        if (!forgejo.changed(state.repositories) && state.repositories.forgejo != null) onTestForgejo()
                        else forgejo.submit(scope, state.repositories, onSaveForgejo) {}
                    }) { Text(if (forgejo.busy) "Checking…" else "Save and test Forgejo") }
                }
            }
        }
        if (step == 0) state.editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (step > 0) TextButton(onClick = { step = 0 }) { Text("Back") }
            Spacer(modifier = Modifier.weight(1f))
            if (step == 0) {
                val checking = sshStatus.state == CheckState.CHECKING
                val connected = sshStatus.state == CheckState.OK && state.editor.secret.isEmpty()
                SuggestedButton(connected, onClick = { step = 1 }) { Text(if (state.profile == null) "Skip" else "Next") }
                SuggestedButton(!connected, enabled = !checking, onClick = onSaveServer) {
                    Text(if (checking) "Checking…" else if (connected) "Test again" else "Save and test")
                }
            } else {
                SuggestedButton(state.projects.isNotEmpty() || sshStatus.state != CheckState.OK,
                    enabled = !forgejo.busy, onClick = onFinish) { Text("Finish") }
            }
        }
    }
}

@Composable
internal fun SshProfileFields(
    state: ProfileEditorState,
    keepsStoredSecret: Boolean,
    onChange: ((ProfileEditorState) -> ProfileEditorState) -> Unit,
) {
    val plain = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)
    SshFormSection("Connection details") {
        OutlinedTextField(state.name, { value -> onChange { it.copy(name = value.take(40)) } }, Modifier.fillMaxWidth(),
            label = { Text("Name (optional)") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(state.host, { value -> onChange { it.copy(host = value) } }, Modifier.weight(1f),
                label = { Text("Host") }, singleLine = true, keyboardOptions = plain)
            OutlinedTextField(state.port, { value -> onChange { it.copy(port = value.filter(Char::isDigit).take(5)) } },
                Modifier.weight(0.45f), label = { Text("Port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
    }
    SshFormSection("Authentication") {
        OutlinedTextField(state.username, { value -> onChange { it.copy(username = value) } }, Modifier.fillMaxWidth(),
            label = { Text("Username") }, singleLine = true, keyboardOptions = plain)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((mode, label) in listOf(AuthMode.PASSWORD to "Password", AuthMode.PRIVATE_KEY to "Private key")) {
                FilterChip(state.authMode == mode, { onChange { if (it.authMode == mode) it else it.copy(authMode = mode, secret = "") } }, { Text(label) })
            }
        }
        val password = state.authMode == AuthMode.PASSWORD
        OutlinedTextField(
            state.secret, { value -> onChange { it.copy(secret = value) } }, Modifier.fillMaxWidth(),
            label = { Text(if (password) "Password" else "Private key") },
            placeholder = { if (!password && !keepsStoredSecret) Text("-----BEGIN OPENSSH PRIVATE KEY-----") },
            supportingText = {
                Text(
                    when {
                        keepsStoredSecret && password -> "Password saved. Leave empty to keep it."
                        keepsStoredSecret -> "Private key saved. Leave empty to keep it."
                        password -> "Stored encrypted on this device."
                        else -> "Paste the complete key without a passphrase, including its BEGIN and END lines."
                    },
                )
            },
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            singleLine = password,
            minLines = if (password) 1 else 3,
            maxLines = if (password) 1 else 6,
        )
        Text("On the first connection, confirm the server fingerprint before signing in.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SshFormSection("Shell") {
        CheckboxRow("Login shell (load the server's PATH from ~/.profile)", state.loginShell) { checked ->
            onChange { it.copy(loginShell = checked) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Commands and terminal", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            for ((fish, label) in listOf(false to "Bash", true to "fish")) FilterChip(state.fish == fish, { onChange { it.copy(fish = fish) } }, { Text(label) })
        }
    }
}

@Composable
private fun SshFormSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun CheckboxRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label)
    }
}

/** One service, its state in words and symbol, the time of the last check and what to do about it. */
@Composable
internal fun ServiceStatusRow(
    name: String,
    status: ServiceStatus,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val time = remember(status.checkedAtMs) {
        status.checkedAtMs?.let { DateFormat.getTimeFormat(context).format(Date(it)) }
    }
    val (symbol, color) = when (status.state) {
        CheckState.OK -> "✓" to MaterialTheme.colorScheme.onSurfaceVariant
        CheckState.FAILED -> "!" to MaterialTheme.colorScheme.error
        CheckState.CHECKING -> "…" to MaterialTheme.colorScheme.primary
        CheckState.UNCHECKED, CheckState.NOT_CONFIGURED -> "○" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(symbol, color = color, style = MaterialTheme.typography.titleMedium)
        Column(modifier = Modifier.weight(1f)) {
            Text("$name · ${status.label}" + (time?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
            status.detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = if (status.state == CheckState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            status.publicKeyFingerprint?.let { fingerprint ->
                Text("Client key fingerprint", style = MaterialTheme.typography.labelSmall)
                SelectionContainer { Text(fingerprint, style = MaterialTheme.typography.bodySmall) }
            }
            if (status.vpnHint) VpnSettingsButton()
        }
        action?.invoke()
    }
}

@Composable
internal fun VpnSettingsButton() {
    val context = LocalContext.current
    TextButton(onClick = { openVpnSettings(context) }) { Text("VPN settings") }
}

/** Takes space only while a connection needs attention. Settings always shows both connections. */
@Composable
internal fun ConnectionAttentionCard(
    state: PocketDevState,
    onTestSsh: () -> Unit,
    onConfigureSsh: () -> Unit,
    onTestForgejo: () -> Unit,
    onSettings: () -> Unit,
) {
    val ssh = needsAttention(state.sshStatus)
    // Forgejo matters here only to the project that uses it.
    val forgejo = state.project?.provider == GitProvider.Forgejo && needsAttention(state.forgejoStatus) && state.hasForgejoToken
    if (!ssh && !forgejo) return
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (ssh) ServiceStatusRow("SSH", state.sshStatus) {
                if (state.sshStatus.state == CheckState.NOT_CONFIGURED) TextButton(onClick = onConfigureSsh) { Text("Set up") }
                else CheckButton(state.sshStatus, onTestSsh)
            }
            if (forgejo) ServiceStatusRow("Forgejo", state.forgejoStatus) {
                if (state.forgejoStatus.state == CheckState.FAILED) TextButton(onClick = onSettings) { Text("Git hosting") }
                CheckButton(state.forgejoStatus, onTestForgejo)
            }
        }
    }
}

/** A repeated check keeps the row it was started from, while the routine check at launch does not show one. */
@Composable
private fun needsAttention(status: ServiceStatus): Boolean {
    var last by remember { mutableStateOf(false) }
    if (status.state != CheckState.CHECKING) last = status.state != CheckState.OK
    return last
}

@Composable
internal fun CheckButton(status: ServiceStatus, onCheck: () -> Unit) {
    if (status.state == CheckState.FAILED) TextButton(onClick = onCheck) { Text("Check") }
    else if (status.state != CheckState.CHECKING) QuietButton(onClick = onCheck) { Text("Check") }
}
