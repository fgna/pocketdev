package de.fgna.pocketdev.overview

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.artifact.InstallFailures
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import de.fgna.pocketdev.data.ActionProfileRepository
import de.fgna.pocketdev.data.ApkEvidenceStore
import de.fgna.pocketdev.data.ServerUpdateStore
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.RepositorySettingsStore
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ApkApps
import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.project.ForgejoApi
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.GradleWrapper
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.RepositoryEndpoint
import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.GitSshAgent
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class OverviewState(
    val projects: List<ProjectOverview> = emptyList(),
    val refreshing: Boolean = false,
    val sort: OverviewSort = OverviewSort.MAIN_DATE,
    val descending: Boolean = OverviewSort.MAIN_DATE.descendingFirst,
)

/** Reads the state of all projects when the app or its overview opens. Nothing here changes a checkout. */
class OverviewViewModel(application: Application) : AndroidViewModel(application) {
    /** The last successful check. It is only valid for the same checkout. */
    private data class Check(val place: String, val atMs: Long, val report: String, val pullRequests: Int?, val issues: Int?)
    private data class Entry(val project: ProjectConfig, val server: SshProfile?, val android: Boolean, val ownBuild: Boolean, val endpoint: RepositoryEndpoint?) {
        /** Imported projects may have the Android buttons without being an app. An own Build command can create an APK anyway. */
        fun hasApp(probe: ProjectProbe) = android && (ownBuild || probe.androidPlugin != false || probe.apks.isNotEmpty())

        val place = listOf(server?.account, server?.port, server?.hostKeySha256, project.remotePath, project.provider, endpoint?.base, project.githubRepository).joinToString("\n")
    }

    private val servers = SshProfileRepository(application)
    private val projects = ProjectConfigRepository(application)
    private val actionProfiles = ActionProfileRepository(application)
    private val repositories = RepositorySettingsStore(application)
    private val evidence = ApkEvidenceStore(application)
    private val serverUpdates = ServerUpdateStore(application)
    private val executor = SshjCommandExecutor()
    private val prefs = application.getSharedPreferences("pocketdev-overview", Context.MODE_PRIVATE)
    private val saving = Mutex()
    /** One check at a time, so that an older one never overwrites a newer result. */
    private val checking = Mutex()
    private val waiting = mutableSetOf<String>()

    private val _state = MutableStateFlow(savedSort())
    val state = _state.asStateFlow()

    private fun savedSort(): OverviewState {
        val sort = OverviewSort.entries.firstOrNull { it.name == prefs.getString(KEY_SORT, null) } ?: OverviewSort.MAIN_DATE
        return OverviewState(sort = sort, descending = prefs.getBoolean(KEY_DESCENDING, sort.descendingFirst))
    }

    /** Choosing the current order again reverses it. */
    fun sortBy(sort: OverviewSort) {
        val current = _state.value
        val descending = if (current.sort == sort) !current.descending else sort.descendingFirst
        prefs.edit().putString(KEY_SORT, sort.name).putBoolean(KEY_DESCENDING, descending).apply()
        _state.update { it.copy(sort = sort, descending = descending, projects = it.projects.sorted(sort, descending)) }
    }

