package de.fgna.pocketdev

import de.fgna.pocketdev.preview.WebPreviewService
import de.fgna.pocketdev.preview.WebPreviewState
import de.fgna.pocketdev.preview.WebPreviewTarget
import android.app.Application
import de.fgna.pocketdev.overview.OwnBranch
import de.fgna.pocketdev.overview.Suggestion
import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.project.ForgejoTls
import de.fgna.pocketdev.project.ForgejoConfig
import de.fgna.pocketdev.project.ForgejoCheck
import de.fgna.pocketdev.project.ForgejoApi
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.artifact.ArtifactDownloadState
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import de.fgna.pocketdev.branches.GitBranch
import de.fgna.pocketdev.branches.ProjectBranches
import de.fgna.pocketdev.data.ApkRecovery
import de.fgna.pocketdev.data.ApkRecoveryStore
import de.fgna.pocketdev.workflow.ApkCheckpoint
import de.fgna.pocketdev.workflow.apkIdentity
import de.fgna.pocketdev.data.ApkEvidenceStore
import de.fgna.pocketdev.data.ServerUpdateStore
import de.fgna.pocketdev.data.TestSelectionStore
import de.fgna.pocketdev.data.AcceptanceStore
import de.fgna.pocketdev.data.CheckRunStore
import de.fgna.pocketdev.workflow.ApkEvidence
import de.fgna.pocketdev.workflow.ApkStage
import de.fgna.pocketdev.workflow.ApkWorkflow
import de.fgna.pocketdev.workflow.ApkWorkflowHost
import de.fgna.pocketdev.workflow.ApkWorkflowRunner
import de.fgna.pocketdev.workflow.StageStatus
import de.fgna.pocketdev.workflow.TestCatalog
import de.fgna.pocketdev.workflow.TestOption
import de.fgna.pocketdev.workflow.RemoteResult
import de.fgna.pocketdev.workflow.RemoteSteps
import de.fgna.pocketdev.workflow.ServerUpdateRunner
import de.fgna.pocketdev.workflow.WorkflowAction
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.RemovedFeatures
import de.fgna.pocketdev.data.ActionProfileRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.MultipleApkCandidatesException
import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.ProjectProvisioning
import de.fgna.pocketdev.data.RepositorySettingsStore
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.AndroidSdk
import de.fgna.pocketdev.project.ScriptApp
import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.project.ImportProblem
import de.fgna.pocketdev.project.QuickImport
import de.fgna.pocketdev.project.ProjectReadiness
import de.fgna.pocketdev.project.RepositorySettings
import de.fgna.pocketdev.project.ActionProfile
import de.fgna.pocketdev.project.ActionProfileTemplates
import de.fgna.pocketdev.project.ActionProfileResolver
import de.fgna.pocketdev.project.TypedCommand
import de.fgna.pocketdev.project.WorkspaceTab
import de.fgna.pocketdev.project.WorkspaceTabSelection
import de.fgna.pocketdev.overview.InstalledPackage
import de.fgna.pocketdev.ssh.RemoteShellCommand
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.ssh.DEFAULT_SERVER_ID
import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.CommandInputHandle
import de.fgna.pocketdev.ssh.commandOutputUpdates
import de.fgna.pocketdev.ssh.compactOutput
import de.fgna.pocketdev.ssh.CommandOutputUpdate
import de.fgna.pocketdev.ssh.CommandUiState
import de.fgna.pocketdev.ssh.CodexProgress
import de.fgna.pocketdev.ssh.GitSshAgent
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.NewSshKey
import de.fgna.pocketdev.ssh.SshConnectException
import de.fgna.pocketdev.ssh.SshConnectionFactory
import de.fgna.pocketdev.ssh.SshProbeResult
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.sshFailureKind
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import de.fgna.pocketdev.transfer.LsCommand
import de.fgna.pocketdev.transfer.WorkspaceListing
import de.fgna.pocketdev.transfer.SshFileTransferClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ProfileEditorState(
    val name: String = "",
    val host: String = "",
    val port: String = "22",
    val username: String = "",
    val authMode: AuthMode = AuthMode.PASSWORD,
    val loginShell: Boolean = true,
    val fish: Boolean = false,
    val secret: String = "",
    val error: String? = null,
)

/** What runs in a tab, or null if nothing does. */
internal fun workInWords(command: CommandUiState, artifact: ArtifactDownloadState, workflow: ApkWorkflow?): String? {
    val stage = workflow?.stages?.firstOrNull { it.status == StageStatus.RUNNING }
    return when {
        artifact.downloading -> "Downloading APK"
        stage != null && workflow.stages.any { it.stage == ApkStage.UPDATE } -> "Updating server: ${stage.label}"
        stage != null && workflow.recovered -> "Recovering APK: ${stage.label}"
        stage != null -> if (workflow.testsOnly) "Running tests" else "Getting APK: ${stage.label}"
        command.running -> "Running command"
        else -> null
    }
}

/** At which stage the last Get APK or server update ended, for the overview. */
internal fun failureInWords(workflow: ApkWorkflow?): String? = workflow?.takeUnless { it.running }?.let { ended ->
    val action = if (ended.stages.any { it.stage == ApkStage.UPDATE }) "Update server" else if (ended.testsOnly) return null else "Get APK"
    ended.stages.firstOrNull { it.status == StageStatus.FAILED }?.let { listOf("$action failed: ${it.label}", it.note).filter(String::isNotBlank).joinToString(". ") }
}

data class ProjectSessionState(
    val command: CommandUiState = CommandUiState(command = ""),
    val artifact: ArtifactDownloadState = ArtifactDownloadState(),
    /** The last Get APK in this tab. */
    val workflow: ApkWorkflow? = null,
    val workingDirectory: String? = null,
    val gitBranch: String? = null,
    /** Counts the commands started here, so that Stop never reaches the next one. */
    val run: Int = 0,
    /** The command field holds an unedited default Test or Build command. */
    val findsGradle: Boolean = false,
    /** Comes from a button of the project and not from the command field. */
    val projectAction: Boolean = false,
    /** The command field holds the unedited Test or Build command of an Android project. */
    val needsAndroidSdk: Boolean = false,
    /** The last Get APK, Test or Build found no Gradle wrapper in the project. */
    val gradleMissing: Boolean = false,
    /** The Gradle wrapper of the last Get APK, Test, Build or typed command, if it is not executable. */
    val blockedWrapper: String? = null,
    val workspaceListing: WorkspaceListing? = null,
    val workspaceListingError: String? = null,
)

data class ProjectCreateRequest(
    val projectId: String,
    /** Continues once the folder exists. Empty if only the folder was asked for. */
    val command: String,
    val tabId: String,
)

enum class GitKeyStatus {
    UNKNOWN,
    CHECKING,
    LOCKED,
    READY,
    ERROR,
}

internal const val SERVER_SESSION_ID = "ssh-server"

/** The command session of a server without a project. */
internal fun serverSessionId(serverId: String) = if (serverId == DEFAULT_SERVER_ID) SERVER_SESSION_ID else "$SERVER_SESSION_ID-$serverId"

private fun isServerSession(id: String) = id.startsWith(SERVER_SESSION_ID)

/** What is known about one server while the app runs. */
data class ServerConnection(
    val hasSecret: Boolean = false,
    val sshStatus: ServiceStatus = ServiceStatus(CheckState.UNCHECKED),
    val gitKeyStatus: GitKeyStatus = GitKeyStatus.UNKNOWN,
    val gitKeyMessage: String? = null,
)

data class PocketDevState(
    val webPreview: WebPreviewState = WebPreviewState(),
    val servers: List<SshProfile> = emptyList(),
    val connections: Map<String, ServerConnection> = emptyMap(),
    /** The server for new projects and while no project is open. */
    val selectedServerId: String? = null,
    /** What became of a key created for a server, by its ID. */
    val newKeys: Map<String, ServiceStatus> = emptyMap(),
    val editorOpen: Boolean = false,
    /** Null while a new server is entered. */
    val editorServerId: String? = null,
    val editor: ProfileEditorState = ProfileEditorState(),
    val editorTestStatus: ServiceStatus? = null,
    val editorPendingFingerprint: String? = null,
    val editorTrustedFingerprint: String? = null,
    val projects: List<ProjectConfig> = emptyList(),
    val project: ProjectConfig? = null,
    /** The last opened first. May name deleted projects. */
    val recentProjectIds: List<String> = emptyList(),
    val sessions: Map<String, ProjectSessionState> = emptyMap(),
    val tabSelection: WorkspaceTabSelection = WorkspaceTabSelection(emptyList(), null),
    val pendingApkChoices: List<String> = emptyList(),
    val pendingApkTabId: String? = null,
    val pendingApkResumesWorkflow: Boolean = false,
    val projectEditorOpen: Boolean = false,
    val projectEditorId: String? = null,
    val projectEditor: ProjectEditorState = ProjectEditorState(),
    val actionProfiles: List<ActionProfile> = ActionProfileTemplates.all,
    val pendingHostKeyFingerprint: String? = null,
    /** The server that presented the fingerprint, exactly as it was contacted. */
    val pendingHostKeyServer: SshProfile? = null,
    val pendingHostKeyProjectId: String? = null,
    val gitKeyUnlockServerId: String? = null,
    val pendingProjectCreate: ProjectCreateRequest? = null,
    val repositories: RepositorySettings = RepositorySettings(),
    val projectReadiness: Map<String, ProjectReadiness> = emptyMap(),
    val quickImportOpen: Boolean = false,
    val quickImportBusy: Boolean = false,
    val quickImportProblem: ImportProblem? = null,
    val forgejoStatus: ServiceStatus = ServiceStatus(),
    val hasForgejoToken: Boolean = false,
    val setupOpen: Boolean = false,
    /** The chosen tests of each project, by id and name. */
    val testSelections: Map<String, Map<String, String>> = emptyMap(),
    val testChoice: TestChoice? = null,
    val apkRecoveries: Map<String, ApkRecovery> = emptyMap(),
) {
    /** Until the owner chooses, only the Test command of the project runs. */
    fun selectedTests(project: ProjectConfig): Map<String, String> = testSelections[project.id]
        ?: if (hasTestCommand(project)) mapOf(TestCatalog.PROJECT to TestCatalog.PROJECT_NAME) else emptyMap()

    fun hasTestCommand(project: ProjectConfig): Boolean =
        runCatching { ProjectCommandBuilder.availableActions(project, actionProfiles) }.getOrDefault(emptyList()).any { it.id == "test" }

    val activeTabId: String?
        get() = tabSelection.activeTabId

    /** The server of the open project; without one, the selected server. */
    val profile: SshProfile?
        get() {
            val projectId = tabSelection.activeTab?.projectId
            val id = projects.firstOrNull { it.id == projectId }?.serverId ?: selectedServerId
            return servers.firstOrNull { it.id == id }
        }

    fun connection(serverId: String?): ServerConnection = connections[serverId] ?: ServerConnection()

    val hasStoredSecret: Boolean get() = connection(profile?.id).hasSecret
    val sshStatus: ServiceStatus get() = profile?.let { connection(it.id).sshStatus } ?: ServiceStatus()
    val gitKeyStatus: GitKeyStatus get() = connection(profile?.id).gitKeyStatus
    val gitKeyMessage: String? get() = connection(profile?.id).gitKeyMessage
    val gitKeyUnlockOpen: Boolean get() = gitKeyUnlockServerId != null

    val commandSessionId: String?
        get() = activeTabId ?: profile?.let { serverSessionId(it.id) }

    /**
     * Whether the edited profile may go on using the stored secret. A stored password is not a key and the other
     * way round, and a password must never be sent to another server than the one it was entered for.
     */
    val keepsStoredSecret: Boolean
        get() {
            val edited = servers.firstOrNull { it.id == editorServerId } ?: return false
            return connection(edited.id).hasSecret && edited.authMode == editor.authMode &&
                (editor.authMode == AuthMode.PRIVATE_KEY ||
                    (edited.host == editor.host.trim() && edited.port == editor.port.toIntOrNull()))
        }

    val terminalAvailable: Boolean
        get() = hasStoredSecret && profile?.hostKeySha256?.isNotBlank() == true &&
            currentWorkingDirectory != null

    val command: CommandUiState
        get() = commandSessionId?.let { sessions[it]?.command } ?: CommandUiState()

    val workflow: ApkWorkflow?
        get() = activeTabId?.let { sessions[it]?.workflow }
    val quickImportError: String? get() = quickImportProblem?.message
    val gradleMissing: Boolean
        get() = activeTabId?.let { sessions[it]?.gradleMissing } == true
    val blockedWrapper: String?
        get() = activeTabId?.let { sessions[it]?.blockedWrapper }
    val artifact: ArtifactDownloadState
        get() = activeTabId?.let { sessions[it]?.artifact } ?: ArtifactDownloadState()

    val currentWorkingDirectory: String?
        get() = commandSessionId?.let { sessions[it]?.workingDirectory } ?: project?.remotePath

    val currentGitBranch: String?
        get() = activeTabId?.let { sessions[it]?.gitBranch }
}

/** The same command field with the results of the previous run removed. */
/** Get APK leaves its last command in the field. It must not look like one that waits for Run. */
private fun ProjectSessionState.withoutWorkflowCommand(): CommandUiState =
    if (workflow != null && command.command.trim() == command.executedCommand) command.copy(command = "") else command

