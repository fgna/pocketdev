package de.fgna.pocketdev

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.imePadding
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.artifact.InstallFailures
import de.fgna.pocketdev.nightshift.NightshiftScreen
import de.fgna.pocketdev.nightshift.open
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.nightshift.NightshiftViewModel
import de.fgna.pocketdev.nightshift.NightshiftWatch
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import de.fgna.pocketdev.ssh.PtyActivityRegistry
import de.fgna.pocketdev.ssh.InputPromptDetector
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.gitHubRepositories
import de.fgna.pocketdev.overview.OverviewScreen
import de.fgna.pocketdev.overview.OverviewViewModel
import de.fgna.pocketdev.overview.Suggestion
import de.fgna.pocketdev.ssh.CommandInputHandle
import de.fgna.pocketdev.acceptance.AcceptanceScreen
import de.fgna.pocketdev.acceptance.AcceptanceViewModel
import de.fgna.pocketdev.acceptance.ProjectAcceptance
import de.fgna.pocketdev.checks.ChecksScreen
import de.fgna.pocketdev.checks.ChecksViewModel
import de.fgna.pocketdev.checks.ProjectChecks
import de.fgna.pocketdev.diagnostics.DiagnosticIssueDraft
import de.fgna.pocketdev.transfer.FileTransferScreen
import de.fgna.pocketdev.transfer.FileTransferViewModel
import de.fgna.pocketdev.transfer.sharedFileUris
import de.fgna.pocketdev.transfer.TransferActivityRegistry
import de.fgna.pocketdev.ui.LocalNightshiftShown
import de.fgna.pocketdev.ui.MORE_PAGE
import de.fgna.pocketdev.ui.NIGHTSHIFT_PAGE
import de.fgna.pocketdev.ui.PocketDevTheme
import de.fgna.pocketdev.workflow.StageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import de.fgna.pocketdev.ui.StaysOpen

class InteractiveMainActivity : ComponentActivity() {
    private val transfers: FileTransferViewModel by viewModels()
    private var openFiles by mutableStateOf(false)
    private val overview: OverviewViewModel by viewModels()
    private val checks: ChecksViewModel by viewModels()
    private val acceptance: AcceptanceViewModel by viewModels()
    private val nightshift: NightshiftViewModel by viewModels()
    /** A notification about Nightshift was tapped. */
    private var openNightshift by mutableStateOf(false)

    private fun handleNightshift(intent: Intent) {
        if (intent.hasExtra(NightshiftWatch.EXTRA_OPEN)) {
            nightshift.requestQueue(intent.getBooleanExtra(NightshiftWatch.EXTRA_QUEUE, false))
            openNightshift = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNightshift(intent)
        handleSharedFiles(intent)
    }

    private fun handleSharedFiles(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        openFiles = true
        val uris = intent.sharedFileUris()
        if (uris.isEmpty()) transfers.reportPhoneFolderError("No readable files were shared. Use Choose files in File Exchange.")
        else if (transfers.state.value.busy) transfers.reportPhoneFolderError("A file operation is running. Share the files again when it finishes.")
        else transfers.receiveFiles(uris)
    }

    override fun onStart() {
        super.onStart()
        overview.refreshIfOlder()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Consistent insets and readable system bar icons in light and dark mode on every Android version.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleNightshift(intent)
            handleSharedFiles(intent)
        }
        // Every screen draws behind the button bar; without this Android tints it with a color of its own.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        setContent {
            val vm: PocketDevViewModel = viewModel()
            PocketDevTheme {
                val nightshiftState by nightshift.state.collectAsState()
                CompositionLocalProvider(LocalNightshiftShown provides nightshiftState.enabled) {
                    PocketDevInteractiveApp(vm, overview, checks, acceptance, nightshift, nightshiftState, openNightshift && nightshiftState.enabled,
                        transfers, openFiles, { openFiles = false },
                    ) { openNightshift = false }
                }
            }
        }
    }

    override fun onPause() {
        // Protect real SSH commands and real data transfers before Android backgrounds the
        // Activity. Idle app switching must not create a phantom foreground notification.
        val commands = SshjCommandExecutor.activeUserCommandCount()
        val transfers = TransferActivityRegistry.activeCount()
        val terminals = PtyActivityRegistry.activeCount()
        if (commands > 0 || transfers > 0 || terminals > 0) {
            CommandKeepAliveService.ensureRunning(this, transferHint = commands == 0 && transfers > 0)
        }
        super.onPause()
    }
}

