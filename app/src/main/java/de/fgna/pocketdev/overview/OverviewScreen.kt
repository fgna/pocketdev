package de.fgna.pocketdev.overview

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.fgna.pocketdev.R
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import de.fgna.pocketdev.data.ApkRecovery
import kotlinx.coroutines.delay

@Composable
fun OverviewScreen(
    work: Map<String, String>,
    onNavigate: (String) -> Unit,
    onOpen: (projectId: String) -> Unit,
    onGetApk: (projectId: String, app: ApkApp?) -> Unit,
    onUpdateServer: (String) -> Unit,
    onChecks: (projectId: String) -> Unit,
    onBranch: (projectId: String, OwnBranch) -> Unit,
    onOpenApk: (projectId: String, path: String) -> Unit,
    vm: OverviewViewModel = viewModel(),
    onPrepare: (String, String) -> Unit = { _, _ -> },
    failures: Map<String, String> = emptyMap(),
    nightshift: NightshiftState = NightshiftState(),
    onNightshift: (queue: Boolean) -> Unit = {},
    onNightshiftRefresh: () -> Unit = {},
    recoveries: Map<String, ApkRecovery> = emptyMap(),
    recovered: Set<String> = emptySet(),
    hasServer: Boolean = true,
    onStart: () -> Unit = {},
    onClone: (projectId: String) -> Unit = {},
    onEdit: (projectId: String) -> Unit = {},
) {
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, nightshift.enabled, nightshift.serverId) {
        if (nightshift.enabled) owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                onNightshiftRefresh()
                delay(15_000)
            }
        }
    }
    OverviewContent(state, onNavigate, onOpen, onGetApk, onUpdateServer, onChecks, onBranch, vm::sortBy,
        { vm.refresh(); if (nightshift.enabled) onNightshiftRefresh() }, work, onPrepare, failures, onOpenApk, nightshift, onNightshift,
        recoveries, recovered, hasServer, onStart, onClone, onEdit)
}

