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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevNavigationMenu

@Composable
fun OverviewScreen(
    onNavigate: (String) -> Unit,
    terminalEnabled: Boolean,
    onOpen: (projectId: String) -> Unit,
    onGetApk: (projectId: String) -> Unit,
    onChecks: (projectId: String) -> Unit,
    vm: OverviewViewModel = viewModel(),
) {
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Overview", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::refresh, enabled = !state.refreshing) { Text("Refresh") }
                PocketDevNavigationMenu(onNavigate = onNavigate, terminalEnabled = terminalEnabled)
            }
        }
        if (state.refreshing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SortMenu(state, vm::sortBy)
        if (state.projects.isEmpty() && !state.refreshing) {
            Text("No projects configured yet.", modifier = Modifier.padding(horizontal = 12.dp))
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.projects, key = { it.projectId }) { ProjectCard(it, onOpen, onGetApk, onChecks) }
        }
    }
}

@Composable
private fun SortMenu(state: OverviewState, onSort: (OverviewSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun arrow(descending: Boolean) = if (descending) "↓" else "↑"
    Box(modifier = Modifier.padding(horizontal = 4.dp)) {
        TextButton(onClick = { open = true }) { Text("Sort: ${state.sort.label} ${arrow(state.descending)}") }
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
private fun ProjectCard(project: ProjectOverview, onOpen: (String) -> Unit, onGetApk: (String) -> Unit, onChecks: (String) -> Unit) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A missing number is not zero.
                project.pullRequestsUrl?.let { url -> TextButton(onClick = { open(context, url) }) { Text("Pull requests ${project.pullRequests ?: "?"}") } }
                project.issuesUrl?.let { url -> TextButton(onClick = { open(context, url) }) { Text("Issues ${project.issues ?: "?"}") } }
                if ((project.pullRequests ?: 0) > 0) TextButton(onClick = { onChecks(project.projectId) }) { Text("Checks") }
                if (project.android && project.steps != null && project.status != OverviewStatus.CURRENT && project.status != OverviewStatus.BLOCKED) {
                    TextButton(onClick = { onGetApk(project.projectId) }) { Text("Get APK") }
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
            }
            TextButton(onClick = onRefresh, enabled = !project.checking) { Text("Refresh") }
        }
        if (unclear || !compact && project.status != OverviewStatus.CURRENT) StatusSteps(project)
    }
}

@Composable
private fun StatusLabel(project: ProjectOverview) = Text(
    if (project.checking) "Checking…" else project.status.label, style = MaterialTheme.typography.bodyMedium,
    color = statusColor(project.status),
)

@Composable
private fun statusColor(status: OverviewStatus) = when (status) {
    OverviewStatus.CURRENT -> MaterialTheme.colorScheme.tertiary
    OverviewStatus.BLOCKED -> MaterialTheme.colorScheme.error
    OverviewStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun StatusSteps(project: ProjectOverview) {
    if (!project.checking) project.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    project.steps?.let { steps ->
        StepLine("Sync", steps.sync, project.error != null)
        if (project.android) {
            StepLine("Build", steps.build, project.error != null)
            StepLine("Install", steps.install, project.error != null)
        } else {
            StepLine("APK", steps.build, false)
        }
    }
}

@Composable
private fun StepLine(name: String, step: Step, outdated: Boolean) {
    val (symbol, color) = when (step.state) {
        StepState.CURRENT -> "✓" to MaterialTheme.colorScheme.tertiary
        StepState.PENDING -> "→" to MaterialTheme.colorScheme.primary
        StepState.BLOCKED -> "✕" to MaterialTheme.colorScheme.error
        StepState.NOT_APPLICABLE -> "–" to MaterialTheme.colorScheme.onSurfaceVariant
        StepState.UNKNOWN -> "?" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (outdated) "?" else symbol, style = MaterialTheme.typography.bodySmall, color = if (outdated) MaterialTheme.colorScheme.onSurfaceVariant else color)
        Text("$name · ${step.text}" + if (outdated) " (last known)" else "", style = MaterialTheme.typography.bodySmall)
    }
}

private fun age(atMs: Long): String {
    val now = System.currentTimeMillis()
    if (now - atMs in 0 until DateUtils.MINUTE_IN_MILLIS) return "just now"
    return DateUtils.getRelativeTimeSpanString(atMs, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }
}
