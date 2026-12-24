package de.fgna.pocketdev.acceptance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.checks.Card
import de.fgna.pocketdev.checks.Quiet
import de.fgna.pocketdev.diagnostics.DiagnosticIssueDraft
import de.fgna.pocketdev.ui.PocketDevNavigationMenu
import de.fgna.pocketdev.ui.PocketDevSectionLabel

@Composable
internal fun AcceptanceScreen(
    project: String,
    state: ProjectAcceptance,
    onNavigate: (String) -> Unit,
    terminalEnabled: Boolean,
    onRefresh: () -> Unit,
    onOpen: (AcceptanceItem) -> Unit,
    onNote: (String) -> Unit,
    onAnswer: (Verdict) -> Unit,
    onReview: (issue: Int) -> Unit,
    onReviewText: (String) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onClose: () -> Unit,
    onDefect: (DiagnosticIssueDraft) -> Unit,
) {
    LaunchedEffect(Unit) { if (state.current == null && state.review == null) onRefresh() }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Owner checks · $project", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (state.current == null && state.review == null) TextButton(onClick = onRefresh, enabled = !state.loading) { Text("Refresh") }
                PocketDevNavigationMenu(onNavigate = onNavigate, terminalEnabled = terminalEnabled)
            }
        }
        if (state.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        // Every check starts at the top.
        key(state.current?.key, state.review?.issue) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }
                when {
                    state.review != null -> ReviewView(state, state.review, onReviewText, onSave, onClose, onDefect)
                    state.current != null -> ItemView(state, state.current, onNote, onAnswer, onClose)
                    else -> IssueList(state, onOpen, onReview, onDiscard)
                }
            }
        }
    }
}

@Composable
private fun IssueList(state: ProjectAcceptance, onOpen: (AcceptanceItem) -> Unit, onReview: (Int) -> Unit, onDiscard: () -> Unit) {
    val version = state.version ?: return
    Quiet("Tested: ${version.label}")
    if (state.outdated) Card {
        Text("${state.answered.size} results are for another version: ${state.session!!.version.label}", color = MaterialTheme.colorScheme.error)
        Quiet("Save or discard them before you go on.")
        state.answered.map { it.item.issue }.distinct().forEach { issue ->
            Button(modifier = Modifier.fillMaxWidth(), onClick = { onReview(issue) }) { Text("Review results for #$issue") }
        }
        TextButton(onClick = onDiscard) { Text("Discard") }
    }
    if (state.issues.isEmpty()) Text("No open checks. They come from open issues whose title starts with “Acceptance:”.")
    state.issues.forEach { issue -> IssueCard(state, issue, onOpen, onReview) }
}

@Composable
private fun IssueCard(state: ProjectAcceptance, issue: AcceptanceIssue, onOpen: (AcceptanceItem) -> Unit, onReview: (Int) -> Unit) {
    val pending = state.pending(issue)
    val answered = state.answered.filter { it.item.issue == issue.number }
    val next = state.next(issue)
    val later = issue.items.count(state::isLater)
    val covered = issue.items.count { state.isCovered(it) && !state.isLater(it) }
    var open by rememberSaveable(issue.number) { mutableStateOf(false) }
    Card {
        Text("#${issue.number} ${issue.title}", style = MaterialTheme.typography.titleMedium)
        Quiet(listOfNotNull(
            "${pending.size} to check", "${answered.size} answered".takeIf { answered.isNotEmpty() },
            "$later not in this version yet".takeIf { later > 0 }, "$covered covered by automated checks".takeIf { covered > 0 },
        ).joinToString(" · "))
        if (!state.outdated) {
            if (next != null) Button(modifier = Modifier.fillMaxWidth(), enabled = !state.loading, onClick = { onOpen(next) }) { Text(if (answered.isEmpty()) "Start" else "Continue") }
            if (answered.isNotEmpty()) OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !state.loading, onClick = { onReview(issue.number) }) { Text("Review results") }
        }
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide checks" else "Show checks") }
        if (open) issue.items.groupBy { it.sectionTitle }.forEach { (section, items) ->
            if (section.isNotEmpty()) PocketDevSectionLabel(section)
            items.forEach { item ->
                val status = when {
                    state.isLater(item) -> "Not in this version yet"
                    state.isCovered(item) -> "Covered by ${item.coveredBy}"
                    else -> state.session?.of(item)?.verdict?.label
                }
                Column(modifier = Modifier.fillMaxWidth().clickable(enabled = !state.outdated && !state.loading) { onOpen(item) }.padding(vertical = 6.dp)) {
                    Text(item.title.ifEmpty { item.text }, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                    status?.let { Quiet(it) }
                }
            }
        }
    }
}

@Composable
private fun ItemView(state: ProjectAcceptance, item: AcceptanceItem, onNote: (String) -> Unit, onAnswer: (Verdict) -> Unit, onClose: () -> Unit) {
    TextButton(onClick = onClose) { Text("‹ All checks") }
    Card {
        val pending = state.issues.firstOrNull { it.number == item.issue }?.let(state::pending).orEmpty()
        val position = pending.indexOfFirst { it.key == item.key }
        Quiet(listOf("#${item.issue}", item.sectionTitle, if (position >= 0) "${position + 1} of ${pending.size}" else "").filter { it.isNotEmpty() }.joinToString(" · "))
        if (item.title.isNotEmpty()) Text(item.title, style = MaterialTheme.typography.titleMedium)
        if (item.text.isNotEmpty()) Text(item.text, style = MaterialTheme.typography.bodyLarge)
        if (item.evidence.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            Quiet(if (open) item.evidence else "Evidence ▾", modifier = Modifier.clickable { open = !open }.padding(vertical = 6.dp))
        }
        if (state.isLater(item)) Text("The tested version does not contain this yet.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
    OutlinedTextField(value = state.note, onValueChange = onNote, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(modifier = Modifier.weight(1f), onClick = { onAnswer(Verdict.PASSED) }) { Text("Passed") }
        OutlinedButton(modifier = Modifier.weight(1f), onClick = { onAnswer(Verdict.FAILED) }) { Text("Failed") }
        OutlinedButton(modifier = Modifier.weight(1f), onClick = { onAnswer(Verdict.SKIPPED) }) { Text("Skip") }
    }
}

@Composable
private fun ReviewView(
    state: ProjectAcceptance,
    review: Review,
    onText: (String) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    onDefect: (DiagnosticIssueDraft) -> Unit,
) {
    val session = state.session ?: return
    val answers = session.answers.filter { it.item.issue == review.issue }
    TextButton(onClick = onClose, enabled = !state.loading) { Text("‹ All checks") }
    val failed = answers.filter { it.verdict == Verdict.FAILED }
    if (failed.isNotEmpty()) Card {
        failed.forEach { answer ->
            Text("Failed: ${answer.item.title.ifEmpty { answer.item.text }}", style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            TextButton(onClick = { onDefect(session.defect(answer)) }) { Text("Draft issue") }
        }
    }
    OutlinedTextField(
        value = review.text, onValueChange = onText, label = { Text("Comment on #${review.issue}") }, enabled = !state.loading,
        modifier = Modifier.fillMaxWidth(), textStyle = MaterialTheme.typography.bodySmall,
    )
    val passed = answers.count { it.verdict == Verdict.PASSED }
    Button(modifier = Modifier.fillMaxWidth(), enabled = !state.loading && review.text.isNotBlank(), onClick = onSave) {
        Text(if (passed == 0) "Post comment" else "Post comment and tick $passed")
    }
}
