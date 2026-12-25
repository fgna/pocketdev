package de.fgna.pocketdev

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import de.fgna.pocketdev.nightshift.AgentModels
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.overview.OverviewStatus
import de.fgna.pocketdev.overview.Suggestion
import de.fgna.pocketdev.project.ApkApps
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import de.fgna.pocketdev.workflow.StageStatus
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.RepositorySettings
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.artifact.ApkInstaller
import de.fgna.pocketdev.artifact.ArtifactDownloadHistory
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import de.fgna.pocketdev.diagnostics.DiagnosticDraftBuilder
import de.fgna.pocketdev.diagnostics.DiagnosticIssueDraft
import de.fgna.pocketdev.project.ActionProfileTemplates
import de.fgna.pocketdev.project.ActionDefinition
import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.WorkspaceTabSelection
import de.fgna.pocketdev.project.WorkspaceTabs
import de.fgna.pocketdev.overview.ProjectOverview
import de.fgna.pocketdev.overview.ProjectStatus
import de.fgna.pocketdev.ui.PocketDevCompactMeta
import de.fgna.pocketdev.ui.PocketDevContextStrip
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevIndicatorState
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.PocketDevTheme
import java.io.File
import kotlinx.coroutines.delay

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
    onNightshiftServer: (String) -> Unit = {},
    onNightshiftRefresh: () -> Unit = {},
    onNightshiftModels: (AgentModels) -> Unit = {},
    onNightshiftUpdate: () -> Unit = {},
    tabsWithNews: List<String> = emptyList(),
    onSettingsBack: () -> Unit = {},
    onChecks: (projectId: String) -> Unit = {},
    onAcceptance: (projectId: String) -> Unit = {},
    overview: List<ProjectOverview> = emptyList(),
    onRefreshStatus: (projectId: String) -> Unit = {},
    onSelectApp: (projectId: String, path: String) -> Unit = { _, _ -> },
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    var issueDraft by remember(state.project?.id, state.project?.provider, state.project?.githubRepository, state.repositories) { mutableStateOf<DiagnosticIssueDraft?>(null) }
    val tunnelState by LocalPortForwardRuntime.state.collectAsState()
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
                onFinish = vm::closeSetup,
            ) else if (state.editorOpen) ServerEditorPage(
                state = state, onChange = vm::updateEditor, onDismiss = vm::closeEditor,
                onTest = { withLanPermission { vm.testEditor() } },
                onSave = {
                    withLanPermission {
                        if (vm.saveEditor()) onNavigate(SettingsPage.SERVERS.title)
                    }
                },
            ) else if (state.projectEditorOpen) ProjectEditorPage(
                state = state.projectEditor,
                servers = state.servers,
                repositories = state.repositories,
                editingExisting = state.projectEditorId != null,
                profiles = state.actionProfiles,
                profileUseCount = state.projects.count { it.actionProfileId == state.projectEditor.actionProfileId },
                onSelectProfile = vm::selectActionProfile,
                onSaveProfile = vm::saveActionProfile,
                onChange = vm::updateProjectEditor,
                onDismiss = vm::closeProjectEditor,
                onSave = vm::saveProjectEditor,
                onDelete = vm::deleteEditedProject,
            ) else if (settingsPage != null) {
                if (settingsPage == SettingsPage.MENU) BackHandler { onNavigate("Workspace") }
                when (settingsPage) {
                    SettingsPage.MENU -> SettingsMenu(
                        state, tunnelState, nightshift, openTerminals, usePocketDevKeyboard,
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
                        onCheck = { withLanPermission { vm.testSsh(it) } }, onRemove = vm::removeServer,
                        onNavigate = onNavigate, onBack = onSettingsBack,
                    )
                    SettingsPage.GIT -> GitHostingPage(
                        saved = state.repositories,
                        hasToken = state.hasForgejoToken,
                        forgejoStatus = state.forgejoStatus,
                        testForgejo = { withLanPermission { vm.testForgejo() } },
                        dismiss = onSettingsBack,
                        save = vm::connectRepositories,
                    )
                    SettingsPage.NIGHTSHIFT -> NightshiftPage(state, nightshift, onNightshiftEnabled, onNightshiftServer, onNightshiftRefresh, onNightshiftModels, onNightshiftUpdate, onNavigate, onSettingsBack)
                    SettingsPage.ABOUT -> AboutPage(onNavigate, onSettingsBack)
                    SettingsPage.TUNNEL -> LocalPortForwardPage(state.profile, state.servers, state.hasStoredSecret, tunnelState, onNavigate, onSettingsBack)
                }
            } else PocketDevHome(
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
                onTests = { withLanPermission { vm.openTests() } },
                overview = overview,
                onRefreshStatus = onRefreshStatus,
                onSelectApp = onSelectApp,
                onUseWithoutAndroid = vm::useWithoutAndroid,
                onDownloadArtifact = { withLanPermission { vm.downloadLatestApk() } },
                onOpenArtifact = { path -> scope.launch { openApk(context, path) } },
                onCommandChange = vm::setCommand,
                onCommandFavoriteChange = vm::setCommandFavorite,
                onLoadCommandFavorite = vm::loadCommandFavorite,
                onRun = runWithLanPermission,
                onProjectHome = { if (vm.prepareProjectHome()) runWithLanPermission() },
                onPullMain = { if (vm.preparePullMain()) runWithLanPermission() },
                onCopy = { text -> copyText(context, text) },
                onUnlockGitKey = vm::openGitKeyUnlock,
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
            var provider by rememberSaveable { mutableStateOf(state.repositories.defaultProvider) }
            var repositoryInput by remember { mutableStateOf("") }
            var serverId by rememberSaveable { mutableStateOf(state.profile?.id) }
            AlertDialog(
                onDismissRequest = vm::closeQuickImport,
                title = { Text("Add from $provider") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ServerPicker(state.servers, serverId, !state.quickImportBusy) { serverId = it }
                        ProviderPicker(state.repositories, provider, !state.quickImportBusy) { provider = it }
                        OutlinedTextField(
                            value = repositoryInput,
                            onValueChange = { repositoryInput = it },
                            label = { Text("$provider repository") },
                            placeholder = { Text("fgna/ae") },
                            singleLine = true,
                            enabled = !state.quickImportBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Checks ~/Projects on ${state.servers.firstOrNull { it.id == serverId }?.label ?: "the SSH server"}. Reuses a matching checkout or clones a missing one.", style = MaterialTheme.typography.bodySmall)
                        state.quickImportError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (state.quickImportBusy) Text("Checking server…")
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { vm.importRepository(repositoryInput, provider, serverId) },
                        enabled = repositoryInput.isNotBlank() && !state.quickImportBusy,
                    ) { Text("Add project") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            vm.closeQuickImport()
                            vm.openNewProjectEditor(provider)
                        }, enabled = !state.quickImportBusy) { Text("Advanced") }
                        TextButton(onClick = vm::closeQuickImport, enabled = !state.quickImportBusy) { Text("Cancel") }
                    }
                },
            )
        }

        state.pendingProjectCreate?.let { request ->
            val project = state.projects.firstOrNull { it.id == request.projectId }
            if (project != null) {
                ProjectCreateDialog(
                    project = project,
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

@Composable
private fun SshFingerprintDialog(fingerprint: String, server: String?, onTrust: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Trust this server?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Compare this fingerprint with the one on your server before signing in.")
                server?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                SelectionContainer { Text(fingerprint, style = MaterialTheme.typography.bodySmall) }
                Text("On your server, run: for f in /etc/ssh/ssh_host_*.pub; do ssh-keygen -lf \$f; done", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onTrust) { Text("Trust and connect") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun PocketDevHome(
    state: PocketDevState,
    onTestSsh: () -> Unit,
    onTestForgejo: () -> Unit,
    onConfigure: () -> Unit,
    onNavigate: (String) -> Unit,
    tabsWithNews: List<String>,
    onChecks: (projectId: String) -> Unit,
    onAcceptance: (projectId: String) -> Unit,
    onSelectProject: (String) -> Unit,
    onOpenTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onRenameTab: (String, String) -> Unit,
    onProjectAction: (String) -> Unit,
    onGetApk: () -> Unit,
    onUpdateServer: () -> Unit,
    onTests: () -> Unit,
    overview: List<ProjectOverview>,
    onRefreshStatus: (projectId: String) -> Unit,
    onSelectApp: (projectId: String, path: String) -> Unit,
    onUseWithoutAndroid: () -> Unit,
    onDownloadArtifact: () -> Unit,
    onOpenArtifact: (String) -> Unit,
    onCommandChange: (String) -> Unit,
    onCommandFavoriteChange: (String, String, Boolean) -> Unit,
    onLoadCommandFavorite: (String, String) -> Unit,
    onRun: () -> Unit,
    onProjectHome: () -> Unit,
    onPullMain: () -> Unit,
    onCopy: (String) -> Unit,
    onUnlockGitKey: () -> Unit,
    onRefreshGitKey: () -> Unit,
    onIssueDraft: () -> Unit,
) {
    val profile = state.profile
    val project = state.project
    val execution = state.command
    val artifact = state.artifact
    val busy = execution.running || artifact.downloading
    var renamingTabId by remember { mutableStateOf<String?>(null) }
    var tabName by remember { mutableStateOf("") }

    if (renamingTabId != null) {
        AlertDialog(
            onDismissRequest = { renamingTabId = null },
            title = { Text("Rename tab") },
            text = {
                OutlinedTextField(
                    value = tabName,
                    onValueChange = { tabName = it.take(60) },
                    label = { Text("Tab name") },
                    supportingText = { Text("Leave empty to use the project name.") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    renamingTabId?.let { onRenameTab(it, tabName) }
                    renamingTabId = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renamingTabId = null }) { Text("Cancel") } },
        )
    }

    val headerState = when {
        artifact.problem != null || execution.connectionError != null || (execution.exitCode != null && execution.exitCode != 0) -> PocketDevIndicatorState.Warning
        state.sshStatus.state == CheckState.FAILED -> PocketDevIndicatorState.Warning
        busy || state.sshStatus.state == CheckState.CHECKING -> PocketDevIndicatorState.Active
        else -> PocketDevIndicatorState.Neutral
    }
    val headerLabel = when {
        artifact.downloading -> "Downloading APK"
        execution.running && state.workflow?.running == true -> if (state.workflow?.testsOnly == true) "Running tests" else "Getting APK"
        execution.running -> "Running command"
        execution.connectionError != null -> "Connection error"
        execution.exitCode != null && execution.exitCode != 0 -> "Exit ${execution.exitCode}"
        state.sshStatus.state == CheckState.FAILED -> "SSH not connected"
        state.sshStatus.state == CheckState.CHECKING -> "Checking SSH"
        execution.exitCode == 0 -> "Last command passed"
        profile == null -> "SSH setup required"
        !state.hasStoredSecret -> "SSH credentials required"
        project == null -> "Server only"
        else -> "Ready"
    }

    val tabTitle = WorkspaceTabs.labels(state.tabSelection.tabs, state.projects).firstOrNull { it.tabId == state.activeTabId }?.title ?: "PocketDev"

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(tabTitle, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            PocketDevContextStrip(headerLabel, state = headerState)
                        }
                    }
                    PocketDevTabs("Workspace", onNavigate)
                }
            }
        },
        bottomBar = {
            BottomProjectTabs(
                projects = state.projects,
                tabs = state.tabSelection,
                sessions = state.sessions,
                onSelect = onSelectProject,
                onOpenTab = onOpenTab,
                news = tabsWithNews,
                onAddProject = { onNavigate(SettingsPage.PROJECTS.title) },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val visibleOutput = remember(execution.outputTail, execution.stdout, execution.stderr, execution.outputTruncated) {
                execution.combinedOutput
            }
            ConnectionAttentionCard(state, onTestSsh, onConfigure, onTestForgejo) { onNavigate(SettingsPage.GIT.title) }
            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        profile == null -> Text("Configure an SSH server to start.", style = MaterialTheme.typography.bodyMedium)
                        project == null -> {
                            PocketDevCompactMeta("Server", profile.description)
                            Text(
                                if (state.projects.isEmpty()) "Git hosting is optional. Add a project later for one-tap actions." else "No project is open. Choose one in the overview.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (state.hasStoredSecret && !state.terminalAvailable && !busy) {
                                Text("Run pwd below to verify the server and enable the terminal.", style = MaterialTheme.typography.bodySmall)
                            }
                            if (state.terminalAvailable) {
                                OutlinedButton(onClick = { onNavigate("Terminal") }) { Text("Open SSH terminal") }
                            }
                            if (state.projects.isEmpty()) OutlinedButton(onClick = { onNavigate(SettingsPage.PROJECTS.title) }, enabled = !busy) { Text("Projects") }
                            else Button(onClick = { onNavigate("Overview") }) { Text("Open a project") }
                        }
                        else -> {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    // The tab title above already names the project unless the tab was renamed.
                                    if (!tabTitle.startsWith(project.name)) Text(project.name, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        listOfNotNull(profile.description, state.currentGitBranch?.let { "branch $it" }).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (project.provider == GitProvider.Forgejo && state.repositories.forgejo == null) {
                                        Text(RepositorySettings.MISSING, color = MaterialTheme.colorScheme.error)
                                    } else if (project.githubRepository.isNotBlank()) {
                                        val context = LocalContext.current
                                        val scope = rememberCoroutineScope()
                                        val url = runCatching { state.repositories.endpoint(project.provider).web(project.githubRepository) }
                                        Text(
                                            if (url.isSuccess) "${project.provider} · ${project.githubRepository}" else "Check repository in Projects",
                                            modifier = Modifier.clickable(enabled = url.isSuccess, role = Role.Button, onClickLabel = "Open in browser") {
                                                scope.launch { openRepository(context, state.repositories, project) }
                                            }.padding(vertical = 8.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (url.isSuccess) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                                state.activeTabId?.let { activeTabId ->
                                    val tabBusy = state.sessions[activeTabId]?.let { it.command.running || it.artifact.downloading } == true
                                    TabMenu(
                                        onChecks = { onChecks(project.id) },
                                        onAcceptance = { onAcceptance(project.id) },
                                        canClose = !tabBusy && state.pendingProjectCreate?.tabId != activeTabId &&
                                            state.pendingHostKeyProjectId != activeTabId,
                                        onRename = {
                                            tabName = state.tabSelection.activeTab?.customTitle.orEmpty()
                                            renamingTabId = activeTabId
                                        },
                                        onClose = { onCloseTab(activeTabId) },
                                    )
                                }
                            }

                            // A ready key needs no attention.
                            if (state.gitKeyStatus != GitKeyStatus.READY) Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    when (state.gitKeyStatus) {
                                        GitKeyStatus.UNKNOWN -> "Git key · unknown"
                                        GitKeyStatus.CHECKING -> "Git key · checking…"
                                        GitKeyStatus.LOCKED -> "Git key · locked"
                                        GitKeyStatus.READY -> "Git key · ready"
                                        GitKeyStatus.ERROR -> "Git key · check failed"
                                    },
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.gitKeyStatus == GitKeyStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                when (state.gitKeyStatus) {
                                    GitKeyStatus.LOCKED -> TextButton(onClick = onUnlockGitKey) { Text("Unlock") }
                                    GitKeyStatus.UNKNOWN, GitKeyStatus.ERROR -> TextButton(onClick = onRefreshGitKey) { Text("Check") }
                                    else -> Unit
                                }
                            }
                            state.gitKeyMessage?.let { message ->
                                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }

                            val status = overview.firstOrNull { it.projectId == project.id }?.showing(project.apkPath)
                            if (status?.apps?.isNotEmpty() == true) Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                status.apps.forEach { (app) ->
                                    val chosen = project.apkPath.isNotBlank() && app.module == ApkApps.module(project.apkPath)
                                    FilterChip(chosen, { if (!chosen) onSelectApp(project.id, app.path.orEmpty()) }, { Text(app.name) }, enabled = !busy)
                                }
                            }
                            status?.let { ProjectStatus(it, compact = state.workflow != null, onRefresh = { onRefreshStatus(project.id) }) }

                            val actionsResult = remember(project, state.actionProfiles) {
                                runCatching { ProjectCommandBuilder.availableActions(project, state.actionProfiles) }
                            }
                            val actions = actionsResult.getOrDefault(emptyList())
                            val actionProfile = state.actionProfiles.firstOrNull { it.id == project.actionProfileId }
                            actionsResult.exceptionOrNull()?.let {
                                Text("Select an available profile in More → Projects → Edit.", color = MaterialTheme.colorScheme.error)
                            }
                            var pendingAction by remember(project.id, project.actionProfileId, project.customActions, project.actionOrder, state.actionProfiles) { mutableStateOf<ActionDefinition?>(null) }
                            val android = actionProfile?.supportsApk == true
                            // Get APK tests and builds by itself, so the single steps move into the menu.
                            val (steps, direct) = actions.partition { android && it.id in setOf("test", "build") }
                            var confirmGetApk by remember(project.id) { mutableStateOf(false) }
                            // Imported projects may have the Android buttons without being an app. An own Build command counts at once.
                            val noAppFound = status?.android == false &&
                                steps.none { it.id == "build" && !GradleWrapper.isDefaultAction("build", it.command.trim()) }
                            val startGetApk = { if (steps.any { it.requiresConfirmation }) confirmGetApk = true else onGetApk() }
                            var downloadInstalled by remember(state.activeTabId, artifact.localPath, artifact.sha256) { mutableStateOf<Boolean?>(null) }
                            val suggestion = when {
                                status == null -> Suggestion.NONE
                                android && !noAppFound && artifact.localPath != null && state.workflow?.ready == true -> status.suggestionAfterGetApk(downloadInstalled)
                                else -> status.suggestion(getApk = android && !noAppFound)
                            }
                            // Once everything is current, how it got there is only shown on request.
                            val settled = android && status?.status == OverviewStatus.CURRENT && state.workflow?.running != true &&
                                state.workflow?.testsOnly != true && state.workflow?.stages?.none { it.status == StageStatus.FAILED || it.status == StageStatus.CANCELLED } != false
                            var details by rememberSaveable(state.activeTabId) { mutableStateOf(false) }
                            val canGetApk = profile.hostKeySha256.isNotBlank() && state.hasStoredSecret
                            if (project.serverUpdate.isNotBlank()) SuggestedButton(
                                suggestion == Suggestion.UPDATE_SERVER, modifier = Modifier.fillMaxWidth(), onClick = onUpdateServer, enabled = canGetApk && !busy,
                            ) { Text("Update server") }
                            if (android) {
                                if (!noAppFound) SuggestedButton(
                                    suggestion == Suggestion.GET_APK || suggestion == Suggestion.INSTALL && artifact.localPath == null,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = startGetApk,
                                    enabled = canGetApk && !busy,
                                ) { Text("Get APK") }
                            }
                            QuietButton(onClick = onTests, enabled = canGetApk && !busy) { Text(testSummary(state.selectedTests(project), android && !noAppFound)) }
                            if (!settled || details) state.workflow?.let { ApkWorkflowView(it) }
                            if (android) {
                                if (state.gradleMissing && project.actionProfileId == ActionProfileTemplates.android.id) {
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onUseWithoutAndroid, enabled = !busy) {
                                        Text("Not an Android app? Remove Get APK")
                                    }
                                }
                                if (!settled || details) artifact.localPath?.let { localPath ->
                                    InstallStatusView(localPath, artifact.sha256) { downloadInstalled = it }
                                    SuggestedButton(suggestion == Suggestion.INSTALL, modifier = Modifier.fillMaxWidth(), onClick = { onOpenArtifact(localPath) }, enabled = !artifact.downloading) { Text("Open APK") }
                                }
                            }
                            if (confirmGetApk) AlertDialog(
                                onDismissRequest = { confirmGetApk = false },
                                title = { Text("Run Get APK?") },
                                text = { Text("${profile.description}\n\n${steps.joinToString("\n") { it.command }}") },
                                confirmButton = { TextButton(enabled = !busy, onClick = { confirmGetApk = false; onGetApk() }) { Text("Run") } },
                                dismissButton = { TextButton(onClick = { confirmGetApk = false }) { Text("Cancel") } },
                            )
                            // Pull main (null) belongs next to Git status. Four buttons look better as two pairs.
                            val buttons = direct.toMutableList<ActionDefinition?>().apply {
                                add(direct.indexOfFirst { it.id == "git-status" } + 1, null)
                            }
                            val rows = if (android) (buttons.chunked(3).let { if (it.last().size == 3) it + listOf(emptyList()) else it })
                                else buttons.chunked(if (buttons.size == 4) 2 else 3)
                            rows.forEach { group ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    group.forEach { action ->
                                        SuggestedButton(
                                            action == null && suggestion == Suggestion.PULL,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                when {
                                                    action == null -> onPullMain()
                                                    action.requiresConfirmation -> pendingAction = action
                                                    else -> onProjectAction(action.id)
                                                }
                                            },
                                            enabled = !busy && (action != null || state.hasStoredSecret),
                                        ) { Text(action?.label ?: "Pull main") }
                                    }
                                    if (android && group === rows.last()) StepsMenu(
                                        modifier = Modifier.weight(1f),
                                        steps = steps,
                                        enabled = !busy,
                                        canDownload = canGetApk,
                                        onGetApk = startGetApk.takeIf { noAppFound },
                                        onStep = { action -> if (action.requiresConfirmation) pendingAction = action else onProjectAction(action.id) },
                                        onDownload = onDownloadArtifact,
                                    )
                                }
                            }
                            pendingAction?.let { action ->
                                AlertDialog(
                                    onDismissRequest = { pendingAction = null },
                                    title = { Text("Run ${action.label}?") },
                                    text = { Text("${profile.username}@${profile.host}\n${state.projects.firstOrNull { it.id == project.id }?.remotePath ?: project.remotePath}\n\n${action.command}") },
                                    confirmButton = {
                                        TextButton(enabled = !busy, onClick = {
                                            pendingAction = null
                                            onProjectAction(action.id)
                                        }) { Text("Run") }
                                    },
                                    dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
                                )
                            }

                            WebPageButton(project.webPage, profile.host)
                            // Only needed to compare or look something up, so it stays closed.
                            artifact.localPath?.let { localPath ->
                                QuietButton(onClick = { details = !details }) { Text(if (details) "Hide APK details" else "APK details") }
                                if (details) SelectionContainer { Text(
                                    "APK: ${artifact.remotePath ?: File(localPath).name}\nSHA-256: ${artifact.sha256 ?: "unknown"}" +
                                        (artifact.sizeBytes?.let { "\nSize: $it bytes" } ?: "") + (if (artifact.error == ArtifactDownloadHistory.UNCHANGED) "\n${artifact.error}" else ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                ) }
                            }
                            artifact.problem?.let { message ->
                                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.currentWorkingDirectory?.let { workingDirectory ->
                        Text(
                            workingDirectory,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (project != null) {
                        FlowRow(modifier = Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
                            CommandFavorites(
                                project = project,
                                canLoad = !busy,
                                onFavoriteChange = onCommandFavoriteChange,
                                onLoad = onLoadCommandFavorite,
                            )
                            val home = state.projects.firstOrNull { it.id == project.id }?.remotePath ?: project.remotePath
                            if (state.currentWorkingDirectory != home) {
                                QuietButton(onClick = onProjectHome, enabled = profile != null && state.hasStoredSecret && !busy) { Text("Project home") }
                            }
                        }
                        execution.favoriteError?.let { message ->
                            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    OutlinedTextField(
                        value = execution.command,
                        onValueChange = onCommandChange,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Command") },
                        trailingIcon = project?.takeIf { execution.command.isNotBlank() }?.let {
                            { FavoriteStar(it, execution.command, onCommandFavoriteChange) }
                        },
                        // Grows with the text instead of reserving empty space.
                        minLines = 2,
                        maxLines = 6,
                        enabled = !busy,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        // A command that just ran is there to be repeated, not to be the next step.
                        SuggestedButton(execution.command.isNotBlank() && execution.command.trim() != execution.executedCommand, modifier = Modifier.weight(1f), onClick = onRun, enabled = profile != null && state.hasStoredSecret && execution.command.isNotBlank() && !busy) { Text(if (execution.running) "Running…" else "Run") }
                        if (execution.command.isNotEmpty()) {
                            OutlinedButton(onClick = { onCopy(execution.command) }) { Text("Copy") }
                            OutlinedButton(onClick = { onCommandChange("") }, enabled = !busy) { Text("Clear") }
                        }
                    }
                }
            }

            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            PocketDevSectionLabel("Output")
                            Text(
                                when {
                                    execution.running -> "Running"
                                    execution.connectionError != null -> "Connection error"
                                    execution.exitCode == 0 -> "Completed · exit 0"
                                    execution.exitCode != null -> "Failed · exit ${execution.exitCode}"
                                    else -> "Ready"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    execution.connectionError != null || (execution.exitCode != null && execution.exitCode != 0) -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        if (project != null && execution.exitCode != null && execution.exitCode != 0) TextButton(onClick = onIssueDraft) { Text("Git Issue") }
                        QuietButton(onClick = { onCopy(visibleOutput) }, enabled = visibleOutput.isNotBlank()) { Text("Copy") }
                    }
                    if (execution.codexAction != null) {
                        var now by remember(execution.startedAtMs) { mutableStateOf(System.currentTimeMillis()) }
                        LaunchedEffect(execution.running, execution.startedAtMs) {
                            while (execution.running) {
                                now = System.currentTimeMillis()
                                delay(1000)
                            }
                        }
                        val elapsed = execution.startedAtMs?.let { (now - it).coerceAtLeast(0) / 1000 } ?: 0
                        val idle = execution.lastActivityAtMs?.let { (now - it).coerceAtLeast(0) / 1000 }
                        Text("Codex · ${execution.codexAction} · elapsed ${elapsed}s", style = MaterialTheme.typography.bodySmall)
                        Text(
                            if (idle == null) "No output received yet" else "Last output ${idle}s ago" +
                                if (execution.running && idle > 60) " · quiet, stall unconfirmed" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (execution.codexNeedsInput) Text("Codex requested input or approval. Review on the server.", color = MaterialTheme.colorScheme.error)
                        execution.remoteLogPrefix?.let { prefix ->
                            Text("Server logs: ${prefix}.stdout / .stderr", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { onCopy("${prefix}.stdout\n${prefix}.stderr") }) { Text("Copy log paths") }
                        }
                    }
                    execution.connectionError?.let { message ->
                        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        if (state.sshStatus.vpnHint) {
                            Text("Is your VPN turned on?", style = MaterialTheme.typography.bodySmall)
                            VpnSettingsButton()
                        }
                    }
                    Text(visibleOutput.ifBlank { "No output yet." }, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ProjectCreateDialog(
    project: ProjectConfig,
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
                Text("The original command will continue automatically after creation succeeds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onCreate) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GitKeyUnlockDialog(
    onDismiss: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Unlock Git key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter the passphrase for the Git SSH key on the development server. PocketDev sends it only to ssh-add and does not store it.")
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val value = passphrase
                    passphrase = ""
                    onUnlock(value)
                },
                enabled = passphrase.isNotBlank(),
            ) { Text("Unlock") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun StepsMenu(
    modifier: Modifier,
    steps: List<ActionDefinition>,
    enabled: Boolean,
    canDownload: Boolean,
    /** Set if no app was found and Get APK has no button of its own. */
    onGetApk: (() -> Unit)?,
    onStep: (ActionDefinition) -> Unit,
    onDownload: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { open = true }, enabled = enabled) { Text("Steps") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            steps.forEach { action ->
                DropdownMenuItem(text = { Text(action.label) }, onClick = { open = false; onStep(action) })
            }
            onGetApk?.let { getApk ->
                DropdownMenuItem(text = { Text("Get APK") }, enabled = canDownload, onClick = { open = false; getApk() })
            }
            DropdownMenuItem(text = { Text("Download existing APK") }, enabled = canDownload, onClick = { open = false; onDownload() })
        }
    }
}

@Composable
private fun TabMenu(canClose: Boolean, onChecks: () -> Unit, onAcceptance: () -> Unit, onRename: () -> Unit, onClose: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), contentDescription = "Tab options", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Checks before merge") }, onClick = { open = false; onChecks() })
            DropdownMenuItem(text = { Text("Owner checks") }, onClick = { open = false; onAcceptance() })
            DropdownMenuItem(text = { Text("Rename tab") }, onClick = { open = false; onRename() })
            DropdownMenuItem(text = { Text("Close tab") }, enabled = canClose, onClick = { open = false; onClose() })
        }
    }
}

@Composable
private fun BottomProjectTabs(
    projects: List<ProjectConfig>,
    tabs: WorkspaceTabSelection,
    sessions: Map<String, ProjectSessionState>,
    news: List<String>,
    onSelect: (String) -> Unit,
    onOpenTab: (String) -> Unit,
    onAddProject: () -> Unit,
) {
    val titles = WorkspaceTabs.labels(tabs.tabs, projects)
    Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp, shadowElevation = 6.dp) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                titles.forEach { tab ->
                    val session = sessions[tab.tabId]
                    val running = session?.command?.running == true || session?.artifact?.downloading == true
                    val failed = session?.command?.exitCode?.let { it != 0 } == true ||
                        session?.command?.connectionError != null || session?.artifact?.problem != null
                    val label = buildString {
                        if (running) append("● ") else if (failed) append("! ")
                        append(tab.title)
                    }
                    if (tab.tabId == tabs.activeTabId) {
                        FilledTonalButton(onClick = { onSelect(tab.tabId) }) { Text(label) }
                    } else {
                        val new = tab.tabId in news
                        OutlinedButton(modifier = if (new) Modifier.semantics { stateDescription = "New result" } else Modifier, onClick = { onSelect(tab.tabId) }) {
                            Text(label, fontWeight = if (new) FontWeight.Bold else null, color = if (new) MaterialTheme.colorScheme.onSurface else Color.Unspecified)
                        }
                    }
                 }
                val currentProjectId = tabs.activeTab?.projectId
                if (currentProjectId != null) {
                    OutlinedButton(onClick = { onOpenTab(currentProjectId) }) { Text("+ Tab") }
                }
                if (projects.isEmpty()) TextButton(onClick = onAddProject) { Text("Add project") }
                else QuietButton(onClick = onAddProject) { Text("Projects") }
            }
        }
    }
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
private suspend fun openApk(context: Context, path: String) {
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