private fun CommandUiState.started() = copy(
    running = true, executedCommand = command.trim(), startedAtMs = null, inputPrompt = null, inputPromptGeneration = 0,
    stdout = "", stderr = "", outputTail = "", outputTruncated = false, discardingCodexLine = false, exitCode = null, connectionError = null,
)

private const val NO_FISH = "POCKETDEV_NO_FISH"
private const val STOP_TIMEOUT_MS = 10_000L

class PocketDevViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {
    private val repository = SshProfileRepository(application)
    private val providerStore = RepositorySettingsStore(application)
    private val projectRepository = ProjectConfigRepository(application)
    private val actionProfileRepository = ActionProfileRepository(application)
    private val setupPrefs = application.getSharedPreferences("pocketdev-setup", Context.MODE_PRIVATE)
    private val executor = SshjCommandExecutor()
    private val artifactRetriever = SshArtifactRetriever()
    private val apkEvidence = ApkEvidenceStore(application)
    private val apkRecovery = ApkRecoveryStore(application)
    private val testSelectionStore = TestSelectionStore(application)
    private val serverUpdateStore = ServerUpdateStore(application)

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<PocketDevState> = _state.asStateFlow()

    fun startWebPreview(projectId: String, directory: String? = null, url: String? = null) {
        val state = _state.value
        val project = state.projects.firstOrNull { it.id == projectId } ?: return
        val profile = state.servers.firstOrNull { it.id == project.serverId } ?: return
        val secret = repository.loadSecret(profile.id)?.takeIf { it.isNotBlank() } ?: return
        if (profile.hostKeySha256.isBlank()) return
        val target = when {
            directory != null -> WebPreviewTarget.Static(directory)
            url != null -> WebPreviewTarget.Existing.parse(url)
            else -> return
        }
        WebPreviewService.start(getApplication(), project.id, project.name, profile, secret, target)
    }

    fun stopWebPreview() = WebPreviewService.stop()

    fun captureCommandInput(tabId: String): CommandInputHandle? {
        val state = _state.value
        val command = state.command
        if (state.commandSessionId != tabId || !command.running ||
            command.startedAtMs == null || command.awaitingSudoPassword) return null
        return executor.captureInput(tabId)
    }

    init {
        viewModelScope.launch { WebPreviewService.state.collect { preview -> updateState { it.copy(webPreview = preview) } } }
        RemovedFeatures.clean(application)
        val initial = _state.value
        if (initial.sshStatus.state == CheckState.UNCHECKED && initial.profile?.hostKeySha256?.isNotBlank() == true) testSsh()
        if (initial.hasForgejoToken) testForgejo()
    }

    /** Every SSH result updates the status, so the workspace never contradicts the latest command. */
    private fun Flow<CommandEvent>.trackConnection(profile: SshProfile): Flow<CommandEvent> = onEach { event ->
        val status = when (event) {
            CommandEvent.Connected -> ServiceStatus(CheckState.OK, checkedAtMs = System.currentTimeMillis())
            is CommandEvent.HostKeyTrustRequired -> ServiceStatus(CheckState.UNCHECKED, "Confirm the server fingerprint to continue.")
            is CommandEvent.ConnectionFailed ->
                sshFailureStatus(event.kind, isVpnActive(getApplication()), System.currentTimeMillis(), event.publicKeyFingerprint)
            else -> return@onEach
        }
        // A late result for edited settings says nothing about the current ones.
        updateState { if (profile in it.servers) it.withConnection(profile.id) { copy(sshStatus = status) } else it }
    }

    private fun PocketDevState.withConnection(serverId: String, change: ServerConnection.() -> ServerConnection) =
        copy(connections = connections + (serverId to connection(serverId).change()))

    private fun PocketDevState.server(id: String?): SshProfile? = servers.firstOrNull { it.id == id }

    /** The server that a tab or a server session belongs to, whichever one is on screen. */
    private fun PocketDevState.serverOf(sessionId: String): SshProfile? {
        if (isServerSession(sessionId)) return servers.firstOrNull { serverSessionId(it.id) == sessionId }
        val projectId = tabSelection.tabs.firstOrNull { it.id == sessionId }?.projectId
        return server(projects.firstOrNull { it.id == projectId }?.serverId)
    }

    private fun PocketDevState.sessionsOn(serverId: String) = sessions.filterKeys { serverOf(it)?.id == serverId }

    /** The first look at a server that became visible. */
    private fun checkCurrentServer() {
        val state = _state.value
        val profile = state.profile ?: return
        if (state.sshStatus.state == CheckState.UNCHECKED && profile.hostKeySha256.isNotBlank() && state.hasStoredSecret) testSsh()
        else state.activeTabId?.let(::refreshGitBranch)
    }

