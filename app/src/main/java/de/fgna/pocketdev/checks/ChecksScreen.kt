package de.fgna.pocketdev.checks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.StageLine
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import de.fgna.pocketdev.workflow.StageStatus

@Composable
fun ChecksScreen(
    project: String,
    state: ProjectChecks,
    onNavigate: (String) -> Unit,
    /** Overview or Workspace, from where this was opened. */
    selectedPage: String,
    onRefresh: () -> Unit,
    onOpen: (Candidate) -> Unit,
    onClose: () -> Unit,
    onLevel: (CheckLevel) -> Unit,
    onToggle: (checkId: String) -> Unit,
    onReason: (String) -> Unit,
    onRun: (reuse: Boolean) -> Unit,
    onStop: () -> Unit,
    onReady: () -> Unit,
    onPullRequest: () -> Unit,
    onMerge: () -> Unit,
    /** The next step after a merge: Get APK, or null for a project without an app. */
    onGetApk: (() -> Unit)?,
    /** The app does not contain the latest merge yet. */
    needsApk: Boolean = true,
) {
    LaunchedEffect(Unit) { if (state.running == null) onRefresh() }
    val details = state.details
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = HEADER_HEIGHT).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Checks · $project", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                QuietButton(onClick = { if (details == null) onRefresh() else onOpen(details.candidate) }, enabled = !state.loading && state.running == null) { Text("Refresh") }
            }
        }
        PocketDevTabs(selectedPage, onNavigate)
        if (state.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (details == null) Candidates(state, onOpen, onGetApk, needsApk) else Details(state, details, onClose, onLevel, onToggle, onReason, onRun, onStop, onReady, onPullRequest, onMerge)
        }
    }
}

@Composable
private fun Candidates(state: ProjectChecks, onOpen: (Candidate) -> Unit, onGetApk: (() -> Unit)?, needsApk: Boolean) {
    val (pulls, branches) = state.candidates.partition { it.pullRequest != null }
    if (!state.pullRequestsKnown) Quiet("Pull requests need the GitHub command line tool (gh), signed in on the server.")
    if (state.candidates.isEmpty() && !state.loading && state.error == null) Text("Nothing to check: no other branch than the main one.")
    if (pulls.isNotEmpty()) PocketDevSectionLabel("Pull requests")
    pulls.forEach { CandidateCard(it, state, onOpen) }
    if (branches.isNotEmpty()) PocketDevSectionLabel("Other branches")
    branches.forEach { CandidateCard(it, state, onOpen) }
    val merged = state.runs.filter { it.merged != null }.sortedByDescending { it.merged!!.atMs }
    if (merged.isNotEmpty()) PocketDevSectionLabel("Merged")
    merged.take(5).forEachIndexed { index, run -> MergedCard(run, onGetApk.takeIf { index == 0 }, needsApk) }
}