@Composable
private fun PocketDevInteractiveApp(
    vm: PocketDevViewModel,
    overview: OverviewViewModel,
    checks: ChecksViewModel,
    acceptance: AcceptanceViewModel,
    nightshift: NightshiftViewModel,
    nightshiftState: NightshiftState,
    openNightshift: Boolean,
    transfers: FileTransferViewModel,
    openFiles: Boolean,
    onFilesOpened: () -> Unit,
    onNightshiftOpened: () -> Unit,
) {
    val state by vm.state.collectAsState()
    val checksState by checks.state.collectAsState()
    val acceptanceState by acceptance.state.collectAsState()
    val overviewState by overview.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val command = state.command
    val activeTabId = state.commandSessionId.orEmpty()
    var inputTarget by remember(activeTabId, command.startedAtMs) { mutableStateOf<CommandInputHandle?>(null) }
    var promptedText by remember(activeTabId, command.startedAtMs) { mutableStateOf<String?>(null) }
    val anyCommandRunning = state.sessions.values.any { it.command.running } || checksState.values.any { it.running != null }
    val anyArtifactDownloading = state.sessions.values.any { it.artifact.downloading }
    var showFiles by rememberSaveable { mutableStateOf(false) }
    val terminals: TerminalsViewModel = viewModel()
    val terminalsState by terminals.state.collectAsState()
    var showTerminal by rememberSaveable { mutableStateOf(false) }
    var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    // Back leads to where the page was opened.
    var settingsFromWorkspace by rememberSaveable { mutableStateOf(false) }

    // The app starts with all projects. Opening one there adds its tab to the workspace.
    var showOverview by rememberSaveable { mutableStateOf(state.projects.isNotEmpty() && state.activeTabId == null && !state.setupOpen) }
    var showNightshift by rememberSaveable { mutableStateOf(false) }
    var checksProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var acceptanceProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var checksFromOverview by rememberSaveable { mutableStateOf(false) }

    /** A tab has its own terminal. Without a tab to start from, the open ones can still be reached. */
    fun openTerminal(): Boolean {
        if (state.terminalAvailable) terminals.show(
            TerminalPlace(activeTabId, state.project?.name ?: state.profile!!.label, state.profile!!, requireNotNull(state.currentWorkingDirectory)),
        )
        return terminals.state.value.open.isNotEmpty()
    }

    fun navigate(destination: String) {
        showOverview = destination == "Overview"
        showNightshift = destination == NIGHTSHIFT_PAGE
        checksProjectId = null
        acceptanceProjectId = null
        val page = SettingsPage.entries.firstOrNull { it.title == destination }
        settingsFromWorkspace = page != null && settingsPage == null
        settingsPage = page
        showFiles = destination == "Files"
        showTerminal = destination == "Terminal" && openTerminal()
    }

    fun prepareBranch(id: String, command: String) {
        if (terminals.state.value.full) {
            Toast.makeText(context, "Close a terminal to open another.", Toast.LENGTH_LONG).show()
            return
        }
        vm.selectProject(id)
        val selected = vm.state.value
        val project = selected.projects.firstOrNull { it.id == id } ?: return
        val profile = selected.profile
        val tab = selected.activeTabId
        if (tab == null || selected.project?.id != id || profile == null || profile.id != project.serverId || !selected.terminalAvailable) {
            Toast.makeText(context, "Check the SSH connection for this project.", Toast.LENGTH_LONG).show()
            return
        }
        terminals.add(TerminalPlace(tab, project.name, profile, project.remotePath), command)
        showOverview = false
        showTerminal = true
    }

    fun checkBranch(projectId: String, branch: String, fromOverview: Boolean) {
        checks.openBranch(projectId, branch)
        checksFromOverview = fromOverview
        checksProjectId = projectId
    }

    LaunchedEffect(openFiles) {
        if (openFiles) {
            navigate("Files")
            onFilesOpened()
        }
    }

    LaunchedEffect(openNightshift) {
        if (openNightshift) {
            navigate(NIGHTSHIFT_PAGE)
            onNightshiftOpened()
        }
    }

    // Android may have ended the app and with it all terminals.
    LaunchedEffect(Unit) { if (showTerminal && terminalsState.open.isEmpty()) showTerminal = openTerminal() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* A foreground service can still run if notification permission is declined. */ }

    LaunchedEffect(anyCommandRunning, anyArtifactDownloading) {
        if (anyCommandRunning || anyArtifactDownloading) {
            CommandKeepAliveService.ensureRunning(
                context,
                transferHint = anyArtifactDownloading && !anyCommandRunning,
            )
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val tellsAboutRun = nightshiftState.enabled && nightshiftState.notify && nightshiftState.board?.let { it.active || it.spare.on } == true
    LaunchedEffect(tellsAboutRun) {
        if (tellsAboutRun && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // A finished command, download or Get APK may have changed the status of its project.
    val busyTabs = state.tabSelection.tabs.filter { tab ->
        state.sessions[tab.id]?.let { session ->
            session.command.running || session.artifact.downloading || session.workflow?.stages.orEmpty().any { it.status == StageStatus.RUNNING }
        } == true
    }
    val busyProjects = busyTabs.map { it.projectId }.toSet()
    var knownBusy by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(busyProjects) {
        (knownBusy - busyProjects).forEach(overview::refresh)
        knownBusy = busyProjects
    }
    // What finished in a tab that is not on screen stays marked until the tab is opened.
    var news by rememberSaveable { mutableStateOf(listOf<String>()) }
    var knownBusyTabs by remember { mutableStateOf(emptySet<String>()) }
    val busyTabIds = busyTabs.map { it.id }.toSet()
    val tabOnScreen = state.activeTabId.takeUnless {
        showOverview || showNightshift || showFiles || showTerminal || settingsPage != null || checksProjectId != null || acceptanceProjectId != null
    }
    LaunchedEffect(busyTabIds, tabOnScreen) {
        news = (news + (knownBusyTabs - busyTabIds)).distinct() - setOfNotNull(tabOnScreen)
        knownBusyTabs = busyTabIds
    }
    // Changing the project also looks for new commits if the last check is some minutes old.
    LaunchedEffect(state.project?.id) { overview.refreshIfOlder() }
    // What was seen in the old folder says nothing about the new one.
    val places = state.projects.associate { it.id to listOf(it.serverId, it.remotePath, it.provider, it.githubRepository) }
    var knownPlaces by remember { mutableStateOf(places) }
    LaunchedEffect(places) {
        places.filter { (id, place) -> knownPlaces[id].let { it != null && it != place } }.keys.forEach(overview::refresh)
        knownPlaces = places
    }
    // Android's installer was perhaps open in between.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { state.project?.id?.let(overview::rereadInstalled) }
    val installations by InstallFailures.finished.collectAsState()
    LaunchedEffect(installations) { if (installations > 0) state.project?.id?.let(overview::rereadInstalled) }

    suspend fun cancelActiveCommand(): Boolean = vm.stopCommand(activeTabId)

    BackHandler(enabled = showFiles && !showTerminal) { navigate(MORE_PAGE) }
    BackHandler(enabled = checksProjectId != null) {
        val project = checksProjectId!!
        if (checksState[project]?.details != null) checks.close(project) else navigate(if (checksFromOverview) "Overview" else "Workspace")
    }
    BackHandler(enabled = acceptanceProjectId != null) {
        val project = acceptanceProjectId!!
        if (acceptanceState[project]?.let { it.current != null || it.review != null } == true) acceptance.close(project) else navigate("Workspace")
    }
    BackHandler(enabled = checksProjectId == null && acceptanceProjectId == null && (state.projects.isNotEmpty() || showNightshift) && settingsPage == null && !showFiles && !showOverview && !showTerminal && !state.setupOpen) { navigate(if (state.projects.isEmpty()) "Workspace" else "Overview") }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
        if (showTerminal && terminalsState.open.isNotEmpty()) {
            PtyTerminalScreen(terminals, state::terminalServers, ::navigate)
        } else if (checksProjectId != null) {
            val projectId = checksProjectId!!
            val overviewRow = overviewState.projects.firstOrNull { it.projectId == projectId }
            val mergedAt = checksState[projectId]?.runs.orEmpty().mapNotNull { it.merged?.atMs }.maxOrNull()
            LaunchedEffect(projectId, mergedAt) {
                if (mergedAt != null && (overviewRow?.checkedAtMs ?: 0) < mergedAt) overview.refresh(projectId)
            }
            ChecksScreen(
                project = state.projects.firstOrNull { it.id == projectId }?.name.orEmpty(),
                state = checksState[projectId] ?: ProjectChecks(),
                onNavigate = ::navigate,
                selectedPage = if (checksFromOverview) "Overview" else "Workspace",
                onRefresh = { checks.refresh(projectId) },
                onOpen = { checks.open(projectId, it) },
                onClose = { checks.close(projectId) },
                onLevel = { checks.choose(projectId, it) },
                onToggle = { checks.toggle(projectId, it) },
                onReason = { checks.setReason(projectId, it) },
                onRun = { reuse -> checks.run(projectId, reuse) },
                onStop = { checks.stop(projectId) },
                onReady = { checks.markReady(projectId) },
                onPullRequest = { checks.createPullRequest(projectId) },
                onMerge = { checks.merge(projectId) },
                onGetApk = if (overviewState.projects.none { it.projectId == projectId && it.android }) null else ({ navigate("Workspace"); vm.getApkFor(projectId) }),
                needsApk = overviewRow?.suggestion() == Suggestion.GET_APK,
            )
        } else if (acceptanceProjectId != null) {
            val projectId = acceptanceProjectId!!
            var defect by remember { mutableStateOf<DiagnosticIssueDraft?>(null) }
            AcceptanceScreen(
                project = state.projects.firstOrNull { it.id == projectId }?.name.orEmpty(),
                state = acceptanceState[projectId] ?: ProjectAcceptance(),
                onNavigate = ::navigate,
                onRefresh = { acceptance.refresh(projectId) },
                onOpen = { acceptance.open(projectId, it) },
                onNote = { acceptance.setNote(projectId, it) },
                onAnswer = { acceptance.answer(projectId, it) },
                onReview = { acceptance.review(projectId, it) },
                onReviewText = { acceptance.setReview(projectId, it) },
                onSave = { acceptance.save(projectId) },
                onDiscard = { acceptance.discard(projectId) },
                onClose = { acceptance.close(projectId) },
                onDefect = { defect = it },
            )
            state.projects.firstOrNull { it.id == projectId }?.let { project ->
                defect?.let { draft ->
                    IssueDraftDialog(
                        draft = draft,
                        destination = runCatching { state.repositories.endpoint(project.provider).web(project.githubRepository) },
                        provider = project.provider,
                        onDismiss = { defect = null },
                        onOpen = { title, body -> scope.launch { if (openRepository(context, state.repositories, project, title to body)) defect = null } },
                    )
                }
            }
        } else if (showFiles) {
            FileTransferScreen(
                onNavigate = ::navigate,
                vm = transfers,
            )
        } else if (showNightshift) {
            NightshiftScreen(nightshift, nightshiftState, state.projects.gitHubRepositories(), ::navigate) { steps ->
                val project = state.projects.firstOrNull { it.provider == GitProvider.GitHub && it.githubRepository.equals(steps.repository, ignoreCase = true) }
                if (project != null) {
                    vm.selectProject(project.id)
                    showNightshift = false
                    acceptanceProjectId = project.id
                } else open(context, "https://github.com/${steps.repository}/issues/${steps.number}")
            }
        } else if (showOverview) {
            fun leaveFor(open: () -> Unit) {
                open()
                showOverview = false
            }
            OverviewScreen(
                nightshift = nightshiftState,
                hasServer = state.servers.isNotEmpty(),
                onStart = { if (state.servers.isEmpty()) leaveFor(vm::openSetup) else navigate(SettingsPage.PROJECTS.title) },
                onClone = { id -> leaveFor { vm.offerProjectCreate(id) } },
                onEdit = { id -> leaveFor { vm.selectProject(id); vm.openProjectEditor(id) } },
                onNightshiftRefresh = { nightshift.refresh() },
                onNightshift = { queue ->
                    nightshift.requestQueue(queue)
                    navigate(NIGHTSHIFT_PAGE)
                },
                onPrepare = ::prepareBranch,
                work = state.tabSelection.tabs.mapNotNull { tab ->
                    val session = state.sessions[tab.id] ?: return@mapNotNull null
                    workInWords(session.command, session.artifact, session.workflow)?.let { tab.projectId to it }
                }.toMap(),
                recoveries = state.apkRecoveries,
                recovered = state.tabSelection.tabs.filter { state.sessions[it.id]?.workflow?.let { workflow -> workflow.recovered && workflow.ready } == true }.map { it.projectId }.toSet(),
                failures = state.tabSelection.tabs.mapNotNull { tab -> failureInWords(state.sessions[tab.id]?.workflow)?.let { tab.projectId to it } }.toMap(),
                onNavigate = ::navigate,
                onOpen = { id -> leaveFor { vm.selectProject(id) } },
                onGetApk = { id, app -> leaveFor { vm.getApkFor(id, app) } },
                onOpenApk = { id, path ->
                    vm.selectProject(id)
                    scope.launch { openApk(context, path) }
                },
                onUpdateServer = { id -> leaveFor { vm.updateServerFor(id) } },
                onChecks = { id -> checksFromOverview = true; checksProjectId = id },
                onBranch = { id, branch ->
                    if (branch.next == Suggestion.CHECK_BRANCH) checkBranch(id, branch.name, fromOverview = true)
                    else leaveFor { vm.runBranchFor(id, branch) }
                },
            )
        } else {
            val checked by overview.state.collectAsState()
            val ids = state.projects.map { it.id }
            // A project that was just added is checked at once.
            LaunchedEffect(ids, checked.refreshing) {
                if (!checked.refreshing && !checked.projects.map { it.projectId }.containsAll(ids)) overview.refresh()
            }
            PocketDevApp(
                transfers = transfers,
                onPrepare = ::prepareBranch,
                overview = checked.projects,
                tabsWithNews = news,
                onRefreshStatus = overview::refresh,
                onSelectApp = { id, path -> if (vm.selectApp(id, path)) overview.rereadInstalled(id) },
                vm = vm,
                onNavigate = ::navigate,
                settingsPage = settingsPage,
                openTerminals = terminalsState.open.size,
                usePocketDevKeyboard = terminalsState.usePocketDevKeyboard,
                onPocketDevKeyboard = terminals::setPocketDevKeyboard,
                nightshift = nightshiftState,
                onNightshiftEnabled = nightshift::setEnabled,
                onNightshiftNotify = nightshift::setNotify,
                onNightshiftServer = nightshift::setServer,
                onNightshiftRefresh = { nightshift.refresh() },
                onNightshiftModels = nightshift::setModels,
                onNightshiftReset = nightshift::setReset,
                onNightshiftInstall = nightshift::install,
                onNightshiftAutomerge = nightshift::setAutomerge,
                onSettingsBack = { navigate(if (settingsFromWorkspace) "Workspace" else MORE_PAGE) },
                onChecks = { id -> checksFromOverview = false; checksProjectId = id },
                onCheckBranch = { id, branch -> checkBranch(id, branch, fromOverview = false) },
                onAcceptance = { id -> acceptanceProjectId = id },
                onStop = {
                    scope.launch {
                        if (!cancelActiveCommand()) Toast.makeText(context, "Active remote command was not found.", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }

    LaunchedEffect(command.running, command.awaitingSudoPassword) {
        if (!command.running || command.awaitingSudoPassword) {
            inputTarget = null
            promptedText = null
        }
    }
    // Every prompt generation is handled once; recomposition and output updates cannot reopen it.
    LaunchedEffect(activeTabId, command.startedAtMs, command.inputPromptGeneration) {
        if (command.running && !command.awaitingSudoPassword && command.inputPromptGeneration > 0 && inputTarget?.isActive != true) {
            val target = vm.captureCommandInput(activeTabId)
            if (target != null) {
                inputTarget = target
                promptedText = command.inputPrompt
            }
        }
    }
    // Automatic sudo prompts take precedence over a detected command input prompt.
    // Preserve the input dialog across normal output/status recompositions.
    if (command.running && command.awaitingSudoPassword) {
        key(activeTabId, command.startedAtMs, command.sudoPromptGeneration, "sudo") {
            val target = remember { SshjCommandExecutor.captureInputFor(activeTabId, command.sudoPromptGeneration) }
            val run = state.sessions[activeTabId]?.run
            UnifiedInputDialog(
                sudo = true,
                onSubmit = { password ->
                    scope.launch {
                        val sent = withContext(Dispatchers.IO) {
                            target?.sendLine(password) == true
                        }
                        if (!sent) {
                            Toast.makeText(context, "The sudo prompt is no longer active.", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDismiss = { scope.launch { vm.stopCommand(activeTabId, run) } },
            )
        }
    } else {
        inputTarget?.takeIf { command.running && it.isActive }?.let { target ->
            key(target) {
                UnifiedInputDialog(
                    sudo = false,
                    promptText = promptedText,
                    onSubmit = { reply ->
                        inputTarget = null
                        promptedText = null
                        scope.launch {
                            val sent = withContext(Dispatchers.IO) { target.sendLine(reply) }
                            if (!sent) {
                                Toast.makeText(context, "Input could not be sent. The command may have ended.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onDismiss = {
                        inputTarget = null
                        promptedText = null
                    },
                )
            }
        }
    }
}

@Composable
private fun UnifiedInputDialog(
    sudo: Boolean,
    promptText: String? = null,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var reply by remember(sudo) { mutableStateOf("") }
    var passwordVisible by remember(sudo) { mutableStateOf(false) }
    val secretPrompt = sudo || InputPromptDetector.maskByDefault(promptText)
    var sensitive by remember(sudo, secretPrompt) { mutableStateOf(secretPrompt) }
    val masked = sensitive && !passwordVisible
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = StaysOpen,
        title = { Text(if (sudo) "Input · sudo password" else "Command input") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (sudo) "The running command requests sudo authentication."
                    else promptText.orEmpty()
                )
                OutlinedTextField(
                    value = reply,
                    modifier = Modifier.focusRequester(focusRequester),
                    onValueChange = { reply = it },
                    label = { Text(if (sudo) "Password" else "Reply") },
                    visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = if (sensitive) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
                    singleLine = sudo,
                    minLines = if (sudo) 1 else 2,
                    maxLines = if (sudo) 1 else 5,
                    trailingIcon = {
                        IconButton(onClick = {
                            if (!sensitive) sensitive = true
                            else passwordVisible = !passwordVisible
                        }) {
                            Icon(
                                painter = painterResource(if (masked) R.drawable.ic_visibility else R.drawable.ic_visibility_off),
                                contentDescription = if (masked) "Show input" else "Hide input",
                            )
                        }
                    },
                )
                if (!sudo) {
                    TextButton(onClick = {
                        sensitive = !sensitive
                        passwordVisible = false
                    }) {
                        Text(if (sensitive) "Password mode on" else "Password mode off")
                    }
                }
                Text(
                    if (sudo) "Cancel stops the waiting command. The password is not stored by PocketDev."
                    else "PocketDev does not save replies. Remote programs can echo replies. Use the SSH terminal if echo is uncertain.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !sudo || reply.isNotEmpty(),
                onClick = {
                    val value = reply
                    reply = ""
                    passwordVisible = false
                    onSubmit(value)
                },
            ) { Text(if (sudo) "Continue" else "Send") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(if (sudo) "Cancel command" else "Cancel") }
        },
    )
}
