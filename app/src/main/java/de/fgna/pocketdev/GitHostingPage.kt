package de.fgna.pocketdev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.*
import de.fgna.pocketdev.ssh.GitHubStep
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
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
internal fun GitHostingPage(
    gitHub: @Composable () -> Unit,
    saved: RepositorySettings,
    hasToken: Boolean,
    forgejoStatus: ServiceStatus,
    testForgejo: () -> Unit,
    dismiss: () -> Unit,
    save: suspend (RepositorySettings, String?) -> String?,
) {
    val scope = rememberCoroutineScope()
    val form = remember(saved) { ForgejoForm(saved) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val changed = form.changed(saved)
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    PocketDevPage(
        SettingsPage.GIT.title, onBack = { if (!form.busy) dismiss() },
        // Forgejo edits are saved here; GitHub credentials stay on each server.
        buttons = if (!editing && !changed) null else ({
            OutlinedButton(enabled = !form.busy, onClick = dismiss) { Text("Cancel") }
            Button(enabled = changed && !form.busy, onClick = { form.submit(scope, saved, save, dismiss) }) {
                Text(if (form.busy) "Checking…" else "Save")
            }
        }),
    ) {
        Text("GitHub", style = MaterialTheme.typography.titleMedium)
        gitHub()
        Text("Forgejo", style = MaterialTheme.typography.titleMedium)
        PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (saved.forgejo == null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Only for projects on your own Forgejo server", modifier = Modifier.weight(1f), color = quiet)
                    if (!editing) QuietButton(onClick = { editing = true }) { Text("Set up") }
                } else {
                    ServiceStatusRow(saved.forgejo.base.substringAfter("://"), forgejoStatus) { if (hasToken) CheckButton(forgejoStatus, testForgejo) }
                    if (!editing) QuietButton(onClick = { editing = true }) { Text("Edit") }
                }
                if (editing) {
                    ForgejoFields(form, hasToken)
                    Text("Changing the server affects all Forgejo links and future clones. The browser and the development server keep their own certificate and host key trust.", style = MaterialTheme.typography.bodySmall, color = quiet)
                    if (saved.forgejo != null) TextButton(enabled = !form.busy, onClick = {
                        form.base = ""
                        form.pem = ""
                        form.token = ""
                        form.http = false
                        form.provider = GitProvider.GitHub
                    }) { Text("Remove Forgejo on save") }
                } else form.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        if (saved.forgejo != null) {
            Text("Default for new projects", style = MaterialTheme.typography.titleMedium)
            ProviderPicker(saved, form.provider, !form.busy) { form.provider = it }
        }
    }
}

/** A selected GitHub project's prerequisites; checking never repairs or signs in. */
@Composable
internal fun ProjectReadinessCard(
    state: PocketDevState,
    onCheck: (String) -> Unit,
    onGitHosting: (() -> Unit)? = null,
) {
    val selected = state.project ?: return
    val project = state.projects.firstOrNull { it.id == selected.id } ?: selected
    val server = state.servers.firstOrNull { it.id == project.serverId }
    val readiness = state.projectReadiness[project.id]
    val context = LocalContext.current
    LaunchedEffect(project.id, project.remotePath, project.githubRepository, server) { onCheck(project.id) }
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("GitHub project readiness", style = MaterialTheme.typography.titleMedium)
            Text("${project.githubRepository} · ${server?.label ?: "Server unavailable"}", style = MaterialTheme.typography.bodyMedium)
            Text(project.remotePath, style = MaterialTheme.typography.bodySmall)
            Text("Read-only checks for Git access, PR checks and Nightshift prerequisites. Nightshift setup remains optional.", style = MaterialTheme.typography.bodySmall)
            fun label(capability: Capability?, cli: Boolean = false): String = when {
                readiness?.checking == true -> "Checking…"
                capability == null -> "Not checked"
                capability == Capability.READY -> if (cli) "Authenticated" else "Ready"
                capability == Capability.NO_GIT -> "Missing Git"
                capability == Capability.MISSING -> if (cli) "Missing gh" else "Checkout missing"
                capability == Capability.WRONG_REPOSITORY -> "Origin does not match project"
                capability == Capability.UNAUTHENTICATED -> "Not authenticated"
                else -> "Unavailable — check server access and retry"
            }
            Text("Git checkout · ${label(readiness?.checkout)}")
            Text("GitHub Git access · ${label(readiness?.gitAccess)}")
            Text("GitHub CLI · ${label(readiness?.githubCli, cli = true)}")
            if (readiness?.checking != true) {
                if (readiness?.checkout == Capability.MISSING || readiness?.checkout == Capability.WRONG_REPOSITORY) {
                    Text("Use More → Projects to edit the checkout path or import the repository again.", style = MaterialTheme.typography.bodySmall)
                }
                if (readiness?.checkout == Capability.NO_GIT) {
                    Text("Install Git on this server yourself, then check again.", style = MaterialTheme.typography.bodySmall)
                }
                if (readiness?.githubCli == Capability.MISSING) {
                    SelectionContainer { Text("Install GitHub CLI on this server yourself: https://cli.github.com/", style = MaterialTheme.typography.bodySmall) }
                }
                if (readiness?.githubCli == Capability.UNAUTHENTICATED) {
                    Text("Sign in yourself on this server, then check again. Copying does not run the command.", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text("gh auth login --hostname github.com --web", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    QuietButton(onClick = { copyText(context, "gh auth login --hostname github.com --web") }) { Text("Copy login command") }
                }
            }
            Text("Terminal and Files work without GitHub CLI.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton(enabled = readiness?.checking != true, onClick = { onCheck(project.id) }) { Text("Check readiness") }
                if (onGitHosting != null) QuietButton(onClick = onGitHosting) { Text("Git hosting settings") }
            }
        }
    }
}

private const val NEW_KEY_PAGE = "https://github.com/settings/ssh/new"

/** One line per server: whether it can use GitHub, and the one thing to do if not. */
@Composable
internal fun GitHubServers(
    state: PocketDevState,
    access: Map<String, GitHubAccess>,
    onCheck: (SshProfile) -> Unit,
    onCreate: (SshProfile, passphrase: String) -> Unit,
    onTrust: (SshProfile) -> Unit,
    onUnlock: (SshProfile) -> Unit,
    onAddServer: () -> Unit,
) {
    Text("Your servers sign in to GitHub, not the phone. Each one has its own SSH key.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (state.servers.isEmpty()) {
        SuggestedButton(true, onClick = onAddServer) { Text("Add server") }
        return
    }
    state.servers.forEach { GitHubServer(state, it, access[it.id], onCheck, onCreate, onTrust, onUnlock) }
}

@Composable
internal fun GitHubServer(
    state: PocketDevState,
    server: SshProfile,
    access: GitHubAccess?,
    onCheck: (SshProfile) -> Unit,
    onCreate: (SshProfile, passphrase: String) -> Unit,
    onTrust: (SshProfile) -> Unit,
    onUnlock: (SshProfile) -> Unit,
) {
    val context = LocalContext.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    var creating by remember(server.id) { mutableStateOf(false) }
    val gitHub = access ?: GitHubAccess()
    val unlocked = state.connection(server.id).gitKeyStatus == GitKeyStatus.READY
    LaunchedEffect(server) { if (server.hostKeySha256.isNotBlank()) onCheck(server) }
    // The key was unlocked from here or from a project.
    LaunchedEffect(server.id, unlocked) { if (unlocked && gitHub.step == GitHubStep.LOCKED) onCheck(server) }
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(server.label, style = MaterialTheme.typography.titleMedium)
            Text(
                when (gitHub.step) {
                    GitHubStep.UNKNOWN -> "Not checked yet"
                    GitHubStep.CHECKING -> "Checking…"
                    GitHubStep.NO_KEY -> "No key for GitHub yet"
                    GitHubStep.UNTRUSTED -> if (gitHub.publicKey == null) "No key for GitHub yet" else "This server does not know GitHub yet. PocketDev can add the host key that GitHub publishes."
                    GitHubStep.LOCKED -> "The key is locked"
                    GitHubStep.NOT_ACCEPTED -> "GitHub does not know this key yet. Copy it, add it to your GitHub account, then check again."
                    GitHubStep.READY -> "Signed in as ${gitHub.account}"
                    GitHubStep.FAILED -> gitHub.problem.orEmpty()
                },
                style = MaterialTheme.typography.bodyMedium, color = if (gitHub.step == GitHubStep.FAILED) MaterialTheme.colorScheme.error else quiet,
            )
            state.connection(server.id).gitKeyMessage?.takeIf { gitHub.step == GitHubStep.LOCKED }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val key = gitHub.publicKey
            if (gitHub.step == GitHubStep.NOT_ACCEPTED && key != null) SelectionContainer {
                Text(key, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            if (creating) NewKey(onCancel = { creating = false }) { passphrase ->
                creating = false
                onCreate(server, passphrase)
            } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (gitHub.step) {
                    GitHubStep.CHECKING -> Unit
                    GitHubStep.UNTRUSTED if key != null -> SuggestedButton(true, onClick = { onTrust(server) }) { Text("Add host key") }
                    GitHubStep.NO_KEY, GitHubStep.UNTRUSTED -> SuggestedButton(true, onClick = { creating = true }) { Text("Set up GitHub key") }
                    GitHubStep.LOCKED -> SuggestedButton(true, onClick = { onUnlock(server) }) { Text("Unlock") }
                    GitHubStep.NOT_ACCEPTED -> {
                        if (key != null) SuggestedButton(true, onClick = {
                            copyText(context, key)
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(NEW_KEY_PAGE))) }
                                .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }
                        }) { Text("Copy and open GitHub") }
                        QuietButton(onClick = { onCheck(server) }) { Text("Check") }
                    }
                    else -> QuietButton(onClick = { onCheck(server) }) { Text("Check") }
                }
            }
        }
    }
}

