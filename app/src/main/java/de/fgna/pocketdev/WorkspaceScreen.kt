package de.fgna.pocketdev

import de.fgna.pocketdev.preview.WebPreviewControls
import de.fgna.pocketdev.preview.offersWebPreview
import de.fgna.pocketdev.preview.previewOutputUrls
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.artifact.ArtifactDownloadHistory
import de.fgna.pocketdev.overview.OverviewStatus
import de.fgna.pocketdev.overview.ProjectOverview
import de.fgna.pocketdev.overview.ProjectStatus
import de.fgna.pocketdev.overview.MissingFolder
import de.fgna.pocketdev.overview.ResolveBranch
import de.fgna.pocketdev.overview.StatusSteps
import de.fgna.pocketdev.overview.Suggestion
import de.fgna.pocketdev.overview.OwnBranch
import de.fgna.pocketdev.overview.branchLabel
import de.fgna.pocketdev.overview.unclear
import de.fgna.pocketdev.project.ActionDefinition
import de.fgna.pocketdev.project.ActionProfileTemplates
import de.fgna.pocketdev.project.ApkApps
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.ScriptApp
import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.RepositorySettings
import de.fgna.pocketdev.project.WorkspaceTabSelection
import de.fgna.pocketdev.project.WorkspaceTabs
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import de.fgna.pocketdev.workflow.StageStatus
import de.fgna.pocketdev.workflow.ServerUpdateRunner
import de.fgna.pocketdev.workflow.exitMeaning
import java.io.File
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import de.fgna.pocketdev.ui.StaysOpen
import de.fgna.pocketdev.transfer.FileTransferState
import de.fgna.pocketdev.transfer.WorkspaceListing
import de.fgna.pocketdev.transfer.WorkspaceDownloads