    /** Notices installations by other apps, such as automatic updates by an app store. */
    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            InstallFailures.packagesChanged()
            intent.data?.schemeSpecificPart?.let(::rereadPackage)
        }
    }

    init {
        val changes = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(application, packageChanges, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onCleared() = getApplication<Application>().unregisterReceiver(packageChanges)

    private fun rereadPackage(packageName: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                entries().filter { entry -> entry.server?.let { packageName in evidence.load(it, entry.project).packages.values } == true }
            }.forEach { rereadInstalled(it.project.id) }
        }
    }

    private var finishedAtMs: Long? = null

    /** For opening the app: the overview is then ready before anyone looks at it. */
    fun refreshIfOlder() {
        val age = finishedAtMs?.let { SystemClock.elapsedRealtime() - it }
        val limit = if (_state.value.projects.any { it.error != null }) RETRY_MS else MAXIMUM_AGE_MS
        if (age == null || age >= limit) refresh()
    }

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch { checking.withLock {
            try {
                val entries = withContext(Dispatchers.IO) { entries() }
                val known = _state.value.projects.associateBy { it.projectId }
                // Older values are visible at once, but do not count before they are confirmed. An older error would look like the result of this check.
                val rows = withContext(Dispatchers.IO) {
                    entries.map { entry -> known[entry.project.id]?.takeIf { it.error == null && check(entry) != null } ?: row(entry, "Not checked yet").copy(checking = true) }
                }
                _state.update { it.copy(projects = rows.sorted(it.sort, it.descending)) }
                entries.groupBy { it.server }.map { (server, group) -> launch { refresh(server, group) } }.joinAll()
            } finally {
                finishedAtMs = SystemClock.elapsedRealtime()
                _state.update { it.copy(refreshing = false) }
            }
        } }
    }

    /** Checks one project again, for example after a command that may have changed it. */
    fun refresh(projectId: String) {
        if (!waiting.add(projectId)) return
        markChecking(projectId)
        viewModelScope.launch { checking.withLock {
            waiting -= projectId
            val entry = withContext(Dispatchers.IO) { entries().firstOrNull { it.project.id == projectId } } ?: return@withLock
            markChecking(projectId) // an older check may have ended while this one waited
            refresh(entry.server, listOf(entry))
        } }
    }

    private fun markChecking(projectId: String) =
        _state.update { it.copy(projects = it.projects.map { row -> if (row.projectId == projectId) row.copy(checking = true) else row }) }

    /** Compares the last check with the app that is installed now, without asking the server. */
    fun rereadInstalled(projectId: String) {
        if (_state.value.projects.none { it.projectId == projectId }) return
        viewModelScope.launch { checking.withLock {
            val known = _state.value.projects.firstOrNull { it.projectId == projectId }?.takeIf { it.steps != null } ?: return@withLock
            val row = withContext(Dispatchers.IO) { entries().firstOrNull { it.project.id == projectId }?.let { row(it, known.error) } } ?: return@withLock
            show(row)
        } }
    }

    private fun entries(): List<Entry> {
        val byId = servers.load().servers.associateBy { it.id }
        val profiles = actionProfiles.load()
        val settings = repositories.load()
        return projects.load().projects.map { project ->
            val build = runCatching { ProjectCommandBuilder.command(project, "build", profiles) }.getOrNull()
            Entry(
                project, byId[project.serverId],
                android = runCatching { ProjectCommandBuilder.actionProfile(project, profiles).supportsApk }.getOrDefault(false),
                ownBuild = build != null && !GradleWrapper.isDefaultAction("build", build),
                endpoint = runCatching { settings.endpoint(project.provider).also { it.web(project.githubRepository) } }.getOrNull(),
            )
        }
    }

    private suspend fun refresh(server: SshProfile?, entries: List<Entry>) = coroutineScope {
        var failure: String? = when {
            server == null -> "The project has no server"
            server.hostKeySha256.isBlank() -> "Check the server under Servers first"
            else -> null
        }
        val secret = server?.let { withContext(Dispatchers.IO) { servers.loadSecret(it.id) } }
        if (failure == null && secret.isNullOrBlank()) failure = "No sign-in data for this server"
        val waiting = entries.associateByTo(mutableMapOf()) { it.project.id }
        var retried = false
        while (failure == null && waiting.isNotEmpty()) {
            val before = waiting.size
            val lost = report(server!!, secret!!, waiting.values.toList()) { id, report -> waiting.remove(id)?.let { launch { show(it, report, null) } } } ?: break
            // A phone often loses a connection while it changes the network or the app. The rest is asked for once more.
            if (!lost.connected || retried && waiting.size == before) failure = lost.message
            retried = true
        }
        waiting.values.forEach { show(it, null, failure) }
    }

    /** Why a check ended early. [connected] means that the connection had worked before. */
    private class Lost(val message: String, val connected: Boolean)

    /** Reports every finished project at once. Null if the check came to its end. */
    private suspend fun report(server: SshProfile, secret: String, entries: List<Entry>, onReport: (String, String) -> Unit): Lost? {
        val script = withContext(Dispatchers.IO) { ProjectProbeScript.build(entries.map {
            val repository = it.project.githubRepository.takeIf { name -> it.project.provider == GitProvider.GitHub && RepositoryEndpoint.validName(name) }
            ProjectProbeScript.Request(it.project.id, it.project.remotePath, it.android, it.project.apkPath, repository, it.project.appFolder, commits(server, it.project))
        }) }
        var output = ""
        var connected = false
        var lost: Lost? = null
        executor.execute(server, secret, GitSshAgent.wrap(script), interactiveSudo = false).collect { event ->
            when (event) {
                is CommandEvent.Connected -> connected = true
                is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) {
                    output += event.text
                    ProjectProbeScript.reports(output).forEach { (id, report) -> onReport(id, report) }
                }
                is CommandEvent.ConnectionFailed -> lost = Lost(event.message, connected)
                else -> Unit
            }
        }
        return lost
    }

    /** The versions that the server has to compare with main. */
    private fun commits(server: SshProfile, project: ProjectConfig): List<String> {
        val apps = if (project.appFolder.isBlank()) emptyList() else evidence.load(server, project).revisions.values.map { it.commit }.distinct().takeLast(MAX_COMMITS)
        return (apps + listOfNotNull(serverUpdates.load(server, project))).distinct()
    }

    private fun running(server: SshProfile, project: ProjectConfig, probe: ProjectProbe) =
        if (project.serverUpdate.isBlank() && !probe.serverScript) null else ServerPart(serverUpdates.load(server, project))

    private suspend fun show(entry: Entry, report: String?, failure: String?) {
        val probe = report?.let(ProjectProbeScript::probe)
        val problem = when {
            probe == null -> failure ?: "The server did not answer completely"
            probe.state == ProjectProbe.State.OFFLINE -> probe.detail.ifBlank { "The repository could not be reached" }
            else -> null
        }
        val row = withContext(Dispatchers.IO) {
            if (problem == null) {
                val (pullRequests, issues) = counts(entry, probe!!)
                save(entry, Check(entry.place, System.currentTimeMillis(), report, pullRequests, issues))
            }
            row(entry, problem)
        }
        show(row)
    }

    private fun show(row: ProjectOverview) = _state.update { state ->
        state.copy(projects = state.projects.map { if (it.projectId == row.projectId) row else it }.sorted(state.sort, state.descending))
    }

    private fun counts(entry: Entry, probe: ProjectProbe): Pair<Int?, Int?> {
        val config = entry.endpoint?.forgejo ?: return probe.pullRequests to probe.issues
        val token = runCatching { repositories.token(config) }.getOrNull()
        fun count(kind: String) = runCatching { ForgejoApi.openCount(config, token, entry.project.githubRepository, kind) }.getOrNull()
        return count("pulls") to count("issues")
    }

    private fun row(entry: Entry, problem: String?): ProjectOverview {
        val check = check(entry)
        val project = entry.project
        val probe = check?.let { ProjectProbeScript.probe(it.report) }
        val hasApp = probe?.let(entry::hasApp) ?: entry.android
        val known = entry.server?.let { server -> evidence.load(server, project) }
        val localApks = localApks(probe?.apks?.values.orEmpty().toSet())
        fun localApk(path: String): String? {
            val selected = runCatching { ApkArtifactPath.select(path, probe?.apks?.keys.orEmpty().toList()) }.getOrNull() ?: return null
            val hash = probe?.apks?.get(selected) ?: return null
            return localApks[hash]
        }
        val apps = if (!hasApp || probe == null || known == null) emptyList() else
            ApkApps.of(probe.apks.keys, project.apkPath, project.name).takeIf { it.size > 1 }.orEmpty()
        val steps = probe?.let {
            if (known == null) return@let null
            val installed = if (hasApp) InstalledPackage.read(getApplication(), known.packageOf(project.apkPath)) else InstalledApp.NoPackage
            ProjectSteps.of(it, hasApp, project.apkPath, known, installed, running(entry.server!!, project, it)).copy(restart = it.restartScript)
        }
        val web = entry.endpoint?.let { runCatching { it.web(project.githubRepository) }.getOrNull() }
        return ProjectOverview(
            projectId = project.id, name = project.name, server = entry.server?.label ?: "No server", android = hasApp,
            steps = steps, apps = if (apps.isEmpty()) emptyList() else ProjectSteps.apps(probe!!, apps, known!!) { InstalledPackage.read(getApplication(), it) }
                .map { it.copy(localApk = it.app.path?.let(::localApk)) },
            localApk = localApk(project.apkPath),
            mainAtMs = probe?.upstreamAtMs,
            pullRequests = check?.pullRequests, issues = check?.issues,
            pullRequestsUrl = web?.let { "$it/pulls" }, issuesUrl = web?.let { "$it/issues" },
            checkedAtMs = check?.atMs, error = problem, scriptApp = probe?.scriptApp,
            incomingPullRequests = probe?.incomingPullRequests.orEmpty(),
            repository = project.githubRepository.takeIf { web != null },
        )
    }

    /** The probe and build evidence decide freshness; a download is usable only with matching verified bytes. */
    private fun localApks(hashes: Set<String>): Map<String, String> {
        if (hashes.isEmpty()) return emptyMap()
        return File(getApplication<Application>().cacheDir, "artifacts").walkTopDown()
            .filter { it.isFile && it.extension == "apk" }
            .mapNotNull { file -> runCatching {
                val hash = File(file.path + SshArtifactRetriever.VERIFIED_SUFFIX).readText().trim()
                if (hash in hashes && SshArtifactRetriever.localSha256(file) == hash) hash to file.path else null
            }.getOrNull() }.toMap()
    }

    private fun check(entry: Entry): Check? = runCatching {
        val saved = JSONObject(prefs.getString(PROJECT + entry.project.id, null) ?: return null)
        Check(
            saved.getString("place"), saved.getLong("at"), saved.getString("report"),
            saved.optInt("pulls", -1).takeIf { it >= 0 }, saved.optInt("issues", -1).takeIf { it >= 0 },
        ).takeIf { it.place == entry.place }
    }.getOrNull()

    private suspend fun save(entry: Entry, check: Check) = saving.withLock {
        val json = JSONObject().put("place", check.place).put("at", check.atMs).put("report", check.report)
        check.pullRequests?.let { json.put("pulls", it) }
        check.issues?.let { json.put("issues", it) }
        val existing = projects.load().projects.map { PROJECT + it.id }.toSet()
        prefs.edit().apply {
            prefs.all.keys.filter { it.startsWith(PROJECT) && it !in existing }.forEach(::remove)
            putString(PROJECT + entry.project.id, json.toString())
        }.apply()
    }

    private companion object {
        const val MAXIMUM_AGE_MS = 5 * 60_000L
        const val RETRY_MS = 30_000L
        const val KEY_SORT = "sort"
        const val KEY_DESCENDING = "descending"
        const val PROJECT = "project."
        /** Older builds are rarely still installed. */
        const val MAX_COMMITS = 20
    }
}
