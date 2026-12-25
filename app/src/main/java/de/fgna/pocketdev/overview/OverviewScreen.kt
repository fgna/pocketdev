package de.fgna.pocketdev.overview

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.QuietButton

@Composable
fun OverviewScreen(
    onNavigate: (String) -> Unit,
    onOpen: (projectId: String) -> Unit,
    onGetApk: (projectId: String, app: ApkApp?) -> Unit,
    onUpdateServer: (String) -> Unit,
    onChecks: (projectId: String) -> Unit,
    vm: OverviewViewModel = viewModel(),
) {
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = HEADER_HEIGHT).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Overview", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                QuietButton(onClick = vm::refresh, enabled = !state.refreshing) { Text("Refresh") }
            }
        }
        PocketDevTabs("Overview", onNavigate)
        if (state.refreshing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        SortMenu(state, vm::sortBy)
        if (state.projects.isEmpty() && !state.refreshing) {
            Text("No projects configured yet.", modifier = Modifier.padding(horizontal = 12.dp))
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.projects, key = { it.projectId }) { ProjectCard(it, onOpen, onGetApk, onUpdateServer, onChecks) }
        }
    }
}

@Composable
private fun SortMenu(state: OverviewState, onSort: (OverviewSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun arrow(descending: Boolean) = if (descending) "↓" else "↑"
    Box(modifier = Modifier.padding(horizontal = 4.dp)) {
        QuietButton(onClick = { open = true }) { Text("Sort: ${state.sort.label} ${arrow(state.descending)}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            OverviewSort.entries.forEach { sort ->
                val current = sort == state.sort
                DropdownMenuItem(
                    text = { Text(if (current) "✓ ${sort.label} ${arrow(!state.descending)}" else sort.label) },
                    onClick = { open = false; onSort(sort) },
                )
            }
        }
    }
}

@Composable
private fun ProjectCard(project: ProjectOverview, onOpen: (String) -> Unit, onGetApk: (projectId: String, app: ApkApp?) -> Unit, onUpdateServer: (String) -> Unit, onChecks: (String) -> Unit) {
    val context = LocalContext.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Open project") { onOpen(project.projectId) }) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(project.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                StatusLabel(project)
            }
            Text(
                project.server + (project.mainAtMs?.let { " · main changed ${age(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = quiet,
            )
            StatusSteps(project)
            project.apps.forEach { AppLine(project, it) { onGetApk(project.projectId, it.app) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A missing number is not zero.
                project.pullRequestsUrl?.let { url -> QuietButton(onClick = { open(context, url) }) { Text("Pull requests ${project.pullRequests ?: "?"}") } }
                project.issuesUrl?.let { url -> QuietButton(onClick = { open(context, url) }) { Text("Issues ${project.issues ?: "?"}") } }
                if ((project.pullRequests ?: 0) > 0) QuietButton(onClick = { onChecks(project.projectId) }) { Text("Checks") }
                if (project.suggestion() == Suggestion.UPDATE_SERVER) TextButton(onClick = { onUpdateServer(project.projectId) }) { Text("Update server") }
                if (project.android && project.apps.isEmpty() && project.needsApk) {
                    TextButton(onClick = { onGetApk(project.projectId, null) }) { Text("Get APK") }
                }
            }
            project.checkedAtMs?.let { Text("Checked ${age(it)}", style = MaterialTheme.typography.bodySmall, color = quiet) }
        }
    }
}

/**
 * The same status in the project itself. The steps only appear if something is to be done.
 * [compact] also leaves them out while Get APK shows its own, unless the headline does not say enough.
 */
@Composable
internal fun ProjectStatus(project: ProjectOverview, compact: Boolean, onRefresh: () -> Unit) {
    val unclear = project.status == OverviewStatus.BLOCKED || project.status == OverviewStatus.UNKNOWN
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
        if (unclear || !compact && project.status != OverviewStatus.CURRENT) StatusSteps(project)
    }
}

@Composable
private fun StatusLabel(project: ProjectOverview) = Text(
    if (project.checking) "Checking…" else project.overall.label, style = MaterialTheme.typography.bodyMedium,
    color = statusColor(project.overall),
)

@Composable
private fun statusColor(status: OverviewStatus) = when (status) {
    OverviewStatus.CURRENT, OverviewStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    OverviewStatus.BLOCKED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun StatusSteps(project: ProjectOverview) {
    if (!project.checking) project.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    project.steps?.let { steps ->
        StepLine("Sync", steps.sync, project.error != null)
        steps.server?.let { StepLine("Server", it, project.error != null) }
        if (project.apps.isNotEmpty()) Unit else if (project.android) {
            StepLine("Build", steps.build, project.error != null)
            StepLine("Install", steps.install, project.error != null)
        } else {
            StepLine("APK", steps.build, false)
        }
    }
}

/** One of several apps: only what matters most, and the way to get it. */
@Composable
private fun AppLine(project: ProjectOverview, app: AppSteps, onGetApk: () -> Unit) {
    val own = project.of(app)
    val suggested = app.used && own.needsApk
    val open = listOf(app.build, app.install).firstOrNull { it.state != StepState.CURRENT }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(app.app.name, style = MaterialTheme.typography.bodyMedium)
            if (app.used) StepLine("APK", open ?: app.install, project.error != null)
            else Text("Not on this phone yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (suggested) TextButton(onClick = onGetApk) { Text("Get APK") }
        else if (!app.used) QuietButton(onClick = onGetApk) { Text("Get APK") }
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