/** The output fills the page. What is used often stays at the bottom, the rest is in the menu. */
@Composable
internal fun WorkspaceScreen(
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
    onRestartServer: () -> Unit,
    onTests: () -> Unit,
    overview: List<ProjectOverview>,
    onRefreshStatus: (projectId: String) -> Unit,
    onSelectApp: (projectId: String, path: String) -> Unit,
    onUseWithoutAndroid: () -> Unit,
    onSetUpScriptApp: (ScriptApp) -> Unit,
    onFixWrapper: () -> Unit,
    onDownloadArtifact: () -> Unit,
    onOpenArtifact: (String) -> Unit,
    onCommandChange: (String) -> Unit,
    onCommandFavoriteChange: (String, String, Boolean) -> Unit,
    onLoadCommandFavorite: (String, String) -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onProjectHome: () -> Unit,
    onPullMain: () -> Unit,
    onBranch: (projectId: String, OwnBranch) -> Unit,
    onCopy: (String) -> Unit,
    onUnlockGitKey: () -> Unit,
    onBranches: () -> Unit,
    onRefreshGitKey: () -> Unit,
    onIssueDraft: () -> Unit,
    onPrepare: (String, String) -> Unit = { _, _ -> },
    transferState: FileTransferState = FileTransferState(),
    onWorkspaceDownload: (WorkspaceListing, Set<String>) -> Unit = { _, _ -> },
    onCancelTransfer: () -> Unit = {},
    onRetryTransfer: () -> Unit = {},
    onStartWebPreview: (String) -> Unit = {},
    onPreviewUrl: (String) -> Unit = {},
    onStopWebPreview: () -> Unit = {},
    onClone: () -> Unit = {},
    onEdit: () -> Unit = {},
) {
    val profile = state.profile
    val project = state.project
    val execution = state.command
    val artifact = state.artifact
    val workflow = state.workflow
    val busy = execution.running || artifact.downloading
    var renamingTabId by remember { mutableStateOf<String?>(null) }
    var tabName by remember { mutableStateOf("") }
    var selectedPreviewUrl by remember(project?.id) { mutableStateOf<String?>(null) }
    selectedPreviewUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { selectedPreviewUrl = null },
            title = { Text("Open localhost preview?") },
            text = { Text("Forward this HTTP URL through the project's SSH server:\n\n$url") },
            confirmButton = { TextButton(enabled = !state.webPreview.busy, onClick = {
                selectedPreviewUrl = null
                onPreviewUrl(url)
            }) { Text("Start preview") } },
            dismissButton = { TextButton(onClick = { selectedPreviewUrl = null }) { Text("Cancel") } },
        )
    }

    if (renamingTabId != null) {
        AlertDialog(
            onDismissRequest = { renamingTabId = null },
            properties = StaysOpen,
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

    val status = project?.let { open -> overview.firstOrNull { it.projectId == open.id }?.showing(open.apkPath) }
    val actionsResult = remember(project, state.actionProfiles) {
        runCatching { project?.let { ProjectCommandBuilder.availableActions(it, state.actionProfiles) }.orEmpty() }
    }
    val android = project != null && state.actionProfiles.firstOrNull { it.id == project.actionProfileId }?.supportsApk == true
    // Get APK tests and builds by itself, so the single steps are in the menu.
    val (steps, direct) = actionsResult.getOrDefault(emptyList()).partition { android && it.id in setOf("test", "build") }
    // Imported projects may have the Android buttons without being an app. An own Build command counts at once.
    val noAppFound = status?.android == false &&
        steps.none { it.id == "build" && !GradleWrapper.isDefaultAction("build", it.command.trim()) }
    val recovery = project?.id?.let { state.apkRecoveries[it] }
    val offersApk = android && !noAppFound
    var downloadInstalled by remember(state.activeTabId, artifact.localPath, artifact.sha256) { mutableStateOf<Boolean?>(null) }
    val suggestion = when {
        recovery != null || status == null -> Suggestion.NONE
        offersApk && artifact.localPath != null && workflow?.ready == true -> status.suggestionAfterGetApk(downloadInstalled)
        else -> status.suggestion(getApk = offersApk)
    }
    // Once everything is current, how it got there is only shown on request.
    val settled = recovery == null && android && status?.status == OverviewStatus.CURRENT && workflow?.running != true &&
        workflow?.testsOnly != true && workflow?.stages?.none { it.status == StageStatus.FAILED || it.status == StageStatus.CANCELLED } != false
    var details by rememberSaveable(state.activeTabId) { mutableStateOf(false) }
    val canConnect = profile != null && profile.hostKeySha256.isNotBlank() && state.hasStoredSecret

    var confirmGetApk by remember(project?.id) { mutableStateOf(false) }
    var pendingAction by remember(project?.id, project?.actionProfileId, project?.customActions, project?.actionOrder, state.actionProfiles) { mutableStateOf<ActionDefinition?>(null) }
    val startGetApk = { if (recovery == null && steps.any { it.requiresConfirmation }) confirmGetApk = true else onGetApk() }
    val startAction = { action: ActionDefinition -> if (action.requiresConfirmation) pendingAction = action else onProjectAction(action.id) }
    var confirmRestart by remember(project?.id) { mutableStateOf(false) }
    if (confirmRestart && profile != null && project != null) ConfirmRun(
        "Restart server",
        "${profile.username}@${profile.host}\n${state.projects.firstOrNull { it.id == project.id }?.remotePath ?: project.remotePath}\n\n${ServerUpdateRunner.RESTART_COMMAND}\n\nThe service is away until this has finished.",
        !busy, { confirmRestart = false }, onRestartServer,
    )
    if (confirmGetApk && profile != null) ConfirmRun("Get APK", "${profile.description}\n\n${steps.joinToString("\n") { it.command }}", !busy, { confirmGetApk = false }, onGetApk)
    pendingAction?.let { action ->
        if (profile != null && project != null) ConfirmRun(
            action.label,
            "${profile.username}@${profile.host}\n${state.projects.firstOrNull { it.id == project.id }?.remotePath ?: project.remotePath}\n\n${action.command}",
            !busy, { pendingAction = null },
        ) { onProjectAction(action.id) }
    }

    val failed = artifact.problem != null || execution.connectionError != null || (execution.exitCode != null && execution.exitCode != 0) ||
        state.sshStatus.state == CheckState.FAILED
    val work = workInWords(execution, artifact, workflow)
    val sentence = when {
        work != null -> work
        execution.connectionError != null -> "Connection error"
        execution.exitCode != null && execution.exitCode != 0 -> "Last command failed" + exitMeaning(execution.exitCode)?.let { ": $it" }.orEmpty()
        artifact.problem != null -> "No new APK"
        state.sshStatus.state == CheckState.FAILED -> "SSH not connected"
        profile == null -> "SSH setup required"
        !state.hasStoredSecret -> "SSH credentials required"
        status != null && status.checking && status.checkedAtMs == null -> "Checking…"
        status != null -> (if (status.status == OverviewStatus.CURRENT) "✓ " else "") + status.headline
        state.sshStatus.state == CheckState.CHECKING -> "Checking SSH"
        project == null -> state.sshStatus.label
        else -> "Ready"
    }
    val tabTitle = WorkspaceTabs.labels(state.tabSelection.tabs, state.projects).firstOrNull { it.tabId == state.activeTabId }?.title ?: "PocketDev"
    val visibleOutput = remember(execution.outputTail, execution.stdout, execution.stderr, execution.outputTruncated) { execution.combinedOutput }

    val outputScroll = remember(state.commandSessionId) { androidx.compose.foundation.ScrollState(0) }
    val outputSelection = key(state.commandSessionId) { rememberSelectionState() }
    var followingOutput by remember(state.commandSessionId, execution.startedAtMs) { mutableStateOf(true) }
    // Observe position, not the growing scroll range: appended output must not count as scrolling away.
    LaunchedEffect(outputScroll, execution.startedAtMs) {
        snapshotFlow { outputScroll.value }.drop(1).collect { followingOutput = it >= outputScroll.maxValue }
    }
    val selectingOutput = outputSelection.selectedTexts.isNotEmpty()
    val commandFailed = !execution.running && (execution.connectionError != null || execution.exitCode?.let { it != 0 } == true)
    LaunchedEffect(outputScroll, selectingOutput) {
        if (selectingOutput) followingOutput = false
        else {
            withFrameNanos { }
            if (outputScroll.value >= outputScroll.maxValue) followingOutput = true
        }
    }
    LaunchedEffect(outputScroll, visibleOutput, execution.running, commandFailed, execution.startedAtMs) {
        if (visibleOutput.isBlank() && !commandFailed) return@LaunchedEffect
        // Let this output be measured before using the end of the scroll range.
        withFrameNanos { }
        if (commandFailed || followingOutput && outputSelection.selectedTexts.isEmpty()) outputScroll.scrollTo(outputScroll.maxValue)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            modifier = Modifier.weight(1f).heightIn(min = HEADER_HEIGHT)
                                .then(if (project == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = if (details) "Hide details" else "Show details") { details = !details })
                                .padding(start = 16.dp, end = 8.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(tabTitle, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row {
                                val color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                Text(sentence, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (project != null) Text(if (details) " ▴" else " ▾", modifier = Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        val activeTabId = state.activeTabId
                        if (project != null && activeTabId != null) {
                            val context = LocalContext.current
                            val scope = rememberCoroutineScope()
                            val tabBusy = state.sessions[activeTabId]?.let { it.command.running || it.artifact.downloading } == true
                            WorkspaceMenu { entry, line ->
                                entry(testSummary(state.selectedTests(project), offersApk), canConnect && !busy, onTests)
                                steps.forEach { action -> entry(action.label, !busy) { startAction(action) } }
                                if (android && noAppFound) entry("Get APK", canConnect && !busy, startGetApk)
                                if (android) entry("Download existing APK", canConnect && !busy, onDownloadArtifact)
                                if (status?.steps?.restart == true) entry("Restart server", canConnect && !busy) { confirmRestart = true }
                                line()
                                entry("Checks before merge", true) { onChecks(project.id) }
                                entry("Owner checks", true) { onAcceptance(project.id) }
                                if (project.githubRepository.isNotBlank() && state.repositoryUrl(project).isSuccess) {
                                    entry("Open on ${project.provider}", true) { scope.launch { openRepository(context, state.repositories, project) } }
                                }
                                line()
                                if (execution.command.isNotBlank()) entry("Copy command", true) { onCopy(execution.command) }
                                entry("Rename tab", true) {
                                    tabName = state.tabSelection.activeTab?.customTitle.orEmpty()
                                    renamingTabId = activeTabId
                                }
                                entry("Close tab", !tabBusy && state.pendingProjectCreate?.tabId != activeTabId && state.pendingHostKeyProjectId != activeTabId) { onCloseTab(activeTabId) }
                            }
                        }
                    }
                    PocketDevTabs("Workspace", onNavigate)
                }
            }
        },
        bottomBar = {
            Column {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                            execution.favoriteError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                            if (project != null) Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (recovery != null) SuggestedButton(true, onClick = onGetApk, enabled = !busy && (recovery.problem != null || canConnect)) { Text(recovery.action) }
                                    if (recovery == null) {
                                        val missing = status?.folderMissing == true
                                        if (status != null && missing && !status.checking) MissingFolder(status, onClone, onEdit, canConnect && !busy)
                                        if (status != null) ResolveBranch(status, onPrepare, canConnect && !busy)
                                        if (!missing && (project.serverUpdate.isNotBlank() || status?.steps?.server != null)) SuggestedButton(suggestion == Suggestion.UPDATE_SERVER, onClick = onUpdateServer, enabled = canConnect && !busy) { Text("Update server") }
                                        if (android && (!settled || details)) artifact.localPath?.let { path ->
                                            SuggestedButton(suggestion == Suggestion.INSTALL, onClick = { onOpenArtifact(path) }, enabled = !artifact.downloading) { Text("Open APK") }
                                        }
                                        if (offersApk && !missing) SuggestedButton(
                                            suggestion == Suggestion.GET_APK || suggestion == Suggestion.INSTALL && artifact.localPath == null,
                                            onClick = startGetApk, enabled = canConnect && !busy,
                                        ) { Text("Get APK") }
                                        status?.steps?.branch?.takeIf { it.next == suggestion && it.next != Suggestion.PULL }?.let { branch ->
                                            SuggestedButton(true, onClick = { onBranch(project.id, branch) }, enabled = canConnect && !busy) { Text(branch.next.branchLabel) }
                                        }
                                        if (!missing) SuggestedButton(suggestion == Suggestion.PULL, onClick = onPullMain, enabled = !busy && state.hasStoredSecret) { Text("Pull main") }
                                        direct.forEach { action -> SuggestedButton(false, onClick = { startAction(action) }, enabled = !busy) { Text(action.label) } }
                                        if (profile != null) WebPageButton(project.webPage, profile.host)
                                        CommandFavorites(project, canLoad = !busy, onFavoriteChange = onCommandFavoriteChange, onLoad = onLoadCommandFavorite)
                                    }
                                }
                                if (execution.command.isNotBlank()) FavoriteStar(project, execution.command, onCommandFavoriteChange)
                            }
                            val home = project?.let { open -> state.projects.firstOrNull { it.id == open.id }?.remotePath ?: open.remotePath }
                            val elsewhere = project != null && state.currentWorkingDirectory != home
                            // The empty field names the folder. It is only repeated if commands run somewhere else.
                            if (elsewhere) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(state.currentWorkingDirectory.orEmpty(), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                QuietButton(onClick = onProjectHome, enabled = profile != null && state.hasStoredSecret && !busy) { Text("Project home") }
                            }
                            Row(modifier = Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = execution.command,
                                    onValueChange = onCommandChange,
                                    modifier = Modifier.weight(1f),
                                    placeholder = {
                                        Text(
                                            state.currentWorkingDirectory?.takeUnless { elsewhere || project == null && execution.executedCommand == null }?.let { "Command in $it" } ?: "Command",
                                            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                                        )
                                    },
                                    trailingIcon = if (execution.command.isEmpty() || busy) null else {
                                        { IconButton(onClick = { onCommandChange("") }) { Icon(painterResource(R.drawable.ic_clear), contentDescription = "Clear command", tint = MaterialTheme.colorScheme.onSurfaceVariant) } }
                                    },
                                    // Grows with the text instead of reserving empty space.
                                    maxLines = 6,
                                    enabled = !busy,
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                                )
                                if (execution.running) Button(onClick = onStop) { Text("Stop · Ctrl-C") }
                                // A command that just ran is there to be repeated, not to be the next step.
                                else SuggestedButton(
                                    recovery == null && execution.command.isNotBlank() && execution.command.trim() != execution.executedCommand,
                                    onClick = onRun, enabled = recovery == null && profile != null && state.hasStoredSecret && execution.command.isNotBlank() && !busy,
                                ) { Text("Run") }
                            }
                        }
                    }
                }
                if (state.tabSelection.tabs.isEmpty()) Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) { Spacer(Modifier.navigationBarsPadding()) }
                else BottomProjectTabs(
                    projects = state.projects,
                    tabs = state.tabSelection,
                    sessions = state.sessions,
                    onSelect = onSelectProject,
                    onOpenTab = onOpenTab,
                    news = tabsWithNews,
                    onProjects = { onNavigate(SettingsPage.PROJECTS.title) },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding).verticalScroll(outputScroll).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ConnectionAttentionCard(state, onTestSsh, onConfigure, onTestForgejo) { onNavigate(SettingsPage.GIT.title) }
            when {
                profile == null -> Text("Configure an SSH server to start.", style = MaterialTheme.typography.bodyMedium)
                project == null -> NoProject(state, busy, onOpenTab, onNavigate)
                else -> {
                    state.currentGitBranch?.let { branch ->
                        QuietButton(onClick = onBranches, enabled = canConnect, modifier = Modifier.semantics { contentDescription = "Branch $branch, show branches" }) {
                            Text("Branch · $branch ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (details) ProjectDetails(state, project, status) { onRefreshStatus(project.id) }
                    else if (workflow?.running != true && status?.unclear == true) StatusSteps(status)
                    if (project.provider == GitProvider.Forgejo && state.repositories.forgejo == null) Text(RepositorySettings.MISSING, color = MaterialTheme.colorScheme.error)
                    else if (project.githubRepository.isNotBlank() && state.repositoryUrl(project).isFailure) Text("Check repository in Projects", color = MaterialTheme.colorScheme.error)
                    actionsResult.exceptionOrNull()?.let { Text("Select an available profile in More → Projects → Edit.", color = MaterialTheme.colorScheme.error) }
                    GitKeyLine(state.gitKeyStatus, onUnlockGitKey, onRefreshGitKey)
                    state.gitKeyMessage?.let { message ->
                        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (status?.apps?.isNotEmpty() == true) Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        status.apps.forEach { (app) ->
                            val chosen = project.apkPath.isNotBlank() && app.module == ApkApps.module(project.apkPath)
                            FilterChip(chosen, { if (!chosen) onSelectApp(project.id, app.path.orEmpty()) }, { Text(app.name) }, enabled = !busy)
                        }
                    }
                    if (workflow?.recovered == true && workflow.ready) Text("Get APK recovered", style = MaterialTheme.typography.bodyMedium)
                    if (!settled || details) {
                        recovery?.let { Text(it.message, style = MaterialTheme.typography.bodyMedium) }
                        workflow?.let { ApkWorkflowView(it) }
                        if (android) artifact.localPath?.let { path -> InstallStatusView(path, artifact.sha256) { downloadInstalled = it } }
                    }
                    val scriptApp = status?.scriptApp?.takeIf { actionsResult.isSuccess && ScriptApp.fits(project) }
                    if (state.gradleMissing && scriptApp == null && project.actionProfileId == ActionProfileTemplates.android.id) {
                        OutlinedButton(onClick = onUseWithoutAndroid, enabled = !busy) { Text("Not an Android app? Remove Get APK") }
                    }
                    scriptApp?.let { app ->
                        Text(
                            "This project has an Android app. ${app.buildScript} builds it" + (if (app.testScript.isEmpty()) "." else ", ${app.testScript} tests it."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = { onSetUpScriptApp(app) }, enabled = !busy) { Text("Set up Get APK") }
                    }
                    state.blockedWrapper?.let { wrapper ->
                        Text(
                            "$wrapper is not executable in this project. The fix commits only this change and pushes it to " + (state.currentGitBranch ?: "the current branch") + ".",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = onFixWrapper, enabled = canConnect && !busy) { Text("Make it executable") }
                    }
                    artifact.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
            val session = state.commandSessionId?.let { state.sessions[it] }
            WorkspaceDownloads(session?.workspaceListing, session?.workspaceListingError, transferState,
                onWorkspaceDownload, onCancelTransfer, onRetryTransfer)
            WebPreviewControls(state.webPreview, project?.id, canConnect, onStartWebPreview, onStopWebPreview, offered = project?.offersWebPreview(offersApk) == true)
            Output(state, visibleOutput, onCopy, onIssueDraft,
                onPreviewUrl = if (project != null && canConnect && !state.webPreview.busy) ({ url -> selectedPreviewUrl = url }) else null,
                selection = outputSelection,
            )
        }
    }
}

private fun PocketDevState.repositoryUrl(project: ProjectConfig) = runCatching { repositories.endpoint(project.provider).web(project.githubRepository) }

@Composable
private fun ConfirmRun(name: String, what: String, enabled: Boolean, onDismiss: () -> Unit, onRun: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Run $name?") },
    text = { Text(what) },
    confirmButton = { TextButton(enabled = enabled, onClick = { onDismiss(); onRun() }) { Text("Run") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

@Composable
private fun NoProject(state: PocketDevState, busy: Boolean, onOpenProject: (String) -> Unit, onNavigate: (String) -> Unit) {
    val recent = state.recentProjectIds.mapNotNull { id -> state.projects.firstOrNull { it.id == id } }.take(3)
    if (state.projects.isEmpty()) {
        Text("Commands and the terminal also work without a project.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // The connection comes first, and typing a command makes Run the next step.
        SuggestedButton(state.sshStatus.state == CheckState.OK && state.command.command.isBlank() && !busy, onClick = { onNavigate(SettingsPage.PROJECTS.title) }, enabled = !busy) { Text("Add a project") }
    } else PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column {
            recent.forEach { project ->
                Entry(project.name) { onOpenProject(project.id) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Entry("All projects") { onNavigate("Overview") }
        }
    }
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Entry("Terminal", state.profile?.label.orEmpty(), enabled = state.terminalAvailable) { onNavigate("Terminal") }
    }
}

/** Only needed to compare or look something up. */
@Composable
private fun ProjectDetails(state: PocketDevState, project: ProjectConfig, status: ProjectOverview?, onRefresh: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                listOfNotNull(
                    project.name, state.profile?.description, state.currentGitBranch?.let { "branch $it" },
                    project.githubRepository.ifBlank { null }?.let { "${project.provider}: $it" },
                    state.currentWorkingDirectory,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = quiet,
            )
            status?.let { ProjectStatus(it, onRefresh) }
            val artifact = state.artifact
            artifact.localPath?.let { path ->
                SelectionContainer { Text(
                    "APK: ${artifact.remotePath ?: File(path).name}\nSHA-256: ${artifact.sha256 ?: "unknown"}" +
                        (artifact.sizeBytes?.let { "\nSize: $it bytes" } ?: "") + (if (artifact.error == ArtifactDownloadHistory.UNCHANGED) "\n${artifact.error}" else ""),
                    style = MaterialTheme.typography.bodySmall, color = quiet,
                ) }
            }
        }
    }
}

/** A ready key needs no attention, and a check that is still running not yet. */
@Composable
private fun GitKeyLine(status: GitKeyStatus, onUnlock: () -> Unit, onCheck: () -> Unit) {
    val (text, action) = when (status) {
        GitKeyStatus.READY, GitKeyStatus.CHECKING -> return
        GitKeyStatus.UNKNOWN -> "Git key · unknown" to "Check"
        GitKeyStatus.LOCKED -> "Git key · locked" to "Unlock"
        GitKeyStatus.ERROR -> "Git key · check failed" to "Check"
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = if (status == GitKeyStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        QuietButton(onClick = if (status == GitKeyStatus.LOCKED) onUnlock else onCheck) { Text(action) }
    }
}

@Composable
internal fun Output(state: PocketDevState, output: String, onCopy: (String) -> Unit, onIssueDraft: () -> Unit, onPreviewUrl: ((String) -> Unit)? = null, selection: SelectionState = rememberSelectionState()) {
    val execution = state.command
    val failed = execution.connectionError != null || (execution.exitCode != null && execution.exitCode != 0)
    val command = execution.executedCommand?.trim()?.lineSequence()?.firstOrNull().orEmpty()
    val result = when {
        execution.running -> listOf("Running", command)
        execution.connectionError != null -> listOf("Connection error", command)
        execution.exitCode == 0 -> listOf("✓ " + command.ifEmpty { "Completed" })
        execution.exitCode != null -> listOf("Failed · exit ${execution.exitCode}" + exitMeaning(execution.exitCode)?.let { " ($it)" }.orEmpty(), command)
        else -> emptyList()
    }.filter(String::isNotEmpty).joinToString(" · ")
    val resultRow: @Composable () -> Unit = {
        if (result.isNotEmpty() || output.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                result, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.project != null && execution.exitCode != null && execution.exitCode != 0) TextButton(onClick = onIssueDraft) { Text("Git Issue") }
            QuietButton(onClick = { onCopy(output) }, enabled = output.isNotBlank()) { Text("Copy") }
        }
    }
    if (!failed) resultRow()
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
    if (output.isBlank()) { if (result.isNotEmpty()) Text("No output yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    else SelectionContainer(state = selection) { Text(output, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
    // Failure actions stay beside the reason at the end of a long log.
    if (failed) resultRow()
    if (onPreviewUrl != null) remember(output) { previewOutputUrls(output) }.forEach { url ->
        QuietButton(onClick = { onPreviewUrl(url) }) { Text("Web Preview · $url", maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}

/** [content] gets a function for an entry and one for a line between groups. */
@Composable
private fun WorkspaceMenu(content: @Composable (entry: @Composable (String, Boolean, () -> Unit) -> Unit, line: @Composable () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), contentDescription = "Project options", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            content(
                { text, enabled, action -> DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = { open = false; action() }) },
                { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
            )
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
    onProjects: () -> Unit,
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
                QuietButton(onClick = onProjects) { Text("Projects") }
            }
        }
    }
}