    /** Sign in once without side effects. A first connection asks for fingerprint confirmation and continues. */
    fun testSsh(serverId: String? = _state.value.profile?.id) {
        val profile = _state.value.server(serverId) ?: return
        val secret = repository.loadSecret(profile.id)
        if (secret.isNullOrBlank()) {
            updateState {
                it.withConnection(profile.id) {
                    copy(hasSecret = false, sshStatus = missingSshSecret(profile.authMode))
                }
            }
            return
        }
        updateState { it.withConnection(profile.id) { copy(sshStatus = sshStatus.copy(state = CheckState.CHECKING, detail = null)) } }
        viewModelScope.launch {
            var output = ""
            var exitCode: Int? = null
            executor.execute(profile, secret, if (profile.fish) "pwd; command -v fish >/dev/null || echo $NO_FISH" else "pwd", interactiveSudo = false).trackConnection(profile).collect { event ->
                when (event) {
                    is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) output += event.text
                    is CommandEvent.Completed -> exitCode = event.exitCode
                    is CommandEvent.HostKeyTrustRequired -> updateState {
                        if (profile !in it.servers) it
                        else it.copy(pendingHostKeyFingerprint = event.fingerprint, pendingHostKeyServer = profile, pendingHostKeyProjectId = null)
                    }
                    else -> Unit
                }
            }
            if (exitCode == null || profile !in _state.value.servers) return@launch
            val shellProblem = when {
                NO_FISH in output -> RemoteShellCommand.FISH_MISSING
                exitCode != 0 -> "SSH sign-in succeeded, but the server could not run the shell check. Check the shell settings."
                else -> null
            }
            if (shellProblem != null) {
                updateState { it.withConnection(profile.id) { copy(sshStatus = ServiceStatus(CheckState.FAILED, shellProblem)) } }
                return@launch
            }
            // The home directory makes the server-only terminal available without a first command.
            val home = output.lineSequence().map(String::trim).lastOrNull { it.startsWith("/") }
            val session = serverSessionId(profile.id)
            if (home != null && _state.value.sessions[session]?.workingDirectory == null) {
                updateSession(session) { it.copy(workingDirectory = home) }
            }
            refreshGitKeyStatus(profile.id)
            _state.value.activeTabId?.takeIf { _state.value.serverOf(it)?.id == profile.id }?.let(::refreshGitBranch)
        }
    }

    fun testForgejo() {
        val config = _state.value.repositories.forgejo ?: return
        val token = runCatching { providerStore.token(config) }.getOrNull()
        if (token == null) {
            updateState { it.copy(hasForgejoToken = false, forgejoStatus = FORGEJO_WITHOUT_TOKEN) }
            return
        }
        updateState { it.copy(forgejoStatus = it.forgejoStatus.copy(state = CheckState.CHECKING, detail = null)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ForgejoApi.check(config, token) }.getOrDefault(ForgejoCheck.UNEXPECTED)
            }
            updateState {
                if (it.repositories.forgejo != config) it
                else it.copy(forgejoStatus = forgejoStatus(result, System.currentTimeMillis()))
            }
        }
    }

    /**
     * Verify a changed instance, save it and check the token. Returns a problem to correct, or null.
     * A null token keeps the stored one as long as the instance stays the same.
     */
    suspend fun connectRepositories(settings: RepositorySettings, token: String?): String? {
        val config = settings.forgejo
        if (token != null && !ForgejoApi.validToken(token)) return "The access token contains spaces or invalid characters."
        if (config != null && config != _state.value.repositories.forgejo &&
            withContext(Dispatchers.IO) { runCatching { ForgejoTls.check(config) }.isFailure }
        ) return FORGEJO_TLS_ERROR
        return runCatching { saveRepositories(settings, token) }.exceptionOrNull()
            ?.let { it.message ?: "Could not save the Forgejo settings." }
    }

    fun openSetup() {
        openEditor(_state.value.profile?.id)
        updateState { it.copy(editorOpen = false, setupOpen = true) }
    }

    fun closeSetup() {
        setupPrefs.edit().putBoolean(KEY_SETUP_DONE, true).apply()
        updateState { it.copy(setupOpen = false, editor = ProfileEditorState()) }
    }

    fun selectServer(serverId: String) {
        if (_state.value.server(serverId) == null) return
        repository.select(serverId)
        updateState { it.copy(selectedServerId = serverId) }
        checkCurrentServer()
    }

    /** Null once removed, otherwise what has to be done first. */
    fun removeServer(serverId: String): String? {
        val state = _state.value
        val server = state.server(serverId) ?: return null
        val projects = state.projects.filter { it.serverId == serverId }
        if (projects.isNotEmpty()) {
            return "${server.label} is used by ${projects.joinToString { it.name }}. Move these projects to another server or delete them first."
        }
        val session = serverSessionId(serverId)
        if (state.sessions[session]?.command?.running == true) return "Stop the command on ${server.label} first."
        repository.remove(serverId)
        val selected = repository.load().selectedId
        updateState {
            it.copy(
                servers = it.servers - server, connections = it.connections - serverId, sessions = it.sessions - session,
                selectedServerId = selected, pendingHostKeyFingerprint = it.pendingHostKeyFingerprint?.takeIf { _ -> it.pendingHostKeyServer?.id != serverId },
            )
        }
        clearPersistedSession(session)
        checkCurrentServer()
        return null
    }

    /** Signs in with a key from now on that was created on this phone. The sign-in used so far stays until the new one works. */
    fun createKey(serverId: String) {
        val profile = _state.value.server(serverId) ?: return
        if (_state.value.newKeys[serverId]?.state == CheckState.CHECKING) return
        fun show(status: ServiceStatus) = updateState { it.copy(newKeys = it.newKeys + (serverId to status)) }
        show(ServiceStatus(CheckState.CHECKING, "Creating the key, adding it on the server and signing in with it."))
        viewModelScope.launch {
            val problem = try {
                withContext(Dispatchers.IO) {
                    val secret = checkNotNull(repository.loadSecret(serverId)?.ifBlank { null }) { missingSshSecret(profile.authMode).detail.orEmpty() }
                    val key = NewSshKey.create("PocketDev ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())}")
                    key.use(profile, secret) { changed ->
                        check(repository.find(serverId) == profile) { "The server was edited meanwhile." }
                        repository.save(changed, key.privateKey)
                    }
                }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SshConnectException) {
                sshFailureStatus(error.kind, isVpnActive(getApplication()), System.currentTimeMillis(), error.publicKeyFingerprint)
            } catch (error: Exception) {
                ServiceStatus(CheckState.FAILED, error.message ?: "The key could not be created.", System.currentTimeMillis())
            }
            if (problem != null) return@launch show(problem)
            updateState { state -> state.copy(servers = state.servers.map { if (it.id == serverId) it.copy(authMode = AuthMode.PRIVATE_KEY) else it }) }
            show(ServiceStatus(CheckState.OK, "PocketDev signs in with it now. The way you signed in before still works on the server.", System.currentTimeMillis()))
            testSsh(serverId)
        }
    }

    private var editorTest: Job? = null

    fun openEditor(serverId: String?) {
        editorTest?.cancel()
        val current = _state.value.server(serverId)
        updateState {
            it.copy(
                editorOpen = true,
                editorServerId = current?.id,
                editorTestStatus = null,
                editorPendingFingerprint = null,
                editorTrustedFingerprint = null,
                editor = if (current == null) ProfileEditorState() else ProfileEditorState(
                    name = current.name,
                    host = current.host,
                    port = current.port.toString(),
                    username = current.username,
                    authMode = current.authMode,
                    loginShell = current.loginShell,
                    fish = current.fish,
                ),
            )
        }
    }

    fun closeEditor() {
        editorTest?.cancel()
        updateState {
            it.copy(
                editorOpen = false, editor = ProfileEditorState(), editorTestStatus = null,
                editorPendingFingerprint = null, editorTrustedFingerprint = null,
            )
        }
    }

    fun updateEditor(transform: (ProfileEditorState) -> ProfileEditorState) {
        val original = _state.value.editor
        val edited = transform(original).copy(error = null)
        if (edited == original) return
        editorTest?.cancel()
        val sameEndpoint = original.host.trim() == edited.host.trim() &&
            original.port.toIntOrNull() == edited.port.toIntOrNull()
        updateState {
            it.copy(
                editor = edited, editorTestStatus = null, editorPendingFingerprint = null,
                editorTrustedFingerprint = it.editorTrustedFingerprint.takeIf { sameEndpoint },
            )
        }
    }

    private fun PocketDevState.validatedEditorProfile(): SshProfile? {
        val problem = when {
            editor.host.isBlank() || editor.host.any(Char::isWhitespace) -> "Enter the host name or IP address without spaces."
            editor.username.isBlank() -> "Enter the username."
            editor.port.toIntOrNull() !in 1..65535 -> "The port must be between 1 and 65535."
            editor.secret.isBlank() && !keepsStoredSecret ->
                if (editor.authMode == AuthMode.PASSWORD) "Enter the password." else "Paste the private key."
            else -> null
        }
        if (problem != null) {
            updateState { it.copy(editor = it.editor.copy(error = problem)) }
            return null
        }
        val port = requireNotNull(editor.port.toIntOrNull())
        val previous = server(editorServerId)
        val existingFingerprint = previous
            ?.takeIf { it.host == editor.host.trim() && it.port == port }
            ?.hostKeySha256.orEmpty()
        return SshProfile(
            host = editor.host.trim(),
            port = port,
            username = editor.username.trim(),
            hostKeySha256 = existingFingerprint.ifBlank { editorTrustedFingerprint.orEmpty() },
            authMode = editor.authMode,
            loginShell = editor.loginShell,
            fish = editor.fish,
            id = previous?.id ?: if (servers.isEmpty()) DEFAULT_SERVER_ID else "server-${UUID.randomUUID()}",
            name = editor.name.trim(),
        )
    }

    fun testEditor() {
        val state = _state.value
        if (!state.editorOpen || state.editorTestStatus?.state == CheckState.CHECKING ||
            state.editorPendingFingerprint != null
        ) return
        val profile = state.validatedEditorProfile() ?: return
        val enteredSecret = state.editor.secret
        val keySource = if (enteredSecret.isBlank()) "the saved private key" else "the private key entered here"
        updateState { it.copy(editor = it.editor.copy(error = null), editorTestStatus = ServiceStatus(CheckState.CHECKING)) }
        editorTest = viewModelScope.launch {
            try {
                val secret = enteredSecret.ifBlank { repository.loadSecret(profile.id).orEmpty() }
                if (secret.isBlank()) {
                    updateState {
                        it.copy(editorTestStatus = missingSshSecret(profile.authMode))
                    }
                    return@launch
                }
                val result = withContext(Dispatchers.IO) { SshConnectionFactory.probe(profile, secret) }
                updateState {
                    when (result) {
                        is SshProbeResult.HostKey -> it.copy(
                            editorPendingFingerprint = result.fingerprint,
                            editorTestStatus = ServiceStatus(CheckState.UNCHECKED, "Confirm the server fingerprint to continue."),
                        )
                        is SshProbeResult.Authenticated -> it.copy(
                            editorTestStatus = ServiceStatus(
                                CheckState.OK,
                                detail = result.publicKeyFingerprint?.let { "Signed in using $keySource." },
                                checkedAtMs = System.currentTimeMillis(),
                                publicKeyFingerprint = result.publicKeyFingerprint,
                            ),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val status = sshFailureStatus(
                    sshFailureKind(error), isVpnActive(getApplication()), System.currentTimeMillis(),
                    (error as? SshConnectException)?.publicKeyFingerprint, keySource,
                )
                updateState { it.copy(editorTestStatus = status) }
            }
        }
    }

    fun trustEditorFingerprint() {
        val fingerprint = _state.value.editorPendingFingerprint ?: return
        updateState { it.copy(editorTrustedFingerprint = fingerprint, editorPendingFingerprint = null) }
        testEditor()
    }

    fun rejectEditorFingerprint() = updateState {
        it.copy(
            editorPendingFingerprint = null,
            editorTestStatus = ServiceStatus(CheckState.UNCHECKED, "Verify the fingerprint and test the connection again."),
        )
    }

    /** Save and immediately verify the connection. False when the entries need correction. */
    fun saveEditor(): Boolean {
        val state = _state.value
        val editor = state.editor
        val profile = state.validatedEditorProfile() ?: return false
        val previous = state.server(state.editorServerId)
        val sameAccount = previous != null && previous.sameAccount(profile)
        if (!sameAccount && state.sessionsOn(profile.id).values.any { it.command.running || it.artifact.downloading }) {
            updateState { it.copy(editor = it.editor.copy(error = "Wait for the running commands and downloads on this server first.")) }
            return false
        }
        runCatching { repository.save(profile, editor.secret.ifBlank { null }) }.onFailure {
            updateState { it.copy(editor = it.editor.copy(error = "Could not store the credentials securely on this device.")) }
            return false
        }
        editorTest?.cancel()
        updateState {
            val known = previous != null
            val servers = if (known) it.servers.map { server -> if (server.id == profile.id) profile else server } else it.servers + profile
            val updated = it.copy(servers = servers, selectedServerId = it.selectedServerId ?: profile.id)
            // Directories, branches and APKs seen on one server mean nothing on another.
            val affected = if (sameAccount) emptySet() else updated.sessionsOn(profile.id).keys
            val sessions = updated.sessions.mapValues { (tabId, session) ->
                val projectId = it.tabSelection.tabs.firstOrNull { tab -> tab.id == tabId }?.projectId
                if (tabId !in affected) session else session.copy(
                    workingDirectory = it.projects.firstOrNull { project -> project.id == projectId }?.remotePath,
                    gitBranch = null, artifact = ArtifactDownloadState(), workflow = null,
                )
            } + if (known) emptyMap() else mapOf(serverSessionId(profile.id) to ProjectSessionState())
            updated.copy(
                sessions = sessions,
                project = displayProject(it.projects.firstOrNull { project -> project.id == it.tabSelection.activeTab?.projectId }, sessions, it.activeTabId),
                connections = it.connections + (profile.id to ServerConnection(hasSecret = !repository.loadSecret(profile.id).isNullOrBlank())),
                editorOpen = false,
                editorServerId = profile.id,
                editor = editor.copy(secret = "", error = null),
                editorTestStatus = null,
                editorPendingFingerprint = null,
                editorTrustedFingerprint = null,
            )
        }
        if (!sameAccount) _state.value.sessionsOn(profile.id).forEach(::persistSession)
        testSsh(profile.id)
        return true
    }

    fun openProjectEditor(projectId: String? = _state.value.project?.id) {
        val activeId = projectId
        val current = _state.value.projects.firstOrNull { it.id == activeId } ?: _state.value.project
        if (current == null) {
            openNewProjectEditor()
            return
        }
        updateState {
            it.copy(
                projectEditorOpen = true,
                projectEditorId = current.id,
                projectEditor = ProjectEditorState(
                    name = current.name,
                    remotePath = current.remotePath,
                    testCommand = current.testCommand,
                    buildCommand = current.buildCommand,
                    githubRepository = current.githubRepository,
                    provider = current.provider,
                    serverId = current.serverId,
                    apkPath = current.apkPath,
                    webPage = current.webPage,
                    serverUpdate = current.serverUpdate,
                    appFolder = current.appFolder,
                    actionProfileId = current.actionProfileId,
                    actions = runCatching { ProjectCommandBuilder.configuredActions(current, it.actionProfiles) }.getOrDefault(emptyList()),
                ),
            )
        }
    }


    fun checkProjectReadiness(projectId: String) {
        val state = _state.value
        val project = state.projects.firstOrNull { it.id == projectId } ?: return
        if (project.provider != GitProvider.GitHub || project.githubRepository.isBlank()) return
        val profile = state.server(project.serverId)
        val secret = profile?.let { repository.loadSecret(it.id) }
        if (profile == null || secret.isNullOrBlank()) {
            updateState { it.copy(projectReadiness = it.projectReadiness + (projectId to ProjectReadiness())) }
            return
        }
        if (state.projectReadiness[projectId]?.checking == true) return
        updateState { it.copy(projectReadiness = it.projectReadiness + (projectId to ProjectReadiness(checking = true))) }
        viewModelScope.launch {
            val result = try {
                withTimeoutOrNull(30_000) {
                    var output = ""
                    var completed = false
                    executor.execute(
                        profile, secret, ProjectReadiness.command(project),
                        commandId = "readiness-${UUID.randomUUID()}", interactiveSudo = false,
                    ).trackConnection(profile).collect { event ->
                        when (event) {
                            is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) output += event.text
                            is CommandEvent.Completed -> completed = event.exitCode == 0
                            else -> Unit
                        }
                    }
                    if (completed) ProjectReadiness.parse(output) else ProjectReadiness()
                } ?: ProjectReadiness()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ProjectReadiness()
            }
            updateState {
                // Results belong to the exact project and server that were checked.
                if (it.projects.firstOrNull { p -> p.id == projectId } != project || it.server(profile.id) != profile) {
                    it.copy(projectReadiness = it.projectReadiness - projectId)
                } else it.copy(projectReadiness = it.projectReadiness + (projectId to result))
            }
        }
    }

    fun openQuickImport() = updateState { it.copy(quickImportOpen = true, quickImportProblem = null) }

    fun closeQuickImport() {
        if (!_state.value.quickImportBusy) updateState { it.copy(quickImportOpen = false, quickImportProblem = null) }
    }

    fun saveRepositories(settings: RepositorySettings, token: String? = null) {
        val config = settings.forgejo
        providerStore.save(settings)
        when {
            config != null && token != null -> providerStore.saveToken(config, token)
            config?.base != _state.value.repositories.forgejo?.base -> providerStore.removeToken()
        }
        val hasToken = config != null && providerStore.token(config) != null
        updateState {
            it.copy(repositories = settings, hasForgejoToken = hasToken, forgejoStatus = initialForgejoStatus(config, hasToken))
        }
        if (hasToken) testForgejo()
    }

    fun importRepository(input: String, provider: GitProvider, serverId: String? = _state.value.profile?.id) {
        if (_state.value.quickImportBusy) return
        val (repo, command) = runCatching {
            val endpoint = _state.value.repositories.endpoint(provider)
            val name = endpoint.parse(input)
            name to QuickImport.command(endpoint, name)
        }.getOrElse { error ->
            updateState { it.copy(quickImportProblem = ImportProblem(error.message.orEmpty())) }
            return
        }
        val profile = _state.value.server(serverId)
        val secret = profile?.let { repository.loadSecret(it.id) }
        if (profile == null || secret.isNullOrBlank()) {
            updateState { it.copy(quickImportProblem = ImportProblem("Configure an SSH server first.")) }
            return
        }
        updateState { it.copy(quickImportBusy = true, quickImportProblem = null) }
        viewModelScope.launch {
            var output = ""
            var errors = ""
            var exitCode: Int? = null
            var failure: String? = null
            val commandId = "quick-import"
            try {
                executor.execute(profile = profile, secret = secret, command = GitSshAgent.wrap(command), commandId = commandId).trackConnection(profile).collect { event ->
                    when (event) {
                        is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) output += event.text else errors += event.text
                        is CommandEvent.Completed -> exitCode = event.exitCode
                        is CommandEvent.ConnectionFailed -> failure = event.message
                        is CommandEvent.HostKeyTrustRequired -> failure = "Check the server under Servers and confirm its host key first."
                        else -> Unit
                    }
                }
                val path = output.lineSequence().firstOrNull { it.startsWith("POCKETDEV_IMPORT_OK:") }
                    ?.removePrefix("POCKETDEV_IMPORT_OK:")?.trim()
                if (failure == null && exitCode == 0 && path != null && path.startsWith("/")) {
                    val existing = _state.value.projects.firstOrNull {
                        it.serverId == profile.id && it.provider == provider && it.githubRepository.equals(repo, ignoreCase = true) && it.remotePath == path
                    }
                    if (existing != null) {
                        selectProject(existing.id)
                        updateState { it.copy(quickImportOpen = false, quickImportBusy = false, quickImportProblem = null) }
                        return@launch
                    }
                    val project = ProjectConfig(
                        provider = provider, serverId = profile.id,
                        name = repo.substringAfter('/'), remotePath = path,
                        githubRepository = repo, testCommand = "(cd android && ./gradlew test)",
                        buildCommand = "(cd android && ./gradlew assembleDebug)",
                        actionProfileId = if (output.lineSequence().any { it.trim() == QuickImport.GRADLE_MARKER }) ActionProfileTemplates.android.id
                            else ActionProfileTemplates.generic.id,
                    )
                    val collection = projectRepository.upsert(project, makeActive = true)
                    val tabs = _state.value.tabSelection.add(collection.activeProject!!.id, "tab-${UUID.randomUUID()}")
                    updateState {
                        val sessions = ensureSessions(collection.projects, it.sessions, tabs)
                        it.copy(projects = collection.projects, tabSelection = tabs,
                            project = displayProject(collection.activeProject, sessions, tabs.activeTabId),
                            sessions = sessions, quickImportOpen = false,
                            quickImportBusy = false, quickImportProblem = null)
                    }
                    persistTabs(tabs)
                    tabs.activeTabId?.let(::refreshGitBranch)
                } else {
                    val problem = when {
                        output.contains("POCKETDEV_IMPORT_CONFLICT") -> ImportProblem("The Projects folder already contains a different checkout. Use Advanced to select another location.")
                        failure != null -> ImportProblem(failure!!)
                        exitCode == 23 -> QuickImport.problem(provider, repo, output, errors)
                        else -> ImportProblem("Could not import repository (exit $exitCode). Check origin and server access.")
                    }
                    updateState { it.copy(quickImportBusy = false, quickImportProblem = problem) }
                }
            } catch (error: Exception) {
                updateState { it.copy(quickImportBusy = false, quickImportProblem = ImportProblem(error.message ?: "Import failed.")) }
            }
        }
    }

    fun openNewProjectEditor(provider: GitProvider = _state.value.repositories.defaultProvider) = updateState {
        it.copy(
            projectEditorOpen = true,
            projectEditorId = null,
            projectEditor = ProjectEditorState(provider = provider, serverId = it.profile?.id ?: DEFAULT_SERVER_ID),
        )
    }

    fun closeProjectEditor() = updateState { it.copy(projectEditorOpen = false) }

    fun updateProjectEditor(transform: (ProjectEditorState) -> ProjectEditorState) =
        updateState { it.copy(projectEditor = transform(it.projectEditor).copy(error = null)) }

    fun selectActionProfile(profileId: String) {
        val state = _state.value
        val editor = state.projectEditor
        val project = ProjectConfig("", "/tmp", editor.testCommand, editor.buildCommand, actionProfileId = profileId)
        val actions = runCatching { ProjectCommandBuilder.configuredActions(project, state.actionProfiles) }.getOrElse { return }
        updateProjectEditor { it.copy(actionProfileId = profileId, actions = actions) }
    }

    fun saveActionProfile(name: String, replace: Boolean) {
        val state = _state.value
        val editor = state.projectEditor
        runCatching {
            require(name.isNotBlank()) { "Profile name is required" }
            val source = state.actionProfiles.firstOrNull { it.id == editor.actionProfileId }
                ?: error("Select an available action profile")
            require(!replace || ActionProfileTemplates.find(source.id) == null) { "Copy a built-in profile before editing it" }
            editor.actions.forEach(ActionProfileResolver::validate)
            val saved = ActionProfile(
                id = if (replace) source.id else "profile-${UUID.randomUUID()}",
                name = name.trim(), actions = editor.actions, supportsApk = source.supportsApk,
            )
            val profiles = actionProfileRepository.upsert(saved)
            updateState {
                it.copy(actionProfiles = profiles, projectEditor = editor.copy(actionProfileId = saved.id, error = null))
            }
        }.onFailure { error -> updateState { it.copy(projectEditor = it.projectEditor.copy(error = error.message)) } }
    }

    private fun saveFailureMessage(error: Throwable): String =
        error.message?.takeIf(String::isNotBlank) ?: "Could not save project. Please try again."

    fun saveProjectEditor() {
        val state = _state.value
        val editor = state.projectEditor
        val previous = state.projects.firstOrNull { it.id == state.projectEditorId }
        val projectTabs = state.tabSelection.tabs.filter { it.projectId == state.projectEditorId }
        if (projectTabs.any { tab ->
            state.sessions[tab.id]?.let { it.command.running || it.artifact.downloading } == true
        }) {
            updateState { it.copy(projectEditor = editor.copy(error = "Wait for this project's command or download to finish before saving.")) }
            return
        }
        val project = runCatching {
            state.repositories.endpoint(editor.provider)
            editor.toProject(state.projectEditorId.orEmpty(), state.actionProfiles, previous?.commandFavorites.orEmpty())
        }.getOrElse { error ->
            updateState { it.copy(projectEditor = editor.copy(error = error.message)) }
            return
        }
        val collection = runCatching { projectRepository.upsert(project, makeActive = true) }.getOrElse { error ->
            updateState { it.copy(projectEditor = editor.copy(error = saveFailureMessage(error))) }
            return
        }
        val existingTab = _state.value.tabSelection.tabFor(collection.activeProject!!.id)
        val tabs = if (existingTab != null) _state.value.tabSelection.select(existingTab.id)
            // Editing does not open a project.
            else if (previous != null) _state.value.tabSelection
            else _state.value.tabSelection.add(collection.activeProject!!.id, "tab-${UUID.randomUUID()}")
        updateState {
            var sessions = ensureSessions(collection.projects, it.sessions, tabs)
            // A failure from the old repository must not become a draft for the new one.
            if (previous != null && (previous.provider != project.provider ||
                    previous.githubRepository != project.githubRepository)) {
                projectTabs.forEach { tab ->
                    sessions[tab.id]?.let { session ->
                        val updated = session.copy(command = session.command.copy(exitCode = null))
                        sessions = sessions + (tab.id to updated)
                    }
                }
            }
            if (previous != null && (previous.remotePath != project.remotePath || previous.serverId != project.serverId)) {
                tabs.tabs.filter { tab -> tab.projectId == project.id }.forEach { tab ->
                    sessions[tab.id]?.let { session ->
                        sessions = sessions + (tab.id to session.copy(workingDirectory = project.remotePath, gitBranch = null, artifact = ArtifactDownloadState(), workflow = null))
                    }
                }
            }
            it.copy(
                projects = collection.projects, tabSelection = tabs,
                project = displayProject(collection.projects.firstOrNull { saved -> saved.id == tabs.activeTab?.projectId }, sessions, tabs.activeTabId),
                sessions = sessions,
                projectEditorOpen = false,
                projectEditorId = null,
            )
        }
        persistTabs(tabs)
        tabs.tabs.filter { it.projectId == collection.activeProjectId }.forEach { tab ->
            _state.value.sessions[tab.id]?.let { persistSession(tab.id, it) }
        }
        checkCurrentServer()
    }

    fun selectProject(projectId: String) {
        val state = _state.value
        val tab = state.tabSelection.tabFor(projectId)
        if (tab != null) selectTab(tab.id) else openTab(projectId)
    }

    fun openTab(projectId: String) {
        if (_state.value.projects.none { it.id == projectId }) return
        val collection = projectRepository.setActive(projectId)
        val next = _state.value.tabSelection.add(projectId, "tab-${UUID.randomUUID()}")
        updateState {
            val sessions = ensureSessions(collection.projects, it.sessions, next)
            it.copy(
                projects = collection.projects, tabSelection = next,
                project = displayProject(collection.activeProject, sessions, next.activeTabId),
                sessions = sessions,
            )
        }
        persistTabs(next)
        checkCurrentServer()
    }

    fun renameTab(tabId: String, title: String) {
        if (_state.value.tabSelection.tabs.none { it.id == tabId }) return
        val next = _state.value.tabSelection.rename(tabId, title)
        updateState { it.copy(tabSelection = next) }
        persistTabs(next)
    }

    fun selectTab(tabId: String) {
        val tab = _state.value.tabSelection.tabs.firstOrNull { it.id == tabId } ?: return
        val collection = projectRepository.setActive(tab.projectId)
        val next = _state.value.tabSelection.select(tabId)
        updateState {
            it.copy(
                projects = collection.projects, tabSelection = next,
                project = displayProject(collection.activeProject, it.sessions, tabId),
            )
        }
        persistTabs(next)
        checkCurrentServer()
    }

    fun closeTab(tabId: String) {
        val state = _state.value
        val current = state.sessions[tabId]
        if (current?.command?.running == true || current?.artifact?.downloading == true ||
            state.pendingProjectCreate?.tabId == tabId || state.pendingHostKeyProjectId == tabId
        ) return
        val next = state.tabSelection.close(tabId)
        if (next == state.tabSelection) return
        val activeProject = state.projects.firstOrNull { it.id == next.activeTab?.projectId }
        if (activeProject != null) projectRepository.setActive(activeProject.id)
        updateState {
            it.copy(
                tabSelection = next, sessions = it.sessions - tabId,
                project = displayProject(activeProject, it.sessions - tabId, next.activeTabId),
            )
        }
        clearPersistedSession(tabId)
        persistTabs(next, opened = false)
        checkCurrentServer()
    }

    fun deleteEditedProject() {
        val projectId = _state.value.run { projectEditorId.takeIf { projectEditorOpen } } ?: _state.value.project?.id ?: return
        val projectTabs = _state.value.tabSelection.tabs.filter { it.projectId == projectId }
        if (projectTabs.any { tab ->
            _state.value.sessions[tab.id]?.let { it.command.running || it.artifact.downloading } == true
        }) {
            updateState { it.copy(projectEditor = it.projectEditor.copy(error = "Stop the command or wait for the download before deleting this project.")) }
            return
        }
        val collection = runCatching { projectRepository.delete(projectId) }.getOrElse { error ->
            updateState { it.copy(projectEditor = it.projectEditor.copy(error = saveFailureMessage(error))) }
            return
        }
        val tabs = _state.value.tabSelection.retainProjects(collection.projects.map { it.id }.toSet())
        updateState {
            val sessions = ensureSessions(collection.projects, it.sessions, tabs)
            it.copy(
                projects = collection.projects, tabSelection = tabs,
                project = displayProject(collection.projects.firstOrNull { project -> project.id == tabs.activeTab?.projectId }, sessions, tabs.activeTabId),
                sessions = sessions,
                projectEditorOpen = false,
                projectEditorId = null,
                pendingProjectCreate = it.pendingProjectCreate?.takeUnless { request -> request.projectId == projectId },
            )
        }
        projectTabs.forEach { clearPersistedSession(it.id) }
        apkEvidence.delete(projectId)
        testSelectionStore.delete(projectId)
        serverUpdateStore.delete(projectId)
        CheckRunStore(getApplication()).delete(projectId)
        AcceptanceStore(getApplication()).delete(projectId)
        persistTabs(tabs, opened = false)
        checkCurrentServer()
    }

    fun prepareProjectAction(actionId: String): Boolean {
        val activeId = _state.value.project?.id ?: return false
        val tabId = _state.value.activeTabId ?: return false
        val project = _state.value.projects.firstOrNull { it.id == activeId } ?: return false
        if (_state.value.sessions[tabId]?.command?.running == true) return false
        val command = runCatching { ProjectCommandBuilder.command(project, actionId, _state.value.actionProfiles) }
            .getOrElse { error ->
                updateSession(tabId) { session ->
                    session.copy(command = session.command.copy(connectionError = error.message ?: "Project action is not configured."))
                }
                return false
            }
        updateSession(tabId) { session ->
            session.copy(
                workingDirectory = project.remotePath, command = session.command.copy(command = command),
                projectAction = true,
                findsGradle = GradleWrapper.isDefaultAction(actionId, command),
                needsAndroidSdk = actionId in setOf("test", "build") &&
                    _state.value.actionProfiles.firstOrNull { it.id == project.actionProfileId }?.supportsApk == true,
            )
        }
        return true
    }

    fun dismissApkChoices() = updateState {
        it.copy(pendingApkChoices = emptyList(), pendingApkTabId = null)
    }

    fun chooseApk(path: String) {
        val state = _state.value
        val tabId = state.pendingApkTabId ?: return
        if (tabId != state.activeTabId || path !in state.pendingApkChoices) return
        val project = state.tabSelection.activeTab?.projectId ?: return
        // Keep the choices open so the same APK can be chosen again once storage allows it.
        if (!selectApp(project, path)) return
        dismissApkChoices()
        if (state.pendingApkResumesWorkflow) getApk() else downloadLatestApk()
    }

    /** Remembers which APK of a project is meant. False if that is not possible now; the active tab then says why. */
    fun selectApp(projectId: String, path: String): Boolean {
        val state = _state.value
        val project = state.projects.firstOrNull { it.id == projectId } ?: return false
        if (project.apkPath == path) return true
        fun refuse(message: String): Boolean {
            state.activeTabId?.let { tabId -> updateSession(tabId) { it.copy(artifact = it.artifact.copy(error = message)) } }
            return false
        }
        val tabs = state.tabSelection.tabs.filter { it.projectId == projectId }
        if (tabs.any { tab -> state.sessions[tab.id]?.let { it.artifact.downloading || it.workflow?.running == true } == true }) {
            return refuse("Wait until Get APK has finished in this project.")
        }
        ApkArtifactPath.validateOptional(path)
        // Older evidence names only one package, which belongs to the app that was chosen until now.
        state.servers.firstOrNull { it.id == project.serverId }?.let { server -> apkEvidence.save(server, project, apkEvidence.load(server, project)) }
        val collection = runCatching { projectRepository.upsert(project.copy(apkPath = path), makeActive = false) }
            .getOrElse { return refuse(saveFailureMessage(it)) }
        updateState {
            it.copy(
                projects = collection.projects,
                project = it.project?.takeIf { current -> current.id == projectId }?.copy(apkPath = path) ?: it.project,
            )
        }
        // What was fetched belongs to the other app.
        tabs.forEach { tab -> updateSession(tab.id) { it.copy(command = it.withoutWorkflowCommand(), artifact = ArtifactDownloadState(), workflow = null) } }
        return true
    }

    private class ApkTarget(val profile: SshProfile, val secret: String, val project: ProjectConfig, val tabId: String)

    /** The active Android project if an APK can be fetched now; otherwise the reason is shown. */
    private fun apkTarget(anyProject: Boolean = false): ApkTarget? {
        val state = _state.value
        val profile = state.profile ?: return null
        val project = state.projects.firstOrNull { it.id == state.project?.id } ?: return null
        if (!anyProject && !runCatching { ProjectCommandBuilder.actionProfile(project, state.actionProfiles).supportsApk }.getOrDefault(false)) return null
        val tabId = state.activeTabId ?: return null
        if (state.sessions[tabId]?.artifact?.downloading == true) return null
        val secret = repository.loadSecret(profile.id)
        val problem = when {
            secret.isNullOrBlank() -> "No authentication secret is stored."
            profile.hostKeySha256.isBlank() -> "Trust the SSH server before downloading artifacts."
            else -> return ApkTarget(profile, secret, project, tabId)
        }
        updateSession(tabId) { it.copy(artifact = it.artifact.copy(error = problem)) }
        return null
    }

    /** Downloads what is on the server without checking or building anything. */
    fun downloadLatestApk() {
        val target = apkTarget() ?: return
        if (!free(target)) return
        viewModelScope.launch {
            runCatching { retrieveApk(target, target.project) }.onFailure { error ->
                if (error is MultipleApkCandidatesException) offerApks(target, error, resumesWorkflow = false)
                updateSession(target.tabId) {
                    it.copy(artifact = ArtifactDownloadState(error = error.message ?: error::class.java.simpleName))
                }
            }
        }
    }

    private fun offerApks(target: ApkTarget, choice: MultipleApkCandidatesException, resumesWorkflow: Boolean) {
        if (_state.value.activeTabId != target.tabId) return
        updateState {
            it.copy(pendingApkChoices = choice.candidates, pendingApkTabId = target.tabId, pendingApkResumesWorkflow = resumesWorkflow)
        }
    }

    private suspend fun retrieveApk(target: ApkTarget, project: ProjectConfig, expectedSha256: String? = null) {
        updateSession(target.tabId) {
            it.copy(command = it.command.copy(running = false), artifact = ArtifactDownloadState(downloading = true))
        }
        val downloaded = artifactRetriever.downloadLatestApk(
            profile = target.profile,
            secret = target.secret,
            project = project,
            destinationDir = File(getApplication<Application>().cacheDir, "artifacts/${target.tabId}"),
            expectedSha256 = expectedSha256,
        )
        withContext(Dispatchers.IO) { InstalledPackage.nameOf(getApplication(), downloaded.localFile) }?.let { name ->
            apkEvidence.save(target.profile, target.project, apkEvidence.load(target.profile, target.project).withPackage(downloaded.path, name))
        }
        updateSession(target.tabId) {
            it.copy(
                artifact = ArtifactDownloadState(
                    remotePath = downloaded.remotePath,
                    localPath = downloaded.localFile.absolutePath,
                    sizeBytes = downloaded.sizeBytes,
                    sha256 = downloaded.sha256,
                ),
            )
        }
    }

    /** Checks for changes, tests, builds and downloads. Stages with a valid earlier result are not repeated. */
    fun getApk() {
        val projectId = _state.value.project?.id ?: return
        if (projectId in _state.value.apkRecoveries) recoverApk() else runWorkflow(buildApk = true)
    }

    /** The same button reconnects, or explicitly dismisses an unavailable identity. It never starts a replacement. */
    private fun recoverApk() {
        val state = _state.value
        val project = state.projects.firstOrNull { it.id == state.project?.id } ?: return
        val saved = state.apkRecoveries[project.id] ?: return
        if (state.tabSelection.tabs.any { it.projectId == project.id && state.sessions[it.id]?.command?.running == true }) return
        val valid = recoveryMatches(state, project, saved)
        if (saved.problem != null) {
            apkRecovery.save(project.id, null)
            updateState { it.copy(apkRecoveries = it.apkRecoveries - project.id) }
            return
        }
        if (!valid || saved.checkpoint == null) {
            updateState { it.copy(apkRecoveries = it.apkRecoveries + (project.id to saved.copy(problem = RECOVERY_CHANGED))) }
            return
        }
        runWorkflow(buildApk = true, recovery = saved.checkpoint)
    }

    private fun recoveryMatches(state: PocketDevState, project: ProjectConfig, saved: ApkRecovery): Boolean {
        val profile = state.servers.firstOrNull { it.id == project.serverId } ?: return false
        return saved.place == ApkRecoveryStore.place(profile, project) && saved.configuration == recoveryConfiguration(state, profile, project)
    }

    private fun recoveryConfiguration(state: PocketDevState, profile: SshProfile, project: ProjectConfig): String {
        val actions = runCatching { ProjectCommandBuilder.availableActions(project, state.actionProfiles) }.getOrDefault(emptyList())
        return apkIdentity(project.apkPath, project.appFolder, profile.loginShell.toString(), profile.fish.toString(),
            *actions.filter { it.id in setOf("test", "build") }.flatMap { listOf(it.id, it.command.trim()) }.toTypedArray(),
            *state.selectedTests(project).flatMap { listOf(it.key, it.value) }.toTypedArray())
    }

    /** Shows the tests of the active project. They are read from its files on the server each time. */
    fun openTests() {
        val target = apkTarget(anyProject = true) ?: return
        val project = target.project
        updateState { it.copy(testChoice = TestChoice(project.id)) }
        viewModelScope.launch {
            val result = RemoteSteps(executor, target.profile, target.secret, "tests-${target.tabId}") { it.trackConnection(target.profile) }.probe(TestCatalog.scan(project.remotePath))
            updateState { state ->
                if (state.testChoice?.projectId != project.id) return@updateState state
                val actions = runCatching { ProjectCommandBuilder.availableActions(project, state.actionProfiles) }.getOrDefault(emptyList())
                val own = listOf("test", "build").mapNotNull { id -> actions.firstOrNull { it.id == id }?.command?.trim() }
                val catalog = if (result.exitCode != 0) TestCatalog(emptyList(), result.errors.trim().lines().last().ifEmpty { "The tests could not be read." })
                    else TestCatalog.parse(result.output, state.hasTestCommand(project), own)
                state.copy(testChoice = TestChoice(project.id, catalog.options.takeIf { it.isNotEmpty() || catalog.problem == null }, catalog.problem))
            }
        }
    }

    fun toggleTest(option: TestOption) {
        val state = _state.value
        val choice = state.testChoice ?: return
        val project = state.projects.firstOrNull { it.id == choice.projectId } ?: return
        val before = state.selectedTests(project)
        val chosen = if (option.id in before) before - option.id else before + (option.id to option.name)
        // In the order of the list. What this branch does not have is kept for the others.
        val options = choice.options.orEmpty()
        val sorted = options.filter { it.id in chosen }.associate { it.id to it.name } + chosen.filterKeys { id -> options.none { it.id == id } }
        testSelectionStore.save(project.id, sorted)
        updateState { it.copy(testSelections = it.testSelections + (project.id to sorted)) }
    }

    fun closeTests() = updateState { it.copy(testChoice = null) }

    /** Runs the chosen tests without building. */
    fun runTests() {
        closeTests()
        runWorkflow(buildApk = false)
    }

    private fun runWorkflow(buildApk: Boolean, recovery: ApkCheckpoint? = null) {
        val target = apkTarget(anyProject = !buildApk) ?: return
        val state = _state.value
        fun fail(message: String) = updateSession(target.tabId) { it.copy(artifact = it.artifact.copy(error = message)) }
        if (recovery == null && !free(target)) return
        if (recovery != null && state.sessions[target.tabId]?.command?.running == true) return
        val actions = runCatching { ProjectCommandBuilder.availableActions(target.project, state.actionProfiles) }
            .getOrElse { return fail(it.message ?: "Project action is not configured.") }
        fun action(id: String) = actions.firstOrNull { it.id == id }?.command?.trim()
            ?.let { WorkflowAction(it, GradleWrapper.isDefaultAction(id, it)) }

        val tests = state.selectedTests(target.project)
        val runner = ApkWorkflowRunner(target.project.remotePath, target.project.apkPath, action("test"), action("build"), workflowHost(target, recoverable = buildApk), tests, buildApk, target.project.appFolder, recovery)
        updateState { it.copy(apkRecoveries = it.apkRecoveries - target.project.id) }
        launchWorkflow(target, ApkWorkflow.of(tests, buildApk), keepsApk = !buildApk, gradle = { it.copy(gradleMissing = runner.gradleMissing, blockedWrapper = runner.blockedWrapper) }) { runner.run() }
    }

    /** Only one workflow at a time may use a checkout. */
    private fun free(target: ApkTarget): Boolean {
        val state = _state.value
        if (state.sessions[target.tabId]?.command?.running == true) return false
        if (target.project.id in state.apkRecoveries) {
            updateSession(target.tabId) { it.copy(artifact = it.artifact.copy(error = "Reconnect the interrupted Get APK first.")) }
            return false
        }
        val busyElsewhere = state.tabSelection.tabs.any { tab ->
            tab.id != target.tabId && tab.projectId == target.project.id && state.sessions[tab.id]?.let { it.workflow?.running == true && (it.command.running || it.artifact.downloading) } == true
        }
        if (busyElsewhere) updateSession(target.tabId) { it.copy(artifact = it.artifact.copy(error = "Tests, Get APK or Update server are already running in another tab of this project.")) }
        return !busyElsewhere
    }

    private fun launchWorkflow(target: ApkTarget, workflow: ApkWorkflow, keepsApk: Boolean, gradle: (ProjectSessionState) -> ProjectSessionState = { it }, run: suspend () -> Unit) {
        val tabId = target.tabId
        updateSession(tabId) {
            it.copy(
                run = it.run + 1, workingDirectory = target.project.remotePath, findsGradle = false, needsAndroidSdk = false, gradleMissing = false, blockedWrapper = null,
                command = it.withoutWorkflowCommand().started().copy(executedCommand = null),
                artifact = if (keepsApk) it.artifact.copy(error = null) else ArtifactDownloadState(), workflow = workflow,
            )
        }
        viewModelScope.launch {
            try {
                run()
            } catch (choice: MultipleApkCandidatesException) {
                offerApks(target, choice, resumesWorkflow = true)
            } finally {
                updateSession(tabId) {
                    gradle(it.copy(command = it.command.copy(running = false), artifact = it.artifact.copy(downloading = false)))
                }
            }
            val pending = apkRecovery.load()[target.project.id]
            if (pending != null) updateState { it.copy(apkRecoveries = it.apkRecoveries + (target.project.id to pending)) }
            refreshGitKeyStatus(target.profile.id)
            refreshGitBranch(tabId)
        }
    }

    /** Updates the checkout and then the part of the active project that runs on the server. */
    fun updateServer() {
        val target = apkTarget(anyProject = true) ?: return
        val command = target.project.serverUpdate.ifBlank { ServerUpdateRunner.SCRIPT_COMMAND }
        if (!free(target)) return
        val runner = ServerUpdateRunner(target.project.remotePath, command, workflowHost(target)) { serverUpdateStore.save(target.profile, target.project, it) }
        launchWorkflow(target, ApkWorkflow.serverUpdate(), keepsApk = true) { runner.run() }
    }

    /** Restarts the part on the server from the checkout as it is. Nothing is pulled and no other version is remembered. */
    fun prepareServerRestart(): Boolean {
        val target = apkTarget(anyProject = true) ?: return false
        return free(target) && prepareProjectHome(ServerUpdateRunner.RESTART_COMMAND)
    }

    fun updateServerFor(projectId: String) {
        selectProject(projectId)
        updateServer()
    }

    /** Makes the Gradle wrapper executable for good. The command field keeps what it held. */
    fun fixWrapper() {
        val tabId = _state.value.activeTabId ?: return
        val project = _state.value.project ?: return
        val before = _state.value.sessions[tabId] ?: return
        val wrapper = before.blockedWrapper ?: return
        if (before.command.running) return
        updateSession(tabId) {
            it.copy(
                workingDirectory = project.remotePath, command = it.command.copy(command = GradleWrapper.fixCommand(wrapper)),
                projectAction = true, findsGradle = false, needsAndroidSdk = false,
            )
        }
        runCommandFor(tabId)
        viewModelScope.launch {
            val ended = _state.map { it.sessions[tabId] }.first { it?.command?.running != true } ?: return@launch
            updateSession(tabId) {
                it.copy(
                    command = it.command.copy(command = before.command.command), projectAction = before.projectAction,
                    findsGradle = before.findsGradle, needsAndroidSdk = before.needsAndroidSdk,
                    blockedWrapper = wrapper.takeUnless { ended.command.exitCode == 0 },
                )
            }
        }
    }

    /** Turns a project that is no Android app into a general one: Get APK and the default Test and Build disappear. */
    fun useWithoutAndroid() {
        if (_state.value.project?.actionProfileId != ActionProfileTemplates.android.id) return
        changeActions { project ->
            project.copy(
                actionProfileId = ActionProfileTemplates.generic.id,
                customActions = project.customActions.filterNot { GradleWrapper.isDefaultAction(it.id, it.command.trim()) },
            )
        }
    }

    /** Sets what builds the app as Test and Build. Nothing runs yet. Returns the project if it was changed. */
    fun setUpScriptApp(app: ScriptApp): String? = if (_state.value.project?.let(app::fits) == true) changeActions(app::configure) else null

    /** Saves other actions for the open project. What its tabs show about missing Gradle files is then outdated. */
    private fun changeActions(change: (ProjectConfig) -> ProjectConfig): String? {
        val state = _state.value
        val tabId = state.activeTabId ?: return null
        val project = state.projects.firstOrNull { it.id == state.project?.id } ?: return null
        val busy = state.tabSelection.tabs.any { tab ->
            tab.projectId == project.id && state.sessions[tab.id]?.let { it.command.running || it.artifact.downloading } == true
        }
        fun fail(message: String): String? {
            updateSession(tabId) { it.copy(artifact = it.artifact.copy(error = message)) }
            return null
        }
        if (busy) return fail("Wait for this project's command or download to finish.")
        val changed = change(project)
        val collection = runCatching { projectRepository.upsert(changed, makeActive = false) }.getOrElse { return fail(saveFailureMessage(it)) }
        updateState {
            it.copy(
                projects = collection.projects,
                project = it.project?.takeIf { current -> current.id == project.id }
                    ?.copy(
                        actionProfileId = changed.actionProfileId, customActions = changed.customActions, apkPath = changed.apkPath,
                        testCommand = changed.testCommand, buildCommand = changed.buildCommand,
                    ) ?: it.project,
            )
        }
        state.tabSelection.tabs.filter { it.projectId == project.id }.forEach { tab ->
            updateSession(tab.id) {
                if (!it.gradleMissing) it.copy(workflow = null)
                else it.copy(workflow = null, gradleMissing = false, findsGradle = false, needsAndroidSdk = false, command = CommandUiState(command = ""))
            }
        }
        return project.id
    }

    /** Opens the project and starts Get APK, unless its commands ask for a confirmation in the workspace first. */
    fun getApkFor(projectId: String, app: ApkApp? = null) {
        selectProject(projectId)
        if (projectId in _state.value.apkRecoveries) { getApk(); return }
        if (app != null && !selectApp(projectId, app.path.orEmpty())) return
        val state = _state.value
        val project = state.projects.firstOrNull { it.id == projectId } ?: return
        val steps = runCatching { ProjectCommandBuilder.availableActions(project, state.actionProfiles) }.getOrDefault(emptyList())
        if (steps.none { it.id in setOf("test", "build") && it.requiresConfirmation }) getApk()
    }

    private fun workflowHost(target: ApkTarget, recoverable: Boolean = false) = object : ApkWorkflowHost {
        private val tabId = target.tabId
        private val configuration = recoveryConfiguration(_state.value, target.profile, target.project)

        private val steps = RemoteSteps(executor, target.profile, target.secret, tabId) { it.trackConnection(target.profile) }

        override suspend fun probe(script: String) = steps.probe(script)

        override suspend fun execute(command: String, preparation: String, shown: String): RemoteResult = run(command, preparation, shown)

        override fun checkpoint(checkpoint: ApkCheckpoint?) {
            if (recoverable) apkRecovery.save(target.project.id, checkpoint?.let {
                ApkRecovery(ApkRecoveryStore.place(target.profile, target.project), configuration, it)
            })
        }

        override suspend fun executeOwned(command: String, preparation: String, shown: String, job: ApkCheckpoint, resume: Boolean) =
            run(command, preparation, shown, job, resume)

        private suspend fun run(command: String, preparation: String, shown: String, job: ApkCheckpoint? = null, resume: Boolean = false): RemoteResult {
            updateSession(tabId) { it.copy(command = it.command.copy(command = shown).started()) }
            val script = if (resume) "" else ProjectCommandBuilder.trackedInDirectory(target.project.remotePath, "$preparation\n$command", job?.jobId ?: tabId)
            return steps.execute(script, _state.value.sessions[tabId]?.command ?: CommandUiState(), job, resume,
                onAnswered = { answered -> if (job != null) checkpoint(job.copy(answeredPrompts = answered)) }) { update ->
                // The workflow goes on after this command, and Stop has to reach whatever runs then.
                updateSession(tabId) { it.copy(command = update.command.copy(running = true)) }
            }
        }

        override suspend fun retrieve(path: String, sha256: String) =
            retrieveApk(target, target.project.copy(apkPath = path), sha256)

        override fun report(workflow: ApkWorkflow) = updateSession(tabId) { it.copy(workflow = workflow) }
        override fun loadEvidence() = apkEvidence.load(target.profile, target.project)
        override fun saveEvidence(evidence: ApkEvidence) = apkEvidence.save(target.profile, target.project, evidence)
    }

    fun trustPendingHostKey() {
        val state = _state.value
        val fingerprint = state.pendingHostKeyFingerprint ?: return
        val contacted = state.pendingHostKeyServer
        val sessionId = state.pendingHostKeyProjectId
        rejectPendingHostKey()
        // A server that was edited meanwhile must present its fingerprint again.
        if (contacted == null || contacted !in state.servers) return
        val trusted = contacted.copy(hostKeySha256 = fingerprint)
        repository.save(trusted, null)
        updateState { it.copy(servers = it.servers.map { server -> if (server == contacted) trusted else server }) }
        if (sessionId != null) runCommandFor(sessionId) else testSsh(trusted.id)
    }

    fun rejectPendingHostKey() = updateState {
        it.copy(pendingHostKeyFingerprint = null, pendingHostKeyServer = null, pendingHostKeyProjectId = null)
    }

    /** Null while the list is closed. */
    val branches = ProjectBranches(viewModelScope) { project, command ->
        _state.value.server(project.serverId)?.let { server ->
            repository.loadSecret(server.id)?.takeIf { it.isNotBlank() }?.let { executor.execute(server, it, GitSshAgent.wrap(command), interactiveSudo = false).trackConnection(server) }
        }
    }

    fun openBranches() {
        _state.value.projects.firstOrNull { it.id == _state.value.project?.id }?.let(branches::open)
    }

    /** Other tabs of the project use the same checkout. */
    fun checkoutBusy(projectId: String): Boolean = _state.value.let { state ->
        projectId in state.apkRecoveries || state.tabSelection.tabs.any { tab -> tab.projectId == projectId && state.sessions[tab.id]?.let { it.command.running || it.artifact.downloading } == true }
    }

    fun switchBranch(branch: GitBranch) {
        val projectId = branches.state.value?.projectId ?: return
        if (_state.value.project?.id != projectId || checkoutBusy(projectId)) return
        branches.close()
        if (prepareProjectHome(branch.switchCommand)) runCommand()
    }

    /** How each server signs in to GitHub. */
    val gitHubKeys = GitHubKeys(
        viewModelScope,
        run = { server, command, stdin ->
            repository.loadSecret(server.id)?.takeIf { it.isNotBlank() }?.let { executor.execute(server, it, command, stdinText = stdin).trackConnection(server) }
        },
        onChecked = ::refreshGitKeyStatus,
    )

    fun openGitKeyUnlock(serverId: String? = _state.value.profile?.id) = updateState { state ->
        state.copy(gitKeyUnlockServerId = serverId).let { open ->
            state.server(serverId)?.let { open.withConnection(it.id) { copy(gitKeyMessage = null) } } ?: open
        }
    }

    fun closeGitKeyUnlock() = updateState { it.copy(gitKeyUnlockServerId = null) }

    fun refreshGitKeyStatus(serverId: String? = _state.value.profile?.id) {
        val profile = _state.value.server(serverId) ?: return
        if (_state.value.projects.none { it.serverId == profile.id }) return
        val secret = repository.loadSecret(profile.id) ?: return
        if (secret.isBlank() || profile.hostKeySha256.isBlank()) return
        if (_state.value.connection(profile.id).gitKeyStatus == GitKeyStatus.CHECKING) return

        updateState { it.withConnection(profile.id) { copy(gitKeyStatus = GitKeyStatus.CHECKING, gitKeyMessage = null) } }
        viewModelScope.launch {
            var stdout = ""
            var stderr = ""
            var connectionError: String? = null
            executor.execute(profile, secret, GitSshAgent.statusCommand()).trackConnection(profile).collect { event ->
                when (event) {
                    is CommandEvent.Output -> when (event.stream) {
                        OutputStreamKind.STDOUT -> stdout += event.text
                        OutputStreamKind.STDERR -> stderr += event.text
                    }
                    is CommandEvent.ConnectionFailed -> connectionError = event.message
                    else -> Unit
                }
            }
            val status = when {
                connectionError != null -> GitKeyStatus.ERROR
                stdout.contains("POCKETDEV_GIT_KEY_READY") -> GitKeyStatus.READY
                stdout.contains("POCKETDEV_GIT_KEY_LOCKED") -> GitKeyStatus.LOCKED
                else -> GitKeyStatus.ERROR
            }
            updateState {
                if (profile !in it.servers) it else it.withConnection(profile.id) {
                    copy(
                        gitKeyStatus = status,
                        gitKeyMessage = if (status != GitKeyStatus.ERROR) null
                            else connectionError ?: stderr.trim().ifBlank { "Could not inspect the remote SSH agent." },
                    )
                }
            }
        }
    }

    private fun refreshGitBranch(tabId: String) {
        val profile = _state.value.serverOf(tabId) ?: return
        if (profile.hostKeySha256.isBlank()) return
        val projectId = _state.value.tabSelection.tabs.firstOrNull { it.id == tabId }?.projectId ?: return
        val project = _state.value.projects.firstOrNull { it.id == projectId } ?: return
        val secret = repository.loadSecret(profile.id)?.takeIf { it.isNotBlank() } ?: return
        val session = _state.value.sessions[tabId] ?: return
        if (session.command.running) return
        val cwd = session.workingDirectory?.takeIf { it.startsWith("/") } ?: project.remotePath
        val quotedCwd = ProjectCommandBuilder.shellQuote(cwd)
        val probe = "cd $quotedCwd 2>/dev/null && { branch=\$(git branch --show-current 2>/dev/null || true); if [ -n \"\$branch\" ]; then printf '%s\\n' \"\$branch\"; elif git rev-parse --is-inside-work-tree >/dev/null 2>&1; then sha=\$(git rev-parse --short HEAD 2>/dev/null || true); [ -n \"\$sha\" ] && printf 'detached@%s\\n' \"\$sha\"; fi; }"

        viewModelScope.launch {
            var stdout = ""
            var exitCode: Int? = null
            var failed = false
            executor.execute(
                profile = profile,
                secret = secret,
                command = GitSshAgent.wrap(probe),
            ).trackConnection(profile).collect { event ->
                when (event) {
                    is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) stdout += event.text
                    is CommandEvent.Completed -> exitCode = event.exitCode
                    is CommandEvent.ConnectionFailed -> failed = true
                    else -> Unit
                }
            }
            if (!failed && (exitCode == 0 || exitCode == null)) {
                val branch = stdout.lineSequence().map(String::trim).lastOrNull { it.isNotBlank() }
                if (_state.value.serverOf(tabId) == profile) updateSession(tabId) { current -> current.copy(gitBranch = branch) }
            }
        }
    }

    fun unlockGitKey(passphrase: String) {
        val profile = _state.value.server(_state.value.gitKeyUnlockServerId) ?: return
        val secret = repository.loadSecret(profile.id) ?: return
        if (passphrase.isBlank() || profile.hostKeySha256.isBlank()) return

        updateState {
            it.copy(gitKeyUnlockServerId = null)
                .withConnection(profile.id) { copy(gitKeyStatus = GitKeyStatus.CHECKING, gitKeyMessage = null) }
        }
        viewModelScope.launch {
            var stdout = ""
            var stderr = ""
            var exitCode: Int? = null
            var connectionError: String? = null
            executor.execute(
                profile = profile,
                secret = secret,
                command = GitSshAgent.unlockCommand(),
                stdinText = passphrase,
            ).trackConnection(profile).collect { event ->
                when (event) {
                    is CommandEvent.Output -> when (event.stream) {
                        OutputStreamKind.STDOUT -> stdout += event.text
                        OutputStreamKind.STDERR -> stderr += event.text
                    }
                    is CommandEvent.Completed -> exitCode = event.exitCode
                    is CommandEvent.ConnectionFailed -> connectionError = event.message
                    else -> Unit
                }
            }
            val ready = exitCode == 0 && stdout.contains("POCKETDEV_GIT_KEY_READY")
            updateState {
                if (profile !in it.servers) it else it.withConnection(profile.id) {
                    copy(
                        gitKeyStatus = if (ready) GitKeyStatus.READY else GitKeyStatus.LOCKED,
                        gitKeyMessage = if (ready) null else connectionError ?: stderr.trim().ifBlank { "The Git key could not be unlocked." },
                    )
                }
            }
            if (ready) {
                val waiting = _state.value.pendingProjectCreate
                if (waiting != null && _state.value.serverOf(waiting.tabId)?.id == profile.id) createPendingProject()
                _state.value.activeTabId?.let(::refreshGitBranch)
            }
        }
    }

    /** Offers to create the missing folder of the project. Nothing happens before the owner confirms it. */
    fun offerProjectCreate(projectId: String) {
        selectProject(projectId)
        val state = _state.value
        val tabId = state.activeTabId ?: return
        if (state.project?.id != projectId || state.command.running || state.artifact.downloading) return
        updateState { it.copy(pendingProjectCreate = ProjectCreateRequest(projectId, command = "", tabId = tabId)) }
    }

    fun dismissProjectCreate() = updateState { it.copy(pendingProjectCreate = null) }

    fun createPendingProject() {
        val request = _state.value.pendingProjectCreate ?: return
        if (_state.value.tabSelection.tabs.none { it.id == request.tabId && it.projectId == request.projectId }) {
            dismissProjectCreate()
            return
        }
        val project = _state.value.projects.firstOrNull { it.id == request.projectId } ?: run {
            dismissProjectCreate()
            return
        }
        val profile = _state.value.server(project.serverId) ?: return
        if (project.githubRepository.isNotBlank() && _state.value.connection(profile.id).gitKeyStatus != GitKeyStatus.READY) {
            updateState { it.copy(gitKeyUnlockServerId = profile.id).withConnection(profile.id) { copy(gitKeyMessage = null) } }
            return
        }
        val secret = repository.loadSecret(profile.id)
        if (secret.isNullOrBlank()) return
        val command = runCatching { ProjectProvisioning.createCommand(project, _state.value.repositories) }.getOrElse { error ->
            updateSession(request.tabId) { session ->
                session.copy(command = session.command.copy(connectionError = error.message ?: "Project could not be created."))
            }
            dismissProjectCreate()
            return
        }

        updateState { it.copy(pendingProjectCreate = null) }
        updateSession(request.tabId) {
            it.copy(run = it.run + 1, command = it.command.started())
        }
        viewModelScope.launch {
            var result: CommandUiState? = null
            executor.execute(
                profile = profile,
                secret = secret,
                command = GitSshAgent.wrap(command),
                commandId = request.tabId,
            ).trackConnection(profile).commandOutputUpdates(
                initial = _state.value.sessions[request.tabId]?.command ?: return@launch,
                commandId = request.tabId,
            ).collect { update ->
                result = update.command
                update.trustFingerprint?.let { fingerprint ->
                    updateState {
                        it.copy(pendingHostKeyFingerprint = fingerprint, pendingHostKeyServer = profile, pendingHostKeyProjectId = request.tabId)
                    }
                }
                updateSession(request.tabId) { session -> session.copy(command = update.command) }
            }
            refreshGitKeyStatus(profile.id)
            if (result?.succeeded == true && result?.stdout?.contains(ProjectProvisioning.CREATED_MARKER) == true) {
                updateSession(request.tabId) { session ->
                    session.copy(
                        workingDirectory = project.remotePath,
                        command = session.command.copy(command = request.command.ifEmpty { session.command.command }, running = false),
                    )
                }
                if (request.command.isEmpty()) refreshGitBranch(request.tabId) else runCommandFor(request.tabId)
            }
        }
    }

    fun setCommandFavorite(projectId: String, command: String, saved: Boolean) {
        val project = _state.value.projects.firstOrNull { it.id == projectId } ?: return
        if (command.isBlank()) return
        val tabId = _state.value.activeTabId
        val collection = runCatching { projectRepository.upsert(project.withCommandFavorite(command, saved), makeActive = false) }.getOrElse { error ->
            tabId?.let { id -> updateSession(id) { it.copy(command = it.command.copy(favoriteError = saveFailureMessage(error))) } }
            return
        }
        tabId?.let { id -> updateSession(id) { it.copy(command = it.command.copy(favoriteError = null)) } }
        updateState {
            it.copy(projects = collection.projects, project = displayProject(
                collection.projects.firstOrNull { entry -> entry.id == it.tabSelection.activeTab?.projectId },
                it.sessions, it.activeTabId,
            ))
        }
    }

    fun loadCommandFavorite(projectId: String, command: String) {
        val state = _state.value
        if (state.project?.id != projectId || command !in state.project.commandFavorites) return
        if (state.command.running || state.artifact.downloading) return
        setCommand(command)
    }

    fun setCommand(command: String) {
        val tabId = _state.value.commandSessionId ?: return
        updateSession(tabId) { it.copy(command = it.command.copy(command = command), projectAction = false, findsGradle = false, needsAndroidSdk = false) }
    }

    /** Fails without changing anything when local commits or edits stand in the way. */
    fun preparePullMain(): Boolean = prepareProjectHome("git switch main && git pull --ff-only")

    fun prepareBranch(branch: OwnBranch): Boolean = when (branch.next) {
        Suggestion.PULL -> preparePullMain()
        Suggestion.PUSH_BRANCH -> prepareProjectHome("git push -u origin ${ProjectCommandBuilder.shellQuote(branch.name)}")
        else -> false
    }

    fun runBranchFor(projectId: String, branch: OwnBranch) {
        selectProject(projectId)
        if (_state.value.project?.id == projectId && prepareBranch(branch)) runCommand()
    }

    fun prepareProjectHome(command: String = "pwd"): Boolean {
        // The displayed project carries the current directory as its path; only the saved one knows its home.
        val project = _state.value.projects.firstOrNull { it.id == _state.value.project?.id } ?: return false
        val tabId = _state.value.activeTabId ?: return false
        val session = _state.value.sessions[tabId] ?: return false
        if (session.command.running) return false
        // Reset to the configured project root, independent of remembered cwd.
        updateSession(tabId) {
            it.copy(
                workingDirectory = project.remotePath,
                command = it.command.copy(command = command),
                projectAction = true,
                findsGradle = false,
                needsAndroidSdk = false,
            )
        }
        return true
    }

    /**
     * Stops the command that runs in this tab now. It first checks its folder over a connection of its own, and a
     * Stop between the two connections finds nothing, so this repeats it until that run is over.
     */
    suspend fun stopCommand(tabId: String, run: Int? = _state.value.sessions[tabId]?.run): Boolean = withContext(Dispatchers.IO) {
        fun running() = _state.value.sessions[tabId]?.let { it.run == run && it.command.running } == true
        var found = false
        withTimeoutOrNull(STOP_TIMEOUT_MS) {
            while (running()) {
                if (runCatching { executor.cancel(tabId) }.getOrDefault(false)) found = true
                delay(50)
            }
        }
        found || !running()
    }

    fun runCommand(tabId: String? = _state.value.commandSessionId) {
        val selectedTabId = tabId ?: return
        runCommandFor(selectedTabId)
    }

    private fun runCommandFor(tabId: String, skipProjectCheck: Boolean = false) {
        val state = _state.value
        val profile = state.serverOf(tabId) ?: return
        val project = if (isServerSession(tabId)) {
            null
        } else {
            val projectId = state.tabSelection.tabs.firstOrNull { it.id == tabId }?.projectId ?: return
            state.projects.firstOrNull { it.id == projectId } ?: return
        }
        val secret = repository.loadSecret(profile.id)
        if (secret.isNullOrBlank()) {
            updateSession(tabId) { it.copy(command = it.command.copy(running = false, connectionError = "No authentication secret is stored.")) }
            return
        }
        val session = _state.value.sessions[tabId] ?: return
        if (session.command.running && !skipProjectCheck) return
        val commandText = TypedCommand.repair(session.command.command.trim())
        if (commandText.isEmpty()) return
        if (commandText != session.command.command.trim()) {
            updateSession(tabId) { it.copy(command = it.command.copy(command = commandText)) }
        }

        if (project != null && project.id in state.apkRecoveries) {
            updateSession(tabId) { it.copy(command = it.command.copy(connectionError = "Reconnect the interrupted Get APK first.")) }
            return
        }
        if (project != null && !skipProjectCheck) {
            // Typed commands are never pointed at Gradle, even if they match a button.
            val findsGradle = session.findsGradle && session.workingDirectory == project.remotePath
            updateSession(tabId) {
                it.copy(run = it.run + 1, command = it.command.started(), gradleMissing = false, blockedWrapper = null)
            }
            viewModelScope.launch {
                var stdout = ""
                var stderr = ""
                var exitCode: Int? = null
                var connectionError: String? = null
                var hostKeyPending = false
                executor.execute(
                    profile = profile,
                    secret = secret,
                    command = GitSshAgent.wrap(ProjectProvisioning.checkCommand(project) +
                        if (findsGradle) "\n" + GradleWrapper.searchCommand(project.remotePath) else ""),
                    commandId = tabId,
                ).trackConnection(profile).collect { event ->
                    when (event) {
                        is CommandEvent.Output -> when (event.stream) {
                            OutputStreamKind.STDOUT -> stdout += event.text
                            OutputStreamKind.STDERR -> stderr += event.text
                        }
                        is CommandEvent.Completed -> exitCode = event.exitCode
                        is CommandEvent.ConnectionFailed -> connectionError = event.message
                        is CommandEvent.HostKeyTrustRequired -> {
                            hostKeyPending = true
                            updateState {
                                it.copy(
                                    pendingHostKeyFingerprint = event.fingerprint,
                                    pendingHostKeyServer = profile,
                                    pendingHostKeyProjectId = tabId,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                val continues = !hostKeyPending && connectionError == null && exitCode == 0 && stdout.contains(ProjectProvisioning.EXISTS_MARKER)
                // The command itself still belongs to this run: showing it as ended in between would lose a Stop.
                if (!continues) updateSession(tabId) { current -> current.copy(command = current.command.copy(running = false)) }
                when {
                    hostKeyPending -> Unit
                    connectionError != null -> updateSession(tabId) { current ->
                        current.copy(command = current.command.copy(connectionError = connectionError))
                    }
                    exitCode == 130 -> updateSession(tabId) { current -> // Stopped during preparation.
                        current.copy(command = current.command.copy(exitCode = 130))
                    }
                    exitCode != 0 -> updateSession(tabId) { current ->
                        current.copy(command = current.command.copy(connectionError = stderr.trim().ifBlank { "Could not inspect the project folder." }))
                    }
                    stdout.contains(ProjectProvisioning.MISSING_MARKER) -> updateState {
                        if (it.tabSelection.tabs.any { tab -> tab.id == tabId }) {
                            it.copy(pendingProjectCreate = ProjectCreateRequest(projectId = project.id, command = commandText, tabId = tabId))
                        } else it
                    }
                    continues -> {
                        val problem = if (findsGradle) GradleWrapper.problem(commandText, stdout) else null
                        if (problem != null) {
                            updateSession(tabId) { current ->
                                current.copy(
                                    command = current.command.copy(running = false, exitCode = 1, stderr = problem, outputTail = problem),
                                    gradleMissing = GradleWrapper.isMissing(stdout),
                                )
                            }
                            return@launch
                        }
                        if (findsGradle) updateSession(tabId) { current ->
                            val located = GradleWrapper.locate(commandText, stdout)
                            current.copy(command = current.command.copy(command = located), blockedWrapper = GradleWrapper.blocked(located, stdout))
                        }
                        runCommandFor(tabId, skipProjectCheck = true)
                    }
                    else -> updateSession(tabId) { current ->
                        current.copy(command = current.command.copy(connectionError = "Could not determine whether the project folder exists."))
                    }
                }
            }
            return
        }

        val workingDirectory = session.workingDirectory
            ?.trim()
            ?.takeIf { it.startsWith("/") }
            ?: project?.remotePath
        val projectCommand = runCatching {
            val prepared = if (project != null && session.needsAndroidSdk) AndroidSdk.prepare(commandText) + "\n" + commandText else commandText
            val fish: ((String, String) -> String)? = if (!profile.fish || session.projectAction) null
                else { command, marker -> RemoteShellCommand.fish(command, marker, profile.loginShell) }
            ProjectCommandBuilder.trackedInDirectory(workingDirectory, prepared, tabId, fish)
        }.getOrElse { error ->
            updateSession(tabId) { current ->
                current.copy(command = current.command.copy(running = false, connectionError = error.message ?: "Project command is invalid."))
            }
            return
        }

        updateSession(tabId) {
            it.copy(run = if (skipProjectCheck) it.run else it.run + 1, command = it.command.started())
        }

        val listingRun = _state.value.sessions[tabId]?.run
        val executedCommand = if (CodexProgress.enabled(commandText)) codexLoggedCommand(projectCommand) else projectCommand
        viewModelScope.launch {
            var lastUpdate: CommandOutputUpdate? = null
            executor.execute(
                profile = profile,
                secret = secret,
                command = if (project == null) executedCommand else GitSshAgent.wrap(executedCommand),
                commandId = tabId,
            ).trackConnection(profile).commandOutputUpdates(
                initial = _state.value.sessions[tabId]?.command ?: return@launch,
                commandId = tabId,
            ).collect { update ->
                lastUpdate = update
                update.trustFingerprint?.let { fingerprint ->
                    updateState {
                        it.copy(pendingHostKeyFingerprint = fingerprint, pendingHostKeyServer = profile, pendingHostKeyProjectId = tabId)
                    }
                }
                updateSession(tabId) { current ->
                    current.copy(
                        command = update.command,
                        workingDirectory = update.workingDirectory ?: current.workingDirectory ?: project?.remotePath,
                    )
                }
            }
            val ls = if (lastUpdate?.command?.succeeded == true) LsCommand.parse(commandText) else null
            if (ls != null) {
                val directory = lastUpdate?.workingDirectory
                try {
                    requireNotNull(directory) { "Could not determine the listing directory." }
                    val listing = SshFileTransferClient().listWorkspace(profile, secret, directory, ls)
                    updateSession(tabId) { current ->
                        if (listing != null && current.run == listingRun && current.command.succeeded)
                            current.copy(workspaceListing = WorkspaceListing(profile, listing)) else current
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    updateSession(tabId) { current ->
                        if (current.run == listingRun && current.command.succeeded)
                            current.copy(workspaceListingError = error.message ?: "Could not list files.") else current
                    }
                }
            }
            if (project != null) {
                val ended = lastUpdate?.command
                // Seen from another folder, the path would be wrong.
                if (ended != null && workingDirectory == project.remotePath) GradleWrapper.denied(commandText, ended.exitCode, ended.combinedOutput)?.let { wrapper ->
                    updateSession(tabId) { it.copy(blockedWrapper = wrapper) }
                }
                refreshGitKeyStatus(profile.id)
                refreshGitBranch(tabId)
            } else if (workingDirectory != null && lastUpdate?.workingDirectory == null && lastUpdate?.command?.exitCode == 1) {
                leaveMissingDirectory(tabId, workingDirectory)
            }
        }
    }

    /** Continue at home once the directory is gone. The exit code alone is no proof: exec can end the same way. */
    private suspend fun leaveMissingDirectory(tabId: String, directory: String) {
        val profile = _state.value.serverOf(tabId) ?: return
        val secret = repository.loadSecret(profile.id)?.takeIf { it.isNotBlank() } ?: return
        var stdout = ""
        val probe = "cd ${ProjectCommandBuilder.shellQuote(directory)} 2>/dev/null || echo POCKETDEV_DIRECTORY_MISSING"
        executor.execute(profile, secret, probe, interactiveSudo = false).trackConnection(profile).collect { event ->
            if (event is CommandEvent.Output && event.stream == OutputStreamKind.STDOUT) stdout += event.text
        }
        val session = _state.value.sessions[tabId] ?: return
        if ("POCKETDEV_DIRECTORY_MISSING" !in stdout || session.workingDirectory != directory) return
        updateSession(tabId) { it.copy(workingDirectory = null) }
        testSsh(profile.id)
    }

    /** Keep private, unmodified Codex stdout and stderr logs on the SSH host. */
    private fun codexLoggedCommand(command: String): String {
        val script = listOf(
            SshjCommandExecutor.interactiveSudoPrelude(),
            "umask 077",
            "dir=\"\$HOME/.local/state/pocketdev/jobs\"",
            "mkdir -p \"\$dir\" || exit 1",
            "prefix=\"\$dir/\$(date +%Y%m%dT%H%M%S)-\$\$\"",
            "printf 'POCKETDEV_JOB_LOG:%s\\n' \"\$prefix\"",
            "exec > >(tee \"\$prefix.stdout\") 2> >(tee \"\$prefix.stderr\" >&2)",
            command,
        ).joinToString("\n")
        return "bash -c " + ProjectCommandBuilder.shellQuote(script)
    }

    private fun updateState(transform: (PocketDevState) -> PocketDevState) {
        _state.update(transform)
    }

    private fun updateSession(tabId: String, transform: (ProjectSessionState) -> ProjectSessionState) {
        _state.update { state ->
            // Late callbacks from a closed tab must never recreate its session.
            if (if (isServerSession(tabId)) state.serverOf(tabId) == null else state.tabSelection.tabs.none { it.id == tabId }) return@update state
            val current = state.sessions[tabId] ?: ProjectSessionState()
            val next = transform(current)
            val updated = if (next.run != current.run || next.command.running ||
                next.command.executedCommand != current.command.executedCommand || !next.command.succeeded)
                next.copy(workspaceListing = null, workspaceListingError = null) else next
            val sessions = state.sessions + (tabId to updated)
            val displayedProject = if (state.activeTabId == tabId) {
                displayProject(state.projects.firstOrNull { it.id == state.tabSelection.activeTab?.projectId }, sessions, tabId)
            } else state.project
            state.copy(sessions = sessions, project = displayedProject)
        }
        _state.value.sessions[tabId]?.let { persistSession(tabId, it) }
    }

    private fun ensureSessions(
        projects: List<ProjectConfig>,
        current: Map<String, ProjectSessionState>,
        tabs: WorkspaceTabSelection = _state.value.tabSelection,
    ): Map<String, ProjectSessionState> {
        val byId = projects.associateBy { it.id }
        return tabs.tabs.filter { it.projectId in byId }.associate { tab ->
            val path = byId.getValue(tab.projectId).remotePath
            val existing = current[tab.id] ?: restoreSession(tab.id, path)
            tab.id to if (existing.workingDirectory.isNullOrBlank()) {
                existing.copy(workingDirectory = path)
            } else {
                existing
            }
        } + current.filterKeys(::isServerSession)
    }

    private fun displayProject(
        project: ProjectConfig?,
        sessions: Map<String, ProjectSessionState>,
        tabId: String? = _state.value.activeTabId,
    ): ProjectConfig? = project?.let { configured ->
        val session = sessions[tabId]
        val cwd = session?.workingDirectory?.takeIf { it.startsWith("/") }
        configured.copy(remotePath = cwd ?: configured.remotePath)
    }

    private fun persistSession(projectId: String, session: ProjectSessionState) {
        val command = session.command.compactOutput()
        val prefix = "session.$projectId."
        savedStateHandle[prefix + "command"] = command.command
        savedStateHandle[prefix + "executedCommand"] = command.executedCommand
        savedStateHandle[prefix + "running"] = command.running
        savedStateHandle[prefix + "stdout"] = command.stdout
        savedStateHandle[prefix + "outputTail"] = command.outputTail
        savedStateHandle[prefix + "outputTruncated"] = command.outputTruncated
        savedStateHandle[prefix + "stderr"] = command.stderr
        savedStateHandle[prefix + "codexAction"] = command.codexAction
        savedStateHandle[prefix + "codexNeedsInput"] = command.codexNeedsInput
        savedStateHandle[prefix + "startedAtMs"] = command.startedAtMs
        savedStateHandle[prefix + "lastActivityAtMs"] = command.lastActivityAtMs
        savedStateHandle[prefix + "remoteLogPrefix"] = command.remoteLogPrefix
        savedStateHandle[prefix + "exitCode"] = command.exitCode
        savedStateHandle[prefix + "connectionError"] = command.connectionError
        savedStateHandle[prefix + "artifactRemote"] = session.artifact.remotePath
        savedStateHandle[prefix + "artifactLocal"] = session.artifact.localPath
        savedStateHandle[prefix + "artifactError"] = session.artifact.error
        savedStateHandle[prefix + "workingDirectory"] = session.workingDirectory
        savedStateHandle[prefix + "gitBranch"] = session.gitBranch
    }

    private fun restoreSession(projectId: String, fallbackWorkingDirectory: String?): ProjectSessionState {
        val prefix = "session.$projectId."
        val wasRunning = savedStateHandle.get<Boolean>(prefix + "running") == true
        return ProjectSessionState(
            command = CommandUiState(
                command = savedStateHandle.get<String>(prefix + "command").orEmpty(),
                executedCommand = savedStateHandle.get<String>(prefix + "executedCommand"),
                running = false,
                stdout = savedStateHandle.get<String>(prefix + "stdout").orEmpty(),
                outputTail = savedStateHandle.get<String>(prefix + "outputTail"),
                outputTruncated = savedStateHandle.get<Boolean>(prefix + "outputTruncated") == true,
                stderr = savedStateHandle.get<String>(prefix + "stderr").orEmpty(),
                codexAction = savedStateHandle.get<String>(prefix + "codexAction"),
                codexNeedsInput = savedStateHandle.get<Boolean>(prefix + "codexNeedsInput") == true,
                startedAtMs = savedStateHandle.get<Long>(prefix + "startedAtMs"),
                lastActivityAtMs = savedStateHandle.get<Long>(prefix + "lastActivityAtMs"),
                remoteLogPrefix = savedStateHandle.get<String>(prefix + "remoteLogPrefix"),
                exitCode = savedStateHandle.get<Int>(prefix + "exitCode"),
                connectionError = if (wasRunning) {
                    "Command was interrupted because PocketDev was stopped while in the background. Run it again to continue."
                } else {
                    savedStateHandle.get<String>(prefix + "connectionError")
                },
            ).compactOutput(),
            artifact = ArtifactDownloadState(
                downloading = false,
                remotePath = savedStateHandle.get<String>(prefix + "artifactRemote"),
                localPath = savedStateHandle.get<String>(prefix + "artifactLocal"),
                error = savedStateHandle.get<String>(prefix + "artifactError"),
            ),
            workingDirectory = savedStateHandle.get<String>(prefix + "workingDirectory")
                ?.takeIf { it.startsWith("/") }
                ?: fallbackWorkingDirectory,
            gitBranch = savedStateHandle.get<String>(prefix + "gitBranch")?.takeIf { it.isNotBlank() },
        )
    }

    private fun clearPersistedSession(projectId: String) {
        val prefix = "session.$projectId."
        listOf(
            "command", "executedCommand", "running", "stdout", "stderr", "outputTail", "outputTruncated", "exitCode", "connectionError",
            "artifactRemote", "artifactLocal", "artifactError", "workingDirectory", "gitBranch",
            "codexAction", "codexNeedsInput", "startedAtMs", "lastActivityAtMs", "remoteLogPrefix",
        ).forEach { key -> savedStateHandle.remove<Any>(prefix + key) }
    }

    /** Android keeps the tabs while the app is in the background. After a restart, none is open. */
    private fun restoreTabs(projects: List<ProjectConfig>): WorkspaceTabSelection {
        val ids = savedStateHandle.get<ArrayList<String>>("tabs.ids")
        val projectIds = savedStateHandle.get<ArrayList<String>>("tabs.projects")
        val validIds = projects.map { it.id }.toSet()
        if (ids != null && projectIds != null && ids.size == projectIds.size &&
            ids.distinct().size == ids.size && ids.all { it.isNotBlank() }) {
            val names = savedStateHandle.get<ArrayList<String>>("tabs.titles")
            val tabs = ids.zip(projectIds).mapIndexed { index, (id, projectId) ->
                WorkspaceTab(id, projectId, names?.getOrNull(index)?.trim()?.take(60)?.ifBlank { null })
            }.filter { it.projectId in validIds }
            // An intentionally closed tab bar must remain empty after recreation.
            val activeId = savedStateHandle.get<String>("tabs.active")
                ?.takeIf { id -> tabs.any { it.id == id } } ?: tabs.firstOrNull()?.id
            return WorkspaceTabSelection(tabs, activeId)
        }
        return WorkspaceTabSelection(emptyList(), null)
    }

    /** Another tab that comes up because one was closed does not count as opened. */
    private fun persistTabs(tabs: WorkspaceTabSelection, opened: Boolean = true) {
        if (opened) tabs.activeTab?.let { tab -> projectRepository.remember(tab.projectId).let { ids -> updateState { it.copy(recentProjectIds = ids) } } }
        savedStateHandle["tabs.ids"] = ArrayList(tabs.tabs.map { it.id })
        savedStateHandle["tabs.projects"] = ArrayList(tabs.tabs.map { it.projectId })
        savedStateHandle["tabs.titles"] = ArrayList(tabs.tabs.map { it.customTitle.orEmpty() })
        savedStateHandle["tabs.active"] = tabs.activeTabId
    }

    private fun loadInitialState(): PocketDevState {
        val stored = repository.load()
        val projectCollection = projectRepository.load()
        val tabs = restoreTabs(projectCollection.projects)
        val recoveries = apkRecovery.load()
        val sessions = tabs.tabs.associate { tab ->
            val project = projectCollection.projects.first { it.id == tab.projectId }
            tab.id to restoreSession(tab.id, project.remotePath).let { session ->
                if (project.id in recoveries) session.copy(command = session.command.copy(connectionError = null)) else session
            }
        } + stored.servers.associate { serverSessionId(it.id).let { id -> id to restoreSession(id, null) } }
        val repositories = providerStore.load()
        val hasToken = repositories.forgejo?.let { runCatching { providerStore.token(it) }.getOrNull() } != null
        val state = PocketDevState(
            repositories = repositories,
            hasForgejoToken = hasToken,
            forgejoStatus = initialForgejoStatus(repositories.forgejo, hasToken),
            setupOpen = stored.servers.isEmpty() && !setupPrefs.getBoolean(KEY_SETUP_DONE, false),
            actionProfiles = actionProfileRepository.load(),
            servers = stored.servers,
            connections = stored.servers.associate { it.id to ServerConnection(hasSecret = !repository.loadSecret(it.id).isNullOrEmpty()) },
            selectedServerId = stored.selectedId,
            projects = projectCollection.projects,
            recentProjectIds = projectRepository.recent(),
            project = displayProject(projectCollection.projects.firstOrNull { it.id == tabs.activeTab?.projectId }, sessions, tabs.activeTabId),
            sessions = sessions,
            tabSelection = tabs,
            testSelections = testSelectionStore.load(),
            apkRecoveries = recoveries,
        )
        return state.copy(apkRecoveries = recoveries.mapValues { (id, saved) ->
            val project = state.projects.firstOrNull { it.id == id }
            if (saved.problem == null && (project == null || !recoveryMatches(state, project, saved))) saved.copy(problem = RECOVERY_CHANGED) else saved
        })
    }

    private fun initialForgejoStatus(config: ForgejoConfig?, hasToken: Boolean) = when {
        config == null -> ServiceStatus()
        !hasToken -> FORGEJO_WITHOUT_TOKEN
        else -> ServiceStatus(CheckState.UNCHECKED)
    }

    private companion object {
        const val RECOVERY_CHANGED = "Get APK recovery is unavailable: server, account, project or commands changed. The original command may still be running."
        const val KEY_SETUP_DONE = "done"
        const val FORGEJO_TLS_ERROR = "Cannot verify Forgejo. Check the URL, network, host name and certificate expiry. " +
            "Verify any replacement certificate independently before entering it."
        val FORGEJO_WITHOUT_TOKEN = ServiceStatus(CheckState.UNCHECKED, "Add an access token under More → Git hosting to check sign-in.")
    }
}
