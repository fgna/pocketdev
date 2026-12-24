package de.fgna.pocketdev.overview

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.ActionProfileRepository
import de.fgna.pocketdev.data.ApkEvidenceStore
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.RepositorySettingsStore
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ForgejoApi
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.RepositoryEndpoint
import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.GitSshAgent
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class OverviewState(
    val projects: List<ProjectOverview> = emptyList(),
    val refreshing: Boolean = false,
    val sort: OverviewSort = OverviewSort.MAIN_DATE,
    val descending: Boolean = OverviewSort.MAIN_DATE.descendingFirst,
)

/** Reads the state of all projects on request. Nothing here changes a checkout or runs in the background. */
class OverviewViewModel(application: Application) : AndroidViewModel(application) {
    /** The last successful check. It is only valid for the same checkout. */
    private data class Check(val place: String, val atMs: Long, val report: String, val pullRequests: Int?, val issues: Int?)
    private data class Entry(val project: ProjectConfig, val server: SshProfile?, val android: Boolean, val endpoint: RepositoryEndpoint?) {
        val place = listOf(server?.account, server?.port, server?.hostKeySha256, project.remotePath, project.provider, endpoint?.base, project.githubRepository).joinToString("\n")
    }

    private val servers = SshProfileRepository(application)
    private val projects = ProjectConfigRepository(application)
    private val actionProfiles = ActionProfileRepository(application)
    private val repositories = RepositorySettingsStore(application)
    private val evidence = ApkEvidenceStore(application)
    private val executor = SshjCommandExecutor()
    private val prefs = application.getSharedPreferences("pocketdev-overview", Context.MODE_PRIVATE)
    private val saving = Mutex()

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

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) { entries() }
                val known = _state.value.projects.associateBy { it.projectId }
                // Older values are visible at once, but do not count before they are confirmed.
                val rows = withContext(Dispatchers.IO) {
                    entries.map { entry -> known[entry.project.id]?.takeIf { check(entry) != null } ?: row(entry, "Not checked yet") }
                }
                _state.update { it.copy(projects = rows.sorted(it.sort, it.descending)) }
                entries.groupBy { it.server }.map { (server, group) -> launch { refresh(server, group) } }.joinAll()
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    private fun entries(): List<Entry> {
        val byId = servers.load().servers.associateBy { it.id }
        val profiles = actionProfiles.load()
        val settings = repositories.load()
        return projects.load().projects.map { project ->
            Entry(
                project, byId[project.serverId],
                android = runCatching { ProjectCommandBuilder.actionProfile(project, profiles).supportsApk }.getOrDefault(false),
                endpoint = runCatching { settings.endpoint(project.provider).also { it.web(project.githubRepository) } }.getOrNull(),
            )
        }
    }

    private suspend fun refresh(server: SshProfile?, entries: List<Entry>) {
        var output = ""
        var failure: String? = when {
            server == null -> "The project has no server"
            server.hostKeySha256.isBlank() -> "Check the server under Servers first"
            else -> null
        }
        val secret = server?.let { servers.loadSecret(it.id) }
        if (failure == null && secret.isNullOrBlank()) failure = "No sign-in data for this server"
        if (failure == null) {
            val script = ProjectProbeScript.build(entries.map {
                val repository = it.project.githubRepository.takeIf { name -> it.project.provider == GitProvider.GitHub && RepositoryEndpoint.validName(name) }
                ProjectProbeScript.Request(it.project.id, it.project.remotePath, it.android, it.project.apkPath, repository)
            })
            executor.execute(server!!, secret!!, GitSshAgent.wrap(script), interactiveSudo = false).collect { event ->
                when (event) {
                    is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) output += event.text
                    is CommandEvent.ConnectionFailed -> failure = event.message
                    else -> Unit
                }
            }
        }
        val reports = ProjectProbeScript.reports(output)
        entries.forEach { entry ->
            val report = reports[entry.project.id]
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
            _state.update { state ->
                state.copy(projects = state.projects.map { if (it.projectId == row.projectId) row else it }.sorted(state.sort, state.descending))
            }
        }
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
        val steps = check?.let {
            val known = entry.server?.let { server -> evidence.load(server, project) } ?: return@let null
            val installed = if (entry.android) InstalledPackage.read(getApplication(), known.packageName) else InstalledApp.NoPackage
            ProjectSteps.of(ProjectProbeScript.probe(it.report), entry.android, project.apkPath, known, installed)
        }
        val web = entry.endpoint?.let { runCatching { it.web(project.githubRepository) }.getOrNull() }
        return ProjectOverview(
            projectId = project.id, name = project.name, server = entry.server?.label ?: "No server", android = entry.android,
            steps = steps, mainAtMs = check?.let { ProjectProbeScript.probe(it.report).upstreamAtMs },
            pullRequests = check?.pullRequests, issues = check?.issues,
            pullRequestsUrl = web?.let { "$it/pulls" }, issuesUrl = web?.let { "$it/issues" },
            checkedAtMs = check?.atMs, error = problem,
        )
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
        const val KEY_SORT = "sort"
        const val KEY_DESCENDING = "descending"
        const val PROJECT = "project."
    }
}