@Composable
private fun MergedCard(run: CheckRun, onGetApk: (() -> Unit)?, needsApk: Boolean) {
    val merged = run.merged ?: return
    var open by remember(run.revision) { mutableStateOf(false) }
    Card(modifier = Modifier.clickable { open = !open }) {
        Text(run.name(), style = MaterialTheme.typography.titleMedium)
        Quiet("${run.revision.base} ${merged.commit.take(7)} · ${android.text.format.DateUtils.getRelativeTimeSpanString(merged.atMs)}")
        when (merged.asChecked) {
            true -> Quiet("${run.summary()}. The merged files are the checked ones.")
            false -> Text("The merged files differ from the checked ones. Check ${run.revision.base} again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            null -> Quiet(run.summary())
        }
        if (open) run.results.forEach { Quiet("${it.name}: ${if (it.passed) "passed" else "skipped"}") }
        onGetApk?.let { SuggestedButton(needsApk, modifier = Modifier.fillMaxWidth(), onClick = it) { Text("Get APK") } }
    }
}

private fun CheckRun.name() = pullRequest?.let { "#$it $title" } ?: revision.branch

@Composable
private fun CandidateCard(candidate: Candidate, state: ProjectChecks, onOpen: (Candidate) -> Unit) {
    val run = state.runOf(candidate.branch)
    Card(modifier = Modifier.clickable(enabled = !state.loading, role = Role.Button) { onOpen(candidate) }) {
        Text(
            candidate.pullRequest?.let { "#$it ${candidate.title}" } ?: candidate.branch,
            style = MaterialTheme.typography.titleMedium,
        )
        Quiet(listOfNotNull("${candidate.branch} → ${candidate.base}".takeIf { candidate.pullRequest != null }, "Draft".takeIf { candidate.draft }, candidate.head.take(7)).joinToString(" · "))
        Quiet(when {
            run == null -> "Not checked"
            run === state.running -> "Checking…"
            run.revision.head != candidate.head -> "Changed since the last check"
            else -> run.summary()
        })
    }
}

/** What the latest run says about its own revision. Whether it is still valid is decided when the candidate is opened. */
private fun CheckRun.summary(): String {
    val skipped = results.count { it.status == StageStatus.SKIPPED }
    return when {
        openFailures.isNotEmpty() -> "Failed: ${results.filter { it.id in openFailures }.joinToString { it.name }}"
        problem != null -> problem.lineSequence().first()
        finishedAtMs == null -> "The checks did not finish"
        results.all { it.status == StageStatus.SKIPPED } -> "All checks skipped"
        else -> "Passed" + if (skipped > 0) ", skipped: $skipped" else ""
    }
}

@Composable
private fun Details(
    state: ProjectChecks,
    details: CandidateDetails,
    onClose: () -> Unit,
    onLevel: (CheckLevel) -> Unit,
    onToggle: (String) -> Unit,
    onReason: (String) -> Unit,
    onRun: (Boolean) -> Unit,
    onStop: () -> Unit,
    onReady: () -> Unit,
    onPullRequest: () -> Unit,
    onMerge: () -> Unit,
) {
    val candidate = details.candidate
    val assessment = details.assessment
    val policy = assessment.policy
    val running = state.running
    val here = running?.revision == details.revision
    QuietButton(onClick = onClose) { Text("‹ All branches") }
    Card {
        Text(candidate.pullRequest?.let { "#$it ${candidate.title}" } ?: candidate.branch, style = MaterialTheme.typography.titleMedium)
        Quiet("${details.revision.branch} ${details.revision.head.take(7)} → ${details.revision.base} ${details.revision.baseCommit.take(7)}")
        var showFiles by remember(details.revision) { mutableStateOf(false) }
        val files = details.files
        Quiet(if (files == null) "Very many changed files" else "Changed files: ${files.size}" + if (showFiles) " ▴" else " ▾",
            modifier = Modifier.clickable(enabled = files != null) { showFiles = !showFiles })
        if (showFiles) Text(files.orEmpty().take(200).joinToString("\n"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        if (!details.fromRepository) Quiet("The repository has no ${CheckPolicy.FILE}, so Test and Build of the project have to pass.")
        if (details.firstRules) Quiet("The rules come from this branch, because ${details.revision.base} has none yet.")
    }
    if (!here) Card {
        Text("Recommended: ${assessment.recommended.label}", style = MaterialTheme.typography.titleMedium)
        Quiet(assessment.reason)
        val level = assessment.levelOf(details.selected)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CheckLevel.entries.forEach {
                FilterChip(
                    selected = it == level, onClick = { onLevel(it) }, label = { Text(it.label) },
                    enabled = running == null && assessment.refusal(assessment.selection(it)) == null,
                )
            }
        }
        policy.checks.forEach { check ->
            val required = check.id in assessment.required
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(check.id in details.selected, enabled = running == null && !required, role = Role.Checkbox) { onToggle(check.id) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = check.id in details.selected, onCheckedChange = null, enabled = running == null && !required, modifier = Modifier.padding(vertical = 8.dp))
                Column {
                    Text(check.name + if (required) " · required" else "", style = MaterialTheme.typography.bodyMedium)
                    Quiet(check.command)
                }
            }
        }
        if (assessment.belowRecommendation(details.selected)) OutlinedTextField(
            value = details.reason, onValueChange = onReason, label = { Text("Why skip these? (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        val refusal = assessment.refusal(details.selected)
        if (running != null) Quiet("Checks of ${running.revision.branch} are still running.")
        val checked = state.runOf(details.revision.branch)?.revision == details.revision
        SuggestedButton(!checked, modifier = Modifier.fillMaxWidth(), enabled = running == null && !state.loading && refusal == null, onClick = { onRun(true) }) {
            Text(if (details.selected.isEmpty()) "Record as skipped" else "Run checks")
        }
    }
    val run = (if (here) running else state.runOf(details.revision.branch)) ?: return
    Card {
        Text(if (here) "Running" else "Result", style = MaterialTheme.typography.titleMedium)
        if (run.revision != details.revision) Text("For an earlier state, so it no longer counts.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (!here) {
            val blocker = run.blocker(details.revision, assessment)
            Text(
                blocker ?: "Nothing stands in the way of a merge", style = MaterialTheme.typography.bodyMedium,
                color = if (blocker == null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
            )
        }
        var opened by remember(details.revision) { mutableStateOf<String?>(null) }
        run.results.forEach { result ->
            val time = result.durationMs?.let { " in ${if (it < 60_000) "${(it + 500) / 1000} s" else "${it / 60_000} min ${it % 60_000 / 1000} s"}" }.orEmpty()
            val text = when (result.status) {
                StageStatus.PENDING -> "Pending"
                StageStatus.RUNNING -> "In progress"
                StageStatus.PASSED -> "Passed$time"
                StageStatus.REUSED -> "Already passed"
                StageStatus.SKIPPED -> "Skipped"
                StageStatus.FAILED -> "Failed$time"
                StageStatus.CANCELLED -> "Not finished"
            }
            StageLine(result.name + if (result.required) " (required)" else "", result.status, text, result.note, result.output, opened == result.id) {
                opened = result.id.takeIf { it != opened }
            }
        }
        if (here) {
            Quiet(state.step + "…")
            state.output?.combinedOutput?.trim()?.takeIf { it.isNotEmpty() }?.let {
                Text(it.takeLast(1_500), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onStop) { Text("Stop") }
        } else {
            Quiet("Chosen: ${run.level} · ${run.rationale}")
            if (run.revision == details.revision && run.results.any { it.passed }) {
                QuietButton(enabled = running == null && !state.loading, onClick = { onRun(false) }) { Text("Run everything selected again") }
            }
        }
    }
    if (!here) {
        if (details.canOpenPullRequest) PullRequestCard(state, details, run, onPullRequest)
        MergeCard(state, details, run, onReady, onMerge)
    }
}

/** A merge goes through a pull request, so that GitHub's own rules count. */
@Composable
private fun PullRequestCard(state: ProjectChecks, details: CandidateDetails, run: CheckRun, onPullRequest: () -> Unit) {
    var asking by remember(details.revision) { mutableStateOf(false) }
    val passed = run.blocker(details.revision, details.assessment) == null
    Card {
        Text("Merge", style = MaterialTheme.typography.titleMedium)
        Quiet("This branch needs a pull request first.")
        SuggestedButton(passed, modifier = Modifier.fillMaxWidth(), enabled = passed && state.running == null && !state.loading, onClick = { asking = true }) { Text("Create pull request") }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Create a pull request?") },
        text = { Text("${details.revision.branch} → ${details.revision.base}\nIt is visible to everyone who can see the repository on GitHub.") },
        confirmButton = { QuietButton(onClick = { asking = false; onPullRequest() }) { Text("Create") } },
        dismissButton = { QuietButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}

@Composable
private fun MergeCard(state: ProjectChecks, details: CandidateDetails, run: CheckRun, onReady: () -> Unit, onMerge: () -> Unit) {
    val pull = details.pullRequest ?: return
    val free = state.running == null && !state.loading
    var asking by remember(details.revision) { mutableStateOf(false) }
    Card {
        Text("Merge", style = MaterialTheme.typography.titleMedium)
        Quiet("Review: ${pull.reviewText}")
        val blocker = details.mergeBlocker(run)
        blocker?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        if (state.merging) Quiet("Merging…")
        if (pull.draft) OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = free, onClick = onReady) { Text("Mark as ready for review") }
        else SuggestedButton(blocker == null, modifier = Modifier.fillMaxWidth(), enabled = free && blocker == null, onClick = { asking = true }) { Text("Merge into ${details.revision.base}") }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Merge #${pull.number} into ${details.revision.base}?") },
        text = {
            fun names(of: List<CheckResult>) = of.joinToString { it.name }.ifEmpty { "none" }
            val (passed, others) = run.results.partition { it.passed }
            Text("${details.revision.branch} ${details.revision.head.take(7)}\nPassed: ${names(passed)}\nSkipped: ${names(others)}\nAs ${pull.method?.label}")
        },
        confirmButton = { QuietButton(onClick = { asking = false; onMerge() }) { Text("Merge") } },
        dismissButton = { QuietButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}

@Composable
internal fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = PocketDevHairlineSurface(modifier = modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
}

@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier = modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