@Composable
internal fun OverviewContent(
    state: OverviewState,
    onNavigate: (String) -> Unit,
    onOpen: (projectId: String) -> Unit,
    onGetApk: (projectId: String, app: ApkApp?) -> Unit,
    onUpdateServer: (String) -> Unit,
    onChecks: (projectId: String) -> Unit,
    onBranch: (projectId: String, OwnBranch) -> Unit,
    onSort: (OverviewSort) -> Unit,
    onRefresh: () -> Unit,
    /** What runs in a project, by its id. */
    work: Map<String, String> = emptyMap(),
    onPrepare: (String, String) -> Unit = { _, _ -> },
    /** What failed last in a project, by its id. */
    failures: Map<String, String> = emptyMap(),
    onOpenApk: (projectId: String, path: String) -> Unit = { _, _ -> },
    nightshift: NightshiftState = NightshiftState(),
    onNightshift: (queue: Boolean) -> Unit = {},
    recoveries: Map<String, ApkRecovery> = emptyMap(),
    recovered: Set<String> = emptySet(),
    hasServer: Boolean = true,
    /** Adds the first project, or the server that it needs. */
    onStart: () -> Unit = {},
    onClone: (projectId: String) -> Unit = {},
    onEdit: (projectId: String) -> Unit = {},
) {
    val summary = OverviewSummary.of(state.projects)
    val (working, current) = summary.current.partition { it.projectId in work || it.projectId in recoveries }
    // With nothing else to show, the projects themselves are more useful than their number.
    var showCurrent by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val expanded = showCurrent ?: (summary.current.size == state.projects.size)
    // Null while the search is closed.
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    val query = search?.trim()?.takeIf { it.isNotEmpty() && state.projects.isNotEmpty() }
    BackHandler(enabled = search != null) { search = null }
    val list = rememberLazyListState()
    // Otherwise the list keeps the row that was on top and hides better matches above it.
    var shown by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query != shown) list.scrollToItem(0)
        shown = query
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = HEADER_HEIGHT).padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Overview", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (state.projects.isNotEmpty()) {
                        if (search == null) IconButton(onClick = { search = "" }) { Icon(painterResource(R.drawable.ic_search), contentDescription = "Search projects") }
                        SortMenu(state, onSort)
                    }
                }
            }
            PocketDevTabs("Overview", onNavigate)
            if (state.refreshing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (state.projects.isNotEmpty()) search?.let { SearchField(it, onChange = { text -> search = text }, onClose = { search = null }) }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 16.dp)) {
                fun rows(projects: List<ProjectOverview>, server: Boolean = false) = items(projects, key = { it.projectId }) {
                    ProjectRow(it, work[it.projectId], failures[it.projectId], state.sort, onOpen, onGetApk, onUpdateServer, onChecks, onBranch, onPrepare, onOpenApk, recoveries[it.projectId], it.projectId in recovered, onClone, onEdit, server)
                }
                if (query != null) {
                    val found = summary.all.filter { it.matches(query) }
                    if (found.isEmpty()) item(key = "nothing") {
                        Text("No project matches “$query”.", modifier = Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Projects on several servers may have the same name.
                    rows(found, server = state.projects.distinctBy { it.server }.size > 1)
                    return@LazyColumn
                }
                item(key = "summary") {
                    Column(modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)) {
                        // Until the first check has ended, "No projects yet" could be wrong.
                        if (state.projects.isNotEmpty() || !state.refreshing) summary.headline?.let {
                            Text(it, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        }
                        if (state.projects.isEmpty() && !state.refreshing) SuggestedButton(true, onClick = onStart, modifier = Modifier.padding(top = 12.dp)) {
                            Text(if (hasServer) "Add a project" else "Set up a server")
                        } else Row(verticalAlignment = Alignment.CenterVertically) {
                            val oldest = state.projects.mapNotNull { it.checkedAtMs }.minOrNull()
                            Text(
                                if (state.refreshing) "Checking…" else oldest?.let { "Checked ${age(it)}" }.orEmpty(), modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            QuietButton(onClick = onRefresh, enabled = !state.refreshing) { Text("Refresh") }
                        }
                    }
                }
                val board = nightshift.board
                if (nightshift.enabled && nightshift.setup == null && nightshift.error == null && board != null && board.repositories.isNotEmpty() &&
                    (board.active || board.capacity && !nightshift.acting)) item(key = "nightshift") {
                    if (board.active) {
                        Column(modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open Nightshift") { onNightshift(false) }
                            .heightIn(min = 64.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                            Text(if (board.running.isEmpty()) "Nightshift: run active" else "Nightshift: ${board.workingTitle}", style = MaterialTheme.typography.titleMedium)
                            board.doing?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            board.running.forEach {
                                Text("${it.repository} #${it.number}: ${it.title}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                it.stepInWords?.let { step -> Text(step, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    } else SuggestedButton(true, modifier = Modifier.fillMaxWidth(), onClick = { onNightshift(true) }) {
                        Text("Nightshift: capacity available — queue issues")
                    }
                }
                rows(summary.new)
                rows(summary.unclear)
                // What runs is never folded away.
                rows(working)
                if (current.isNotEmpty() && current.size < state.projects.size) item(key = "current") {
                    val number = current.size
                    Fold(
                        if (number == 1) "1 more is up to date" else "$number more are up to date", current.joinToString { it.name }.takeUnless { expanded },
                        expanded, modifier = Modifier.clickable(onClickLabel = if (expanded) "Hide" else "Show") { showCurrent = !expanded },
                    )
                }
                if (expanded || current.size == state.projects.size) rows(current)
            }
        }
    }
}

@Composable
private fun SearchField(text: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = text, onValueChange = onChange, singleLine = true, placeholder = { Text("Name or repository") },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        trailingIcon = { IconButton(onClick = onClose) { Icon(painterResource(R.drawable.ic_clear), contentDescription = "Clear search") } },
    )
}

@Composable
private fun SortMenu(state: OverviewState, onSort: (OverviewSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun arrow(descending: Boolean) = if (descending) "↓" else "↑"
    Box {
        IconButton(onClick = { open = true }) { Icon(painterResource(R.drawable.ic_more), contentDescription = "Sort projects") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            OverviewSort.entries.forEach { sort ->
                DropdownMenuItem(
                    text = { Text(if (sort == state.sort) "✓ ${sort.label} ${arrow(!state.descending)}" else "Sort by ${sort.label.lowercase()}") },
                    onClick = { open = false; onSort(sort) },
                )
            }
        }
    }
}

@Composable
private fun Fold(title: String, detail: String?, expanded: Boolean, modifier: Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(modifier = modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = quiet)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
        }
        Text(if (expanded) "▴" else "▾", style = MaterialTheme.typography.titleLarge, color = quiet, modifier = Modifier.padding(horizontal = 20.dp).clearAndSetSemantics { })
    }
}

/** One line for each project. Tapping it opens the project; everything else that is known about it is under the arrow. */
@Composable
private fun ProjectRow(
    project: ProjectOverview, work: String?, failure: String?, sort: OverviewSort,
    onOpen: (String) -> Unit, onGetApk: (projectId: String, app: ApkApp?) -> Unit, onUpdateServer: (String) -> Unit, onChecks: (String) -> Unit,
    onBranch: (String, OwnBranch) -> Unit,
    onPrepare: (String, String) -> Unit,
    onOpenApk: (projectId: String, path: String) -> Unit,
    recovery: ApkRecovery?,
    recovered: Boolean,
    onClone: (projectId: String) -> Unit,
    onEdit: (projectId: String) -> Unit,
    showServer: Boolean = false,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    val line = project.line
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val current = project.overall == OverviewStatus.CURRENT
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(modifier = Modifier.heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f).clickable(onClickLabel = "Open project") { onOpen(project.projectId) }.heightIn(min = 64.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                Text(project.name, style = MaterialTheme.typography.titleMedium)
                if (showServer && !details) Text(project.server, style = MaterialTheme.typography.bodySmall, color = quiet)
                val text = when {
                    recovery != null -> recovery.message
                    recovered -> "Get APK recovered"
                    current -> project.mainAtMs?.let { "main changed ${age(it)}" }
                    else -> line.reason
                }
                val problem = !project.checking && (project.error != null || project.overall == OverviewStatus.BLOCKED)
                val going = work ?: "Checking…".takeIf { project.checking && recovery == null }
                if (going != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), color = quiet, strokeWidth = 2.dp)
                    Text(going, style = MaterialTheme.typography.bodyMedium, color = if (work != null) MaterialTheme.colorScheme.onSurface else quiet)
                } else text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (problem) MaterialTheme.colorScheme.error else quiet) }
                // As long as something is left to do. A blocked project already says why.
                if (going == null && !current && !problem) failure?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                // Otherwise the order would have no visible reason.
                when (sort) {
                    OverviewSort.PULL_REQUESTS -> "Pull requests ${project.pullRequests ?: "?"}"
                    OverviewSort.ISSUES -> "Issues ${project.issues ?: "?"}"
                    else -> null
                }?.takeIf { !details }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
            }
            val branch = project.steps?.branch?.takeIf { it.next == line.action } ?: OwnBranch("main", Suggestion.PULL).takeIf { line.action == Suggestion.PULL }
            // A button only appears if this project needs it, so it always stands out.
            when {
                // What just ran may have changed the state, so nothing is offered before it is known.
                work != null -> Unit
                recovery != null -> SuggestedButton(true, onClick = { onGetApk(project.projectId, null) }) { Text(recovery.action) }
                project.checking -> Unit
                project.status == OverviewStatus.BLOCKED -> ResolveBranch(project, onPrepare)
                branch != null -> SuggestedButton(true, onClick = { onBranch(project.projectId, branch) }) { Text(branch.next.branchLabel) }
                line.action == Suggestion.UPDATE_SERVER -> SuggestedButton(true, onClick = { onUpdateServer(project.projectId) }) { Text("Update server") }
                project.android && line.action == Suggestion.INSTALL && line.localApk != null ->
                    SuggestedButton(true, onClick = { onOpenApk(project.projectId, line.localApk) }) { Text("Open APK") }
                project.android && (line.action == Suggestion.GET_APK || line.action == Suggestion.INSTALL) ->
                    SuggestedButton(true, onClick = { onGetApk(project.projectId, line.app) }) { Text("Get APK") }
            }
            IconButton(onClick = { details = !details }, modifier = Modifier.semantics { contentDescription = if (details) "Hide details of ${project.name}" else "Details of ${project.name}" }) {
                Text(if (details) "▴" else "▾", style = MaterialTheme.typography.titleLarge, color = quiet, modifier = Modifier.clearAndSetSemantics { })
            }
        }
        if (project.folderMissing && work == null && recovery == null && !project.checking) MissingFolder(project, { onClone(project.projectId) }, { onEdit(project.projectId) })
        if (details) ProjectDetails(project, work != null || project.checking || recovery != null, onGetApk, onChecks)
    }
}