/** The passphrase is never saveable. */
@Composable
private fun NewKey(onCancel: () -> Unit, onCreate: (String) -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    Text(
        "Creates a key on this server and adds the host key that GitHub publishes. The private key stays there. PocketDev does not store the passphrase, so keep it in your password manager.",
        style = MaterialTheme.typography.bodySmall,
    )
    @Composable fun Secret(value: String, label: String, change: (String) -> Unit) = OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    Secret(passphrase, "Passphrase") { passphrase = it }
    Secret(again, "Repeat passphrase") { again = it }
    Text(
        when {
            passphrase != again && again.isNotEmpty() -> "The passphrases differ."
            passphrase.isEmpty() -> "Without one, nobody has to unlock the key, but anyone with access to this account on the server can use it."
            passphrase.length < MIN_PASSPHRASE -> "At least $MIN_PASSPHRASE characters."
            else -> "PocketDev asks for it again after a restart of the server."
        },
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SuggestedButton(
            true, onClick = { onCreate(passphrase) },
            enabled = passphrase == again && (passphrase.isEmpty() || passphrase.length >= MIN_PASSPHRASE),
        ) { Text(if (passphrase.isEmpty()) "Create without passphrase" else "Create key") }
        QuietButton(onClick = onCancel) { Text("Cancel") }
    }
}

private const val MIN_PASSPHRASE = 8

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
