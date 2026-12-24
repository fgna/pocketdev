package de.fgna.pocketdev

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.RepositorySettings
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.artifact.ApkInstaller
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
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.LocalPortForwardState
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.ui.PocketDevCompactMeta
import de.fgna.pocketdev.ui.PocketDevContextStrip
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevIndicatorState
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.PocketDevTheme
import java.io.File
import kotlinx.coroutines.delay

@Composable
fun PocketDevApp(
    vm: PocketDevViewModel = viewModel(),
    onFiles: (() -> Unit)? = null,
    onTerminal: (() -> Unit)? = null,
    onOverview: (() -> Unit)? = null,
    onLocalModels: (() -> Unit)? = null,
    onStartAgent: (AgentLaunch) -> Unit = {},
    projectsWithoutApp: Set<String> = emptySet(),
    navigationRequest: String? = null,
    onNavigationHandled: () -> Unit = {},
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var issueDraft by remember(state.project?.id, state.project?.provider, state.project?.githubRepository, state.repositories) { mutableStateOf<DiagnosticIssueDraft?>(null) }
    var projectSwitcherOpen by remember { mutableStateOf(false) }
    var agentsOpen by rememberSaveable { mutableStateOf(false) }
    var tunnelOpen by rememberSaveable { mutableStateOf(false) }
    val tunnelState by LocalPortForwardRuntime.state.collectAsState()
    LaunchedEffect(navigationRequest) {
        when (navigationRequest) {
            "Servers" -> vm.openServers()
            "Agents" -> agentsOpen = true
            "Settings" -> settingsOpen = true
            "Projects" -> projectSwitcherOpen = true
            else -> Unit
        }
        if (navigationRequest != null) onNavigationHandled()
    }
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
            ) else PocketDevHome(
                state = state,
                onTestSsh = { withLanPermission { vm.testSsh() } },
                onTestForgejo = vm::testForgejo,
                onConfigure = vm::openServers,
                onSettings = { settingsOpen = true },
                onTunnel = { tunnelOpen = true },
                onAgents = { agentsOpen = true },
                onStartAgent = { launch -> withLanPermission { onStartAgent(launch) } },
                tunnelState = tunnelState,
                onProjects = { projectSwitcherOpen = true },
                onFiles = onFiles,
                onTerminal = onTerminal,
                onOverview = onOverview,
                onLocalModels = onLocalModels,
                onSelectProject = { tabId ->
                    vm.selectTab(tabId)
                    issueDraft = null
                },
                onOpenTab = vm::openTab,
                onCloseTab = vm::closeTab,
                onRenameTab = vm::renameTab,
                onProjectAction = runProjectAction,
                onGetApk = { withLanPermission { vm.getApk() } },
                projectsWithoutApp = projectsWithoutApp,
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

        if (agentsOpen) {
            AgentsDialog(
                state = state,
                onStart = { launch -> agentsOpen = false; withLanPermission { onStartAgent(launch) } },
                onSelect = vm::selectAgent, onTest = { withLanPermission { vm.testAgent(it) } },
                onSave = vm::saveAgent, onRemove = vm::removeAgent, onDismiss = { agentsOpen = false },
            )
        }

        if (tunnelOpen) {
            LocalPortForwardDialog(state.profile, state.servers, state.hasStoredSecret, tunnelState) { tunnelOpen = false }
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
                        Text("Multiple APKs were found. Select the one to download and remember for this project.")
                        state.pendingApkChoices.forEach { path ->
                            TextButton(
                                onClick = { vm.chooseApk(path) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(path) }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = vm::dismissApkChoices) { Text("Cancel") }
                },
            )
        }

        if (state.serversOpen && !state.editorOpen) {
            ServersDialog(
                state = state, onSelect = vm::selectServer, onEdit = vm::openEditor,
                onCheck = { withLanPermission { vm.testSsh(it) } }, onRemove = vm::removeServer, onDismiss = vm::closeServers,
            )
        }

        if (state.editorOpen) {
            ProfileDialog(state.editor, state.keepsStoredSecret, vm::updateEditor, vm::closeEditor) { withLanPermission { vm.saveEditor() } }
        }

        if (projectSwitcherOpen) {
            ProjectSwitcherDialog(
                projects = state.projects,
                servers = state.servers,
                activeProjectId = state.project?.id,
                onSelect = { projectId ->
                    vm.selectProject(projectId)
                    issueDraft = null
                    projectSwitcherOpen = false
                },
                onNew = {
                    projectSwitcherOpen = false
                    vm.openQuickImport()
                },
                onEdit = {
                    projectSwitcherOpen = false
                    vm.openProjectEditor()
                },
                onDismiss = { projectSwitcherOpen = false },
            )
        }

        if (settingsOpen) {
            RepositorySettingsDialog(
                saved = state.repositories,
                hasToken = state.hasForgejoToken,
                dismiss = { settingsOpen = false },
                sshStatus = state.sshStatus,
                forgejoStatus = state.forgejoStatus,
                testSsh = { withLanPermission { vm.testSsh() } },
                testForgejo = { withLanPermission { vm.testForgejo() } },
                openSetup = {
                    settingsOpen = false
                    vm.openSetup()
                },
                save = vm::connectRepositories,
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

        if (state.projectEditorOpen) {
            ProjectDialog(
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
                onDelete = vm::deleteCurrentProject,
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

        state.pendingHostKeyFingerprint?.let { fingerprint ->
            AlertDialog(
                onDismissRequest = vm::rejectPendingHostKey,
                title = { Text("Trust this server?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("This is the first connection to this SSH server. PocketDev has not sent your password yet.")
                        state.pendingHostKeyServer?.let { Text(it.description, style = MaterialTheme.typography.titleMedium) }
                        Text("Server fingerprint:")
                        SelectionContainer { Text(fingerprint, style = MaterialTheme.typography.bodySmall) }
                        Text("Compare it on the server with: for f in /etc/ssh/ssh_host_*.pub; do ssh-keygen -lf \$f; done", style = MaterialTheme.typography.bodySmall)
                        Text("Only trust it if this is the server you intended to connect to. PocketDev will remember this fingerprint and reject future changes.")
                    }
                },
                confirmButton = { TextButton(onClick = vm::trustPendingHostKey) { Text("Trust and connect") } },
                dismissButton = { TextButton(onClick = vm::rejectPendingHostKey) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun PocketDevHome(
    state: PocketDevState,
    onTestSsh: () -> Unit,
    onTestForgejo: () -> Unit,
    onConfigure: () -> Unit,
    onSettings: () -> Unit,
    onTunnel: () -> Unit,
    onAgents: () -> Unit,
    onStartAgent: (AgentLaunch) -> Unit,
    tunnelState: LocalPortForwardState,
    onProjects: () -> Unit,
    onFiles: (() -> Unit)?,
    onTerminal: (() -> Unit)?,
    onOverview: (() -> Unit)?,
    onLocalModels: (() -> Unit)?,
    onSelectProject: (String) -> Unit,
    onOpenTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onRenameTab: (String, String) -> Unit,
    onProjectAction: (String) -> Unit,
    onGetApk: () -> Unit,
    projectsWithoutApp: Set<String>,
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
    var navigationMenuOpen by remember { mutableStateOf(false) }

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
        artifact.error != null || execution.connectionError != null || (execution.exitCode != null && execution.exitCode != 0) -> PocketDevIndicatorState.Warning
        state.sshStatus.state == CheckState.FAILED -> PocketDevIndicatorState.Warning
        busy || state.sshStatus.state == CheckState.CHECKING -> PocketDevIndicatorState.Neutral
        profile != null && profile.hostKeySha256.isNotBlank() && state.hasStoredSecret -> PocketDevIndicatorState.Positive
        else -> PocketDevIndicatorState.Neutral
    }
    val headerLabel = when {
        artifact.downloading -> "Downloading APK"
        execution.running && state.workflow?.running == true -> "Getting APK"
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
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(tabTitle, style = MaterialTheme.typography.titleLarge)
                            PocketDevContextStrip(headerLabel, state = headerState)
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Box {
                            IconButton(onClick = { navigationMenuOpen = true }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_menu),
                                    contentDescription = "Open navigation menu",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            DropdownMenu(
                                expanded = navigationMenuOpen,
                                onDismissRequest = { navigationMenuOpen = false },
                            ) {
                                if (onOverview != null) DropdownMenuItem(
                                    text = { Text("Overview") },
                                    onClick = { navigationMenuOpen = false; onOverview() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Servers") },
                                    onClick = { navigationMenuOpen = false; onConfigure() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Agents") },
                                    onClick = { navigationMenuOpen = false; onAgents() },
                                )
                                if (onLocalModels != null) DropdownMenuItem(
                                    text = { Text("Local models") },
                                    onClick = { navigationMenuOpen = false; onLocalModels() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Settings") },
                                    onClick = { navigationMenuOpen = false; onSettings() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Projects") },
                                    onClick = { navigationMenuOpen = false; onProjects() },
                                )
                                DropdownMenuItem(
                                    text = { Text("SSH tunnel · " + when (tunnelState) {
                                        is LocalPortForwardState.Starting -> "Starting"
                                        is LocalPortForwardState.Active -> "Active"
                                        is LocalPortForwardState.Failed -> "Failed / stopped"
                                        else -> "Stopped"
                                    }) },
                                    onClick = { navigationMenuOpen = false; onTunnel() },
                                )
                                if (onFiles != null) {
                                    DropdownMenuItem(
                                        text = { Text("Files") },
                                        onClick = { navigationMenuOpen = false; onFiles() },
                                    )
                                }
                                if (onTerminal != null) {
                                    DropdownMenuItem(
                                        text = { Text("Interactive SSH terminal") },
                                        enabled = state.terminalAvailable,
                                        onClick = { navigationMenuOpen = false; onTerminal() },
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
                onAddProject = onProjects,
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
            ConnectionAttentionCard(state, onTestSsh, onConfigure, onTestForgejo, onSettings)
            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        profile == null -> Text("Configure an SSH server to start.", style = MaterialTheme.typography.bodyMedium)
                        project == null -> {
                            PocketDevCompactMeta("Server", profile.description)
                            Text("Git hosting is optional. Add a project later for one-tap actions.", style = MaterialTheme.typography.bodyMedium)
                            if (state.hasStoredSecret && !state.terminalAvailable && !busy) {
                                Text("Run pwd below to verify the server and enable the terminal.", style = MaterialTheme.typography.bodySmall)
                            }
                            if (onTerminal != null && state.terminalAvailable) {
                                OutlinedButton(onClick = onTerminal) { Text("Open SSH terminal") }
                            }
                            state.agents.on(profile.id)?.let { state.agentLaunch(it.id) }?.let { launch ->
                                OutlinedButton(onClick = { onStartAgent(launch) }, enabled = !busy) { Text("Start ${launch.agent.name}") }
                            }
                            OutlinedButton(onClick = onProjects, enabled = !busy) { Text("Projects") }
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
                                            color = if (url.isSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                                state.activeTabId?.let { activeTabId ->
                                    val tabBusy = state.sessions[activeTabId]?.let { it.command.running || it.artifact.downloading } == true
                                    TabMenu(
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

                            val actionsResult = remember(project, state.actionProfiles) {
                                runCatching { ProjectCommandBuilder.availableActions(project, state.actionProfiles) }
                            }
                            val actions = actionsResult.getOrDefault(emptyList())
                            val actionProfile = state.actionProfiles.firstOrNull { it.id == project.actionProfileId }
                            actionsResult.exceptionOrNull()?.let {
                                Text("Select an available profile in Projects → Edit.", color = MaterialTheme.colorScheme.error)
                            }
                            var pendingAction by remember(project.id, project.actionProfileId, project.customActions, project.actionOrder, state.actionProfiles) { mutableStateOf<ActionDefinition?>(null) }
                            val android = actionProfile?.supportsApk == true
                            // Get APK tests and builds by itself, so the single steps move into the menu.
                            val (steps, direct) = actions.partition { android && it.id in setOf("test", "build") }
                            var confirmGetApk by remember(project.id) { mutableStateOf(false) }
                            // Imported projects may have the Android buttons without being an app. An own Build command counts at once.
                            val noAppFound = project.id in projectsWithoutApp &&
                                steps.none { it.id == "build" && !GradleWrapper.isDefaultAction("build", it.command.trim()) }
                            val startGetApk = { if (steps.any { it.requiresConfirmation }) confirmGetApk = true else onGetApk() }
                            val canGetApk = profile.hostKeySha256.isNotBlank() && state.hasStoredSecret
                            if (android) {
                                if (!noAppFound) Button(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = startGetApk,
                                    enabled = canGetApk && !busy,
                                ) { Text("Get APK") }
                                state.workflow?.let { ApkWorkflowView(it) }
                                if (state.gradleMissing && project.actionProfileId == ActionProfileTemplates.android.id) {
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onUseWithoutAndroid, enabled = !busy) {
                                        Text("Not an Android app? Remove Get APK")
                                    }
                                }
                                artifact.localPath?.let { localPath ->
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { onOpenArtifact(localPath) }, enabled = !artifact.downloading) { Text("Open APK") }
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
                                        OutlinedButton(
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
                            state.agents.on(profile.id)?.let { agent ->
                                val launch = state.agentLaunch(agent.id)
                                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = launch != null && !busy, onClick = { launch?.let(onStartAgent) }) {
                                    Text("Start ${agent.name}")
                                }
                            }

                            artifact.localPath?.let { localPath ->
                                Text(
                                    "APK: ${artifact.remotePath ?: File(localPath).name}\nSHA-256: ${artifact.sha256 ?: "unknown"}" +
                                        (artifact.sizeBytes?.let { "\nSize: $it bytes" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            artifact.error?.let { message ->
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (artifact.verified || artifact.localPath != null) MaterialTheme.colorScheme.onSurfaceVariant
                                            else MaterialTheme.colorScheme.error,
                                )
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
                                TextButton(onClick = onProjectHome, enabled = profile != null && state.hasStoredSecret && !busy) { Text("Project home") }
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
                        Button(modifier = Modifier.weight(1f), onClick = onRun, enabled = profile != null && state.hasStoredSecret && execution.command.isNotBlank() && !busy) { Text(if (execution.running) "Running…" else "Run") }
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
                                    execution.exitCode == 0 -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        if (project != null && execution.exitCode != null && execution.exitCode != 0) TextButton(onClick = onIssueDraft) { Text("Git Issue") }
                        TextButton(onClick = { onCopy(visibleOutput) }, enabled = visibleOutput.isNotBlank()) { Text("Copy") }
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
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { open = true }, enabled = enabled) { Text("More") }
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
private fun TabMenu(canClose: Boolean, onRename: () -> Unit, onClose: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), contentDescription = "Tab options", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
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
                        session?.command?.connectionError != null || session?.artifact?.error != null
                    val label = buildString {
                        if (running) append("● ") else if (failed) append("! ")
                        append(tab.title)
                    }
                    if (tab.tabId == tabs.activeTabId) {
                        Button(onClick = { onSelect(tab.tabId) }) { Text(label) }
                    } else {
                        OutlinedButton(onClick = { onSelect(tab.tabId) }) { Text(label) }
                    }
                 }
                val currentProjectId = tabs.activeTab?.projectId
                if (currentProjectId != null) {
                    OutlinedButton(onClick = { onOpenTab(currentProjectId) }) { Text("+ Tab") }
                }
                TextButton(onClick = onAddProject) { Text(if (projects.isEmpty()) "Add project" else "Projects") }
            }
        }
    }
}

@Composable
private fun ProjectSwitcherDialog(
    projects: List<ProjectConfig>,
    servers: List<SshProfile>,
    activeProjectId: String?,
    onSelect: (String) -> Unit,
    onNew: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Projects") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (projects.isEmpty()) Text("No projects configured yet.", style = MaterialTheme.typography.bodyMedium)
                else projects.forEach { project ->
                    val server = servers.takeIf { it.size > 1 }?.firstOrNull { it.id == project.serverId }?.let { " · ${it.label}" }.orEmpty()
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { onSelect(project.id) }) {
                        Text((if (project.id == activeProjectId) "✓ ${project.name}" else project.name) + server)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onNew) { Text("New") } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (activeProjectId != null) TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
private fun IssueDraftDialog(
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

@Composable
private fun ProfileDialog(
    state: ProfileEditorState,
    keepsStoredSecret: Boolean,
    onChange: ((ProfileEditorState) -> ProfileEditorState) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Server") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) { SshProfileFields(state, keepsStoredSecret, onChange) }
        },
        confirmButton = { TextButton(onClick = onSave) { Text("Save") } },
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