/** A wrong path and a checkout that was never made look the same, so both ways out are offered. */
@Composable
internal fun MissingFolder(project: ProjectOverview, onClone: () -> Unit, onEdit: () -> Unit, enabled: Boolean = true) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val next = project.suggestion()
    if (next == Suggestion.CLONE) SuggestedButton(true, onClick = onClone, enabled = enabled) { Text("Clone repository") }
    SuggestedButton(next == Suggestion.SET_FOLDER, onClick = onEdit, enabled = enabled) { Text("Change folder") }
}

@Composable
internal fun ResolveBranch(project: ProjectOverview, onPrepare: (String, String) -> Unit, enabled: Boolean = true) {
    val sync = project.steps?.sync ?: return
    val help = sync.help ?: return
    if (project.error != null || project.checking) return
    var choosing by remember(project.projectId, sync) { mutableStateOf(false) }
    SuggestedButton(true, onClick = { choosing = true }, enabled = enabled) { Text("Resolve") }
    if (!choosing) return
    fun prepare(command: String) {
        choosing = false
        onPrepare(project.projectId, command)
    }
    AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(project.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(sync.text)
                Text("Review the command in a new terminal before sending it.")
                QuietButton(onClick = { prepare(help.claude) }) { Text("Ask Claude") }
                QuietButton(onClick = { prepare(help.codex) }) { Text("Ask Codex") }
                help.setAsideCommand?.let { command ->
                    QuietButton(onClick = { prepare(command) }) { Text("Set edits aside and pull") }
                    Text("All local edits go into the Git stash, new files too. “git stash pop” brings them back.")
                }
                help.switchCommand?.let { command ->
                    QuietButton(onClick = { prepare(command) }) { Text("Switch to ${help.main}") }
                    Text("Your branch and its commits stay in place.")
                }
            }
        },
        confirmButton = { QuietButton(onClick = { choosing = false }) { Text("Cancel") } },
    )
}

