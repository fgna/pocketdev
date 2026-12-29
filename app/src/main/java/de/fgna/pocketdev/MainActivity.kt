package de.fgna.pocketdev

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import de.fgna.pocketdev.transfer.FileTransferViewModel
import androidx.compose.runtime.rememberCoroutineScope
import de.fgna.pocketdev.nightshift.Agent
import de.fgna.pocketdev.nightshift.AgentModels
import de.fgna.pocketdev.nightshift.WeeklyReset
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.project.ApkApps
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.fgna.pocketdev.project.GitProvider
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontFamily
import de.fgna.pocketdev.ui.QuietButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.artifact.ApkInstaller
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import de.fgna.pocketdev.diagnostics.DiagnosticDraftBuilder
import de.fgna.pocketdev.diagnostics.DiagnosticIssueDraft
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.branches.BranchesPage
import de.fgna.pocketdev.overview.ProjectOverview
import de.fgna.pocketdev.overview.Suggestion
import de.fgna.pocketdev.ui.PocketDevTheme
import java.io.File
import de.fgna.pocketdev.ui.StaysOpen

@Composable
fun PocketDevApp(
    vm: PocketDevViewModel = viewModel(),
    onNavigate: (String) -> Unit = {},
    settingsPage: SettingsPage? = null,
    openTerminals: Int = 0,
    usePocketDevKeyboard: Boolean = false,
    onPocketDevKeyboard: (Boolean) -> Unit = {},
    nightshift: NightshiftState = NightshiftState(),
    onNightshiftEnabled: (Boolean) -> Unit = {},
    onNightshiftNotify: (Boolean) -> Unit = {},
    onNightshiftServer: (String) -> Unit = {},
    onNightshiftRefresh: () -> Unit = {},
    onNightshiftModels: (AgentModels) -> Unit = {},
    onNightshiftReset: (Agent, WeeklyReset?) -> Unit = { _, _ -> },
    onNightshiftInstall: () -> Unit = {},
    onNightshiftAutomerge: (String, Boolean) -> Unit = { _, _ -> },
    tabsWithNews: List<String> = emptyList(),
    onSettingsBack: () -> Unit = {},
    onChecks: (projectId: String) -> Unit = {},
    onCheckBranch: (projectId: String, branch: String) -> Unit = { _, _ -> },
    onAcceptance: (projectId: String) -> Unit = {},
    overview: List<ProjectOverview> = emptyList(),
    onRefreshStatus: (projectId: String) -> Unit = {},
    onSelectApp: (projectId: String, path: String) -> Unit = { _, _ -> },
    onStop: () -> Unit = {},
    onPrepare: (String, String) -> Unit = { _, _ -> },
    transfers: FileTransferViewModel = viewModel(),
) {
    val state by vm.state.collectAsState()
    val branches by vm.branches.state.collectAsState()
    val context = LocalContext.current
    val transferState by transfers.state.collectAsState()
    val chooseWorkspaceFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) transfers.cancelWorkspaceFolderChoice()
        else runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.onSuccess { transfers.chooseWorkspaceFolder(uri) }.onFailure {
            transfers.cancelWorkspaceFolderChoice()
            transfers.reportPhoneFolderError("Could not keep access to this folder: ${it.message}")
        }
    }
    LaunchedEffect(transferState.choosePhoneFolder) {
        if (transferState.choosePhoneFolder) {
            transfers.phoneFolderAsked()
            chooseWorkspaceFolder.launch(null)
        }
    }
    var issueDraft by remember(state.project?.id, state.project?.provider, state.project?.githubRepository, state.repositories) { mutableStateOf<DiagnosticIssueDraft?>(null) }
    val scope = rememberCoroutineScope()
    var pendingNetworkAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var lanPermissionAsked by rememberSaveable { mutableStateOf(false) }

    val nearbyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        // Only servers on the local network can need this permission, so a refusal must not block others.
        if (!granted) Toast.makeText(context, "Without the Nearby devices permission, Android may block servers on your local network.", Toast.LENGTH_LONG).show()
        pendingNetworkAction?.invoke()
        pendingNetworkAction = null
    }

    val withLanPermission: (() -> Unit) -> Unit = { action ->
        if (
            !lanPermissionAsked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED
        ) {
            lanPermissionAsked = true
            pendingNetworkAction = action
            nearbyPermissionLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else action()
    }
    val runWithLanPermission = {
        // Bound to this tab, even if another one is selected while the permission dialog is open.
        state.commandSessionId?.let { tabId -> withLanPermission { vm.runCommand(tabId) } }
        Unit
    }
    val runProjectAction: (String) -> Unit = { actionId ->
        if (vm.prepareProjectAction(actionId)) runWithLanPermission()
    }

    PocketDevTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (state.setupOpen) SetupWizard(
                state = state,
                onEditor = vm::updateEditor,
                onSaveServer = { withLanPermission { vm.saveEditor() } },
                onSaveForgejo = vm::connectRepositories,
                onTestForgejo = vm::testForgejo,
                onAddProject = vm::openQuickImport,
                onCheckProject = { withLanPermission { vm.checkProjectReadiness(it) } },
                onGitHosting = { vm.closeSetup(); onNavigate(SettingsPage.GIT.title) },
                onFinish = vm::closeSetup,
            ) else if (state.editorOpen) ServerEditorPage(
                state = state, onChange = vm::updateEditor, onDismiss = vm::closeEditor,
                onTest = { withLanPermission { vm.testEditor() } },
                onSave = {
                    withLanPermission {
                        // A new server for the open project settings leads back to them.
                        if (vm.saveEditor() && !state.projectEditorOpen) onNavigate(SettingsPage.SERVERS.title)
                    }
                },
            ) else if (state.projectEditorOpen) {
                LaunchedEffect(nightshift.enabled) { if (nightshift.enabled) onNightshiftRefresh() }
                ProjectEditorPage(
                    state = state.projectEditor,
                    servers = state.servers,
                    repositories = state.repositories,
                    nightshift = nightshift,
                    onAutomerge = onNightshiftAutomerge,
                    editingExisting = state.projectEditorId != null,
                    profiles = state.actionProfiles,
                    profileUseCount = state.projects.count { it.actionProfileId == state.projectEditor.actionProfileId },
                    onSelectProfile = vm::selectActionProfile,
                    onSaveProfile = vm::saveActionProfile,
                    onChange = vm::updateProjectEditor,
                    onAddServer = { vm.openEditor(null) },
                    onDismiss = vm::closeProjectEditor,
                    onSave = vm::saveProjectEditor,
                    onDelete = vm::deleteEditedProject,
                )
            } else if (settingsPage != null) {
                if (settingsPage == SettingsPage.MENU) BackHandler { onNavigate("Workspace") }
                when (settingsPage) {
                    SettingsPage.MENU -> SettingsMenu(
                        state, nightshift, openTerminals, usePocketDevKeyboard,
                        onPocketDevKeyboard, onNavigate, onSetup = vm::openSetup,
                    )
                    SettingsPage.PROJECTS -> ProjectsPage(
                        state = state, onNavigate = onNavigate, onBack = onSettingsBack,
                        onSelect = { projectId ->
                            vm.selectProject(projectId)
                            issueDraft = null
                            onNavigate("Workspace")
                        },
                        onEdit = { projectId ->
                            issueDraft = null
                            vm.openProjectEditor(projectId)
                        },
                        onNew = {
                            onNavigate("Workspace")
                            vm.openQuickImport()
                        },
                    )
                    SettingsPage.SERVERS -> ServersPage(
                        state = state, onSelect = vm::selectServer, onEdit = vm::openEditor,
                        onCheck = { withLanPermission { vm.testSsh(it) } }, onRemove = vm::removeServer, onCreateKey = { withLanPermission { vm.createKey(it) } },
                        onNavigate = onNavigate, onBack = onSettingsBack,
                    )
                    SettingsPage.GIT -> GitHostingPage(
                        gitHub = {
                            val access by vm.gitHubKeys.state.collectAsState()
                            state.project?.takeIf { it.provider == GitProvider.GitHub && it.githubRepository.isNotBlank() }?.let {
                                ProjectReadinessCard(state, { id -> withLanPermission { vm.checkProjectReadiness(id) } })
                            }
                            GitHubServers(
                                state, access,
                                onCheck = { withLanPermission { vm.gitHubKeys.check(it) } },
                                onCreate = { server, passphrase -> withLanPermission { vm.gitHubKeys.create(server, passphrase) } },
                                onTrust = { withLanPermission { vm.gitHubKeys.trustGitHub(it) } },
                                onUnlock = { vm.openGitKeyUnlock(it.id) },
                                onAddServer = { vm.openEditor(null) },
                            )
                        },
                        saved = state.repositories,
                        hasToken = state.hasForgejoToken,
                        forgejoStatus = state.forgejoStatus,
                        testForgejo = { withLanPermission { vm.testForgejo() } },
                        dismiss = onSettingsBack,
                        save = vm::connectRepositories,
                    )
                    SettingsPage.NIGHTSHIFT -> NightshiftPage(state, nightshift, onNightshiftEnabled, onNightshiftNotify, onNightshiftServer, onNightshiftRefresh, onNightshiftModels, onNightshiftReset, onNightshiftInstall, onNavigate, onSettingsBack)
                    SettingsPage.ABOUT -> AboutPage(state.servers, onNavigate, onSettingsBack)
                }
            } else if (branches != null && branches?.projectId == state.project?.id) BranchesPage(
                branches!!, busy = vm.checkoutBusy(branches!!.projectId), onSwitch = { withLanPermission { vm.switchBranch(it) } },
                onRefresh = vm::openBranches, onBack = vm.branches::close,
            ) else WorkspaceScreen(
                onStartWebPreview = { directory -> state.project?.id?.let { id -> withLanPermission { vm.startWebPreview(id, directory = directory) } } },
                onPreviewUrl = { url -> state.project?.id?.let { id -> withLanPermission { vm.startWebPreview(id, url = url) } } },
                onStopWebPreview = vm::stopWebPreview,
                onPrepare = onPrepare,
                transferState = transferState,
                onWorkspaceDownload = { listing, names ->
                    withLanPermission { transfers.requestWorkspaceDownload(listing, names) }
                },
                onCancelTransfer = transfers::cancelTransfer,
                onRetryTransfer = transfers::retryTransfer,
                onBranches = { withLanPermission { vm.openBranches() } },
                state = state,
                onTestSsh = { withLanPermission { vm.testSsh() } },
                onTestForgejo = vm::testForgejo,
                // With nothing to choose from, the first server is entered right away.
                onConfigure = { if (state.servers.isEmpty()) vm.openEditor(null) else onNavigate(SettingsPage.SERVERS.title) },
                onNavigate = onNavigate,
                tabsWithNews = tabsWithNews,
                onChecks = onChecks,
                onAcceptance = onAcceptance,
                onSelectProject = { tabId ->
                    vm.selectTab(tabId)
                    issueDraft = null
                },
                onOpenTab = vm::openTab,
                onCloseTab = vm::closeTab,
                onRenameTab = vm::renameTab,
                onProjectAction = runProjectAction,
                onGetApk = { withLanPermission { vm.getApk() } },
                onUpdateServer = { withLanPermission { vm.updateServer() } },
                onRestartServer = { if (vm.prepareServerRestart()) runWithLanPermission() },
                onTests = { withLanPermission { vm.openTests() } },
                overview = overview,
                onRefreshStatus = onRefreshStatus,
                onSelectApp = onSelectApp,
                onUseWithoutAndroid = vm::useWithoutAndroid,
                onSetUpScriptApp = { app -> vm.setUpScriptApp(app)?.let(onRefreshStatus) },
                onFixWrapper = vm::fixWrapper,
                onDownloadArtifact = { withLanPermission { vm.downloadLatestApk() } },
                onOpenArtifact = { path -> scope.launch { openApk(context, path) } },
                onCommandChange = vm::setCommand,
                onCommandFavoriteChange = vm::setCommandFavorite,
                onLoadCommandFavorite = vm::loadCommandFavorite,
                onRun = runWithLanPermission,
                onStop = onStop,
                onProjectHome = { if (vm.prepareProjectHome()) runWithLanPermission() },
                onClone = { state.project?.id?.let(vm::offerProjectCreate) },
                onEdit = { vm.openProjectEditor() },
                onPullMain = { if (vm.preparePullMain()) runWithLanPermission() },
                onBranch = { id, branch ->
                    if (branch.next == Suggestion.CHECK_BRANCH) onCheckBranch(id, branch.name)
                    else if (vm.prepareBranch(branch)) runWithLanPermission()
                },
                onCopy = { text -> copyText(context, text) },
                onUnlockGitKey = { vm.openGitKeyUnlock() },
                onRefreshGitKey = vm::refreshGitKeyStatus,
                onIssueDraft = {
                    val project = state.project
                    val exitCode = state.command.exitCode
                    if (project != null && exitCode != null && exitCode != 0) {
                        issueDraft = DiagnosticDraftBuilder.build(project, state.command)
                    }
                },
            )
        }

        state.testChoice?.let { choice ->
            state.projects.firstOrNull { it.id == choice.projectId && it.id == state.project?.id }?.let { project ->
                TestChoiceDialog(
                    choice, state.selectedTests(project), canRun = !state.command.running && !state.artifact.downloading,
                    onToggle = vm::toggleTest, onRun = { withLanPermission { vm.runTests() } }, onDismiss = vm::closeTests,
                )
            }
        }

        if (state.pendingApkChoices.isNotEmpty() && state.pendingApkTabId == state.activeTabId) {
            AlertDialog(
                onDismissRequest = vm::dismissApkChoices,
                title = { Text("Choose APK") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Several APKs were found. Choose the one to download. You can change to another app in the project.")
                        val modules = state.pendingApkChoices.map(ApkApps::module).distinct()
                        state.pendingApkChoices.forEach { path ->
                            TextButton(
                                onClick = { vm.chooseApk(path) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    if (modules.size > 1) Text(ApkApps.name(ApkApps.module(path), state.project?.name.orEmpty()))
                                    Text(path, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = vm::dismissApkChoices) { Text("Cancel") }
                },
            )
        }

        if (state.quickImportOpen) {
            val access by vm.gitHubKeys.state.collectAsState()
            AddProjectDialog(
                state = state, access = access,
                onAdd = vm::importRepository,
                onAdvanced = { provider ->
                    vm.closeQuickImport()
                    if (state.setupOpen) vm.closeSetup()
                    vm.openNewProjectEditor(provider)
                },
                onDismiss = vm::closeQuickImport,
                onCheck = { withLanPermission { vm.gitHubKeys.check(it) } },
                onCreateKey = { server, passphrase -> withLanPermission { vm.gitHubKeys.create(server, passphrase) } },
                onTrust = { withLanPermission { vm.gitHubKeys.trustGitHub(it) } },
                onUnlock = { vm.openGitKeyUnlock(it.id) },
            )
        }

        state.pendingProjectCreate?.let { request ->
            val project = state.projects.firstOrNull { it.id == request.projectId }
            if (project != null) {
                ProjectCreateDialog(
                    project = project,
                    continues = request.command.isNotEmpty(),
                    gitKeyStatus = state.connection(project.serverId).gitKeyStatus,
                    onDismiss = vm::dismissProjectCreate,
                    onCreate = vm::createPendingProject,
                )
            }
        }

        if (state.gitKeyUnlockOpen) {
            GitKeyUnlockDialog(
                onDismiss = vm::closeGitKeyUnlock,
                onUnlock = vm::unlockGitKey,
            )
        }

        issueDraft?.let { draft ->
            val project = state.project ?: return@let
            val destination = runCatching {
                state.repositories.endpoint(project.provider).web(project.githubRepository)
            }
            IssueDraftDialog(
                draft = draft,
                destination = destination,
                provider = project.provider,
                onDismiss = { issueDraft = null },
                onOpen = { title, body ->
                    scope.launch {
                        if (openRepository(context, state.repositories, project, title to body)) issueDraft = null
                    }
                },
            )
        }

        if (state.editorOpen && state.editorPendingFingerprint != null) {
            SshFingerprintDialog(
                fingerprint = requireNotNull(state.editorPendingFingerprint),
                server = "${state.editor.host}:${state.editor.port}",
                onTrust = vm::trustEditorFingerprint,
                onCancel = vm::rejectEditorFingerprint,
            )
        } else state.pendingHostKeyFingerprint?.let { fingerprint ->
            SshFingerprintDialog(
                fingerprint = fingerprint,
                server = state.pendingHostKeyServer?.description,
                onTrust = vm::trustPendingHostKey,
                onCancel = vm::rejectPendingHostKey,
            )
        }
    }
}

/** Shows the fingerprints of all host keys, in every shell. */
internal const val FINGERPRINT_COMMAND = "sh -c 'for f in /etc/ssh/ssh_host_*.pub; do ssh-keygen -lf \$f; done'"

@Composable
internal fun SshFingerprintDialog(fingerprint: String, server: String?, onTrust: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Trust this server?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Compare this fingerprint with the one on your server before signing in.")
                server?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                SelectionContainer { Text(fingerprint, style = MaterialTheme.typography.bodySmall) }
                val context = LocalContext.current
                Text("On your server, run:", style = MaterialTheme.typography.bodySmall)
                SelectionContainer { Text(FINGERPRINT_COMMAND, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                QuietButton(onClick = { copyText(context, FINGERPRINT_COMMAND) }) { Text("Copy command") }
            }
        },
        confirmButton = { TextButton(onClick = onTrust) { Text("Trust and connect") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun ProjectCreateDialog(
    project: ProjectConfig,
    continues: Boolean,
    gitKeyStatus: GitKeyStatus,
    onDismiss: () -> Unit,
    onCreate: () -> Unit,
) {
    val willClone = project.githubRepository.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create project on server?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("PocketDev could not find the configured project folder:")
                Text(project.remotePath, style = MaterialTheme.typography.bodySmall)
                if (willClone) {
                    Text("Create it by cloning ${project.githubRepository} from ${project.provider}. The Git SSH key will be unlocked first if needed.")
                    if (gitKeyStatus != GitKeyStatus.READY) {
                        Text("Git key is not ready yet; Create will ask for its passphrase.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Text("No Git repository is configured, so PocketDev will create an empty directory.")
                }
                if (continues) Text("The original command will continue automatically after creation succeeds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onCreate) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun GitKeyUnlockDialog(
    onDismiss: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = StaysOpen,
        title = { Text("Unlock Git key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter the passphrase for the Git SSH key on the development server. PocketDev sends it only to ssh-add and does not store it.")
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Passphrase") },
                    visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { revealed = !revealed }) {
                            Icon(
                                painter = painterResource(if (revealed) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                                contentDescription = if (revealed) "Hide passphrase" else "Show passphrase",
                            )
                        }
                    },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val value = passphrase
                    passphrase = ""
                    revealed = false
                    onUnlock(value)
                },
                enabled = passphrase.isNotBlank(),
            ) { Text("Unlock") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun IssueDraftDialog(
    draft: DiagnosticIssueDraft,
    destination: Result<String>,
    provider: GitProvider,
    onDismiss: () -> Unit,
    onOpen: (String, String) -> Unit,
) {
    var title by remember(draft) { mutableStateOf(draft.title) }
    var body by remember(draft) { mutableStateOf(draft.body) }
    val repositoryValid = destination.isSuccess

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = StaysOpen,
        title = { Text("$provider issue draft") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(destination.getOrElse { it.message ?: "Check repository settings." }, style = MaterialTheme.typography.bodySmall, color = if (repositoryValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                if (destination.getOrNull()?.startsWith("http://") == true) {
                    Text("HTTP sends this draft unencrypted.", color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Body") }, modifier = Modifier.fillMaxWidth(), minLines = 12)
                Text("Review before opening $provider. The browser receives the draft in the URL. PocketDev does not submit it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onOpen(title.trim(), body) }, enabled = repositoryValid && title.isNotBlank() && body.isNotBlank()) { Text("Open in $provider") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("PocketDev", text))
}

/** Hashing and copying a large APK takes seconds, so only the short status messages run on the main thread. */
internal suspend fun openApk(context: Context, path: String) {
    val problem = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            require(file.isFile) { "Downloaded APK is no longer available." }
            val verified = File(path + SshArtifactRetriever.VERIFIED_SUFFIX).takeIf(File::isFile)?.readText()?.trim()
            require(verified != null && verified.matches(Regex("^[0-9a-f]{64}$"))) {
                "APK is not verified. Tap Get APK again before installing."
            }
            require(SshArtifactRetriever.localSha256(file) == verified) {
                "APK verification failed: file changed after download."
            }
            ApkInstaller.install(context, file)
        }.exceptionOrNull()
    }
    if (problem != null) Toast.makeText(context, "Could not install: ${problem.message}", Toast.LENGTH_LONG).show()
}