@Composable
private fun ProjectDetails(project: ProjectOverview, working: Boolean, onGetApk: (projectId: String, app: ApkApp?) -> Unit, onChecks: (String) -> Unit) {
    val context = LocalContext.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            listOfNotNull(project.server, project.mainAtMs?.let { "main changed ${age(it)}" }, project.checkedAtMs?.let { "checked ${age(it)}" }).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = quiet,
        )
        StatusSteps(project)
        project.apps.forEach { AppLine(project, it, working) { onGetApk(project.projectId, it.app) } }
        FlowRow {
            // A missing number is not zero.
            project.pullRequestsUrl?.let { url -> QuietButton(onClick = { open(context, url) }) { Text("Pull requests ${project.pullRequests ?: "?"}") } }
            project.issuesUrl?.let { url -> QuietButton(onClick = { open(context, url) }) { Text("Issues ${project.issues ?: "?"}") } }
            if ((project.pullRequests ?: 0) > 0) QuietButton(onClick = { onChecks(project.projectId) }) { Text("Checks") }
        }
    }
}

/**
 * The same status in the project itself. The steps only appear if something is to be done.
 */
@Composable
internal fun ProjectStatus(project: ProjectOverview, onRefresh: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    (if (project.status == OverviewStatus.CURRENT) "✓ " else "") + project.headline,
                    style = MaterialTheme.typography.titleMedium, color = statusColor(project.status),
                )
                Text(
                    if (project.checking) "Checking…" else project.checkedAtMs?.let { "Checked ${age(it)}" } ?: "Not checked yet",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Without the steps below, nothing else would tell that the app was updated in the meantime.
                if (project.status == OverviewStatus.CURRENT) project.steps?.install?.by?.let {
                    Text("Installed by ${it.text()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            QuietButton(onClick = onRefresh, enabled = !project.checking) { Text("Refresh") }
        }
        if (project.status != OverviewStatus.CURRENT) StatusSteps(project)
    }
}

@Composable
private fun statusColor(status: OverviewStatus) = when (status) {
    OverviewStatus.CURRENT, OverviewStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    OverviewStatus.BLOCKED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.primary
}

/** Nothing can be done before the reason is known. */
internal val ProjectOverview.unclear get() = status == OverviewStatus.BLOCKED || status == OverviewStatus.UNKNOWN

@Composable
internal fun StatusSteps(project: ProjectOverview) {
    if (!project.checking) project.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    project.steps?.let { steps ->
        StepLine("Sync", steps.sync, project.error != null)
        IncomingPullRequests(project)
        steps.server?.let { StepLine("Server", it, project.error != null) }
        if (project.apps.isNotEmpty()) Unit else if (project.android) {
            StepLine("Build", steps.build, project.error != null)
            StepLine("Install", steps.install, project.error != null)
        } else {
            StepLine("APK", steps.build, false)
        }
    }
}

/** A short preview beside the commit summary; longer lists stay behind one tap. */
@Composable
private fun IncomingPullRequests(project: ProjectOverview) {
    val pulls = project.incomingPullRequests
    if (pulls.isEmpty()) return
    val context = LocalContext.current
    var expanded by rememberSaveable(project.projectId, pulls) { mutableStateOf(false) }
    Column {
        (if (expanded) pulls else pulls.take(2)).forEach { pull ->
            val url = project.pullRequestsUrl?.removeSuffix("/pulls")?.let { "$it/pull/${pull.number}" }
            QuietButton(onClick = { url?.let { open(context, it) } }, enabled = url != null) {
                Text("#${pull.number} · ${pull.title}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (pulls.size > 2) QuietButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Show fewer pull requests" else "Show all ${pulls.size} pull requests")
        }
    }
}

/** One of several apps: only what matters most, and the way to get it. */
@Composable
private fun AppLine(project: ProjectOverview, app: AppSteps, working: Boolean, onGetApk: () -> Unit) {
    val offered = !working && (!app.used || project.of(app).needsApk)
    val open = listOf(app.build, app.install).firstOrNull { it.state != StepState.CURRENT }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(app.app.name, style = MaterialTheme.typography.bodyMedium)
            if (app.used) StepLine("APK", open ?: app.install, project.error != null)
            else Text("Not on this phone yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (offered) QuietButton(onClick = onGetApk) { Text("Get APK") }
    }
}

@Composable
private fun StepLine(name: String, step: Step, outdated: Boolean) {
    val (symbol, color) = when (step.state) {
        StepState.CURRENT -> "✓" to MaterialTheme.colorScheme.onSurfaceVariant
        StepState.PENDING -> "→" to MaterialTheme.colorScheme.primary
        StepState.BLOCKED -> "✕" to MaterialTheme.colorScheme.error
        StepState.NOT_APPLICABLE -> "–" to MaterialTheme.colorScheme.onSurfaceVariant
        StepState.UNKNOWN -> "?" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (outdated) "?" else symbol, style = MaterialTheme.typography.bodySmall, color = if (outdated) MaterialTheme.colorScheme.onSurfaceVariant else color)
        Text("$name · ${step.text}" + (step.by?.let { " · by ${it.text()}" } ?: "") + if (outdated) " (last known)" else "", style = MaterialTheme.typography.bodySmall)
    }
}

/** What the button for a branch says. */
internal val Suggestion.branchLabel get() = when (this) {
    Suggestion.PUSH_BRANCH -> "Push branch"
    Suggestion.CHECK_BRANCH -> "Check branch"
    else -> "Pull main"
}

internal fun OtherInstaller.text() = "$name · ${age(atMs)}"

private fun age(atMs: Long): String {
    val now = System.currentTimeMillis()
    if (now - atMs in 0 until DateUtils.MINUTE_IN_MILLIS) return "just now"
    return DateUtils.getRelativeTimeSpanString(atMs, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }
}
