package de.fgna.pocketdev.nightshift

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.fgna.pocketdev.checks.Card
import de.fgna.pocketdev.checks.Quiet
import de.fgna.pocketdev.SettingsPage
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.NIGHTSHIFT_PAGE
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val FOLLOW_MS = 15_000L

@Composable
internal fun NightshiftScreen(vm: NightshiftViewModel, state: NightshiftState, projects: List<String>, onNavigate: (String) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val active = state.board?.active == true
    // The board is read when it is opened and followed while a run is active, but only as long as someone looks at it.
    LaunchedEffect(owner, active) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.refresh()
            while (active) {
                delay(FOLLOW_MS)
                vm.refresh()
            }
        }
    }
    var column by rememberSaveable { mutableStateOf<Column?>(null) }
    var repository by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing && state.board != null) {
        NightshiftRepositories(state.board.repositories, projects, state, vm::addRepository, vm::removeRepository, vm::update) { choosing = false }
        return
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = HEADER_HEIGHT).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Nightshift", style = MaterialTheme.typography.titleLarge)
                    state.board?.let { Quiet("Last 24 h: ${it.mergedToday} merged, ${it.stoppedToday} stopped") }
                }
                QuietButton(onClick = { vm.refresh(fresh = true) }, enabled = !state.loading && !state.acting) { Text("Refresh") }
            }
        }
        PocketDevTabs(NIGHTSHIFT_PAGE, onNavigate)
        if (state.acting || state.loading && state.board == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        val board = state.board
        val shown = board?.items.orEmpty().filter { repository == null || it.repository == repository }
        // What needs the owner comes first, then what is going on.
        val selected = column ?: Column.entries.firstOrNull { it != Column.MERGED && shown.any { item -> item.column == it } } ?: Column.OPEN
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    // An agent needs a second model to review its own work.
                    if (state.error?.let { "review_model" in it || "second model" in it } == true) TextButton(onClick = { onNavigate(SettingsPage.NIGHTSHIFT.title) }) { Text("Choose models") }
                    if (state.error != null && board != null) Quiet("The values below are older.")
                    state.message?.let { Quiet(it) }
                    board?.problems?.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (board != null) {
                        RunCard(board, state.acting, vm, onNavigate)
                        AgentsCard(board, state.acting, vm::choose)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column.entries.forEach { entry ->
                                FilterChip(entry == selected, { column = entry }, { Text("${entry.label} ${shown.count { it.column == entry }}") })
                            }
                        }
                        QuietButton(onClick = { choosing = true }) { Text("Repositories (${board.repositories.size})") }
                        if (board.repositories.size > 1) Choice(
                            repository?.substringAfter('/') ?: "All repositories",
                            listOf(null to "All repositories") + board.repositories.map { it to it.substringAfter('/') },
                        ) { repository = it }
                        if (shown.none { it.column == selected }) Quiet(selected.empty)
                    }
                }
            }
            items(shown.filter { it.column == selected }, key = { "${it.repository}#${it.number}" }) { ItemCard(it, state.acting, vm) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RunCard(board: NightshiftBoard, acting: Boolean, vm: NightshiftViewModel, onNavigate: (String) -> Unit) = Card {
    var choosingTime by remember { mutableStateOf(false) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    Text(if (board.active) "A run is active" else "No run is active", style = MaterialTheme.typography.titleMedium)
    if (board.active) Text(board.status.ifBlank { "Starting…" }, style = MaterialTheme.typography.bodyMedium)
    else Quiet(if (board.nightly.isEmpty()) "Queued: ${board.count(Column.QUEUED)}" else "Queued: ${board.count(Column.QUEUED)} · next run at ${board.nightly}")
    val shortage = if (board.active || board.count(Column.QUEUED) == 0) null else board.shortage(System.currentTimeMillis())
    if (shortage != null) {
        val until = shortage.untilMs?.let { " until ${weekdayAndTime(it)}" }.orEmpty()
        Text("${shortage.agent.label} has no capacity left$until. A run needs it to ${if (shortage.reviews) "review" else "implement"} and would end at once.", style = MaterialTheme.typography.bodyMedium)
        shortage.substitute?.let { (free, needsModel) ->
            SuggestedButton(true, modifier = Modifier.fillMaxWidth(), enabled = !acting, onClick = {
                when {
                    needsModel -> onNavigate(SettingsPage.NIGHTSHIFT.title)
                    shortage.reviews -> vm.choose(board.implementer, free.id)
                    else -> vm.choose(free.id, board.reviewer)
                }
            }) { Text(if (needsModel) "Choose a second model for ${free.label}" else "Let ${free.label} ${if (shortage.reviews) "review" else "implement"}") }
        }
    }
    val loggedOut = board.loggedOut
    if (loggedOut != null) {
        val login = when (loggedOut.id) {
            "claude" -> " Run claude there and enter /login."
            "codex" -> " Run codex login there."
            else -> ""
        }
        Text("In the last run, the login of ${loggedOut.label} on the server was missing or expired.$login", style = MaterialTheme.typography.bodyMedium)
        QuietButton(onClick = { onNavigate("Terminal") }) { Text("Open terminal") }
    } else if (shortage == null) board.notAvailable?.let { Quiet("Last run: $it") }
    // Queued work without a planned start waits for the owner.
    SuggestedButton(
        shortage == null && !board.active && board.nightly.isEmpty() && board.count(Column.QUEUED) > 0, modifier = Modifier.fillMaxWidth(),
        enabled = !acting, onClick = { vm.start(!board.active) },
    ) { Text(if (board.active) "Stop run" else "Start now") }
    FlowRow {
        QuietButton(onClick = { choosingTime = true }, enabled = !acting) { Text(if (board.nightly.isEmpty()) "Start every night…" else "Every night at ${board.nightly}") }
        if (board.log.isNotBlank()) QuietButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide log" else "Log") }
    }
    if (showLog && board.log.isNotBlank()) SelectionContainer {
        Text(board.log, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
    if (choosingTime) {
        val time = board.nightly.split(':').mapNotNull(String::toIntOrNull)
        val picker = rememberTimePickerState(time.getOrElse(0) { 23 }, time.getOrElse(1) { 0 }, is24Hour = true)
        AlertDialog(
            onDismissRequest = { choosingTime = false },
            title = { Text("Start every night") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeInput(picker)
                    Quiet("In the time zone of the server, which has to be on at that time.")
                }
            },
            confirmButton = {
                TextButton(onClick = { choosingTime = false; vm.setNightly(String.format(Locale.ROOT, "%02d:%02d", picker.hour, picker.minute)) }) { Text("Save") }
            },
            dismissButton = {
                if (board.nightly.isNotEmpty()) QuietButton(onClick = { choosingTime = false; vm.setNightly("") }) { Text("Turn off") }
                QuietButton(onClick = { choosingTime = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun weekdayAndTime(at: Long): String =
    DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME)

@Composable
private fun AgentsCard(board: NightshiftBoard, acting: Boolean, onChoose: (String, String) -> Unit) = Card {
    Text("Agents", style = MaterialTheme.typography.titleMedium)
    val options = listOf(NightshiftBoard.AUTOMATIC to "Automatic") + board.agents.map { it.id to it.label }
    fun label(id: String) = options.firstOrNull { it.first == id }?.second ?: id
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Implements", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Choice(label(board.implementer), options, !acting) { onChoose(it, board.reviewer) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Reviews", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Choice(label(board.reviewer), options, !acting) { onChoose(board.implementer, it) }
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    board.agents.forEach { agent ->
        agent.maxUsd?.let { Quiet(String.format(Locale.ROOT, "%s · $%.2f of $%.2f in the last run", agent.label, agent.usd, it)) }
        if (agent.windows.isEmpty() && agent.maxUsd == null && agent.id != "local") Quiet("${agent.label} · limits not known yet")
        agent.windows.forEach { window ->
            val left = (100 - window.used).coerceIn(0f, 100f)
            val reset = window.resetsAtMs?.let { ", resets " + weekdayAndTime(it) }.orEmpty()
            Quiet("${agent.label}, ${window.name} · ${left.roundToInt()} % left$reset")
            LinearProgressIndicator(progress = { left / 100 }, modifier = Modifier.fillMaxWidth(), color = if (left < 1) MaterialTheme.colorScheme.error else quiet, trackColor = MaterialTheme.colorScheme.outlineVariant, drawStopIndicator = {})
        }
    }
}

@Composable
internal fun <T> Choice(selected: String, options: List<Pair<T, String>>, enabled: Boolean = true, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        QuietButton(onClick = { open = true }, enabled = enabled) { Text("$selected ▾") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onChoose(value) }) }
        }
    }
}

@Composable
private fun ItemCard(item: BoardItem, acting: Boolean, vm: NightshiftViewModel) = Card {
    val context = LocalContext.current
    var answer by rememberSaveable { mutableStateOf("") }
    var confirmMerge by remember { mutableStateOf(false) }
    Quiet(listOfNotNull(
        item.repository.substringAfter('/'), "${item.kind} #${item.number}", "next".takeIf { item.next }, item.minutes?.let { "$it min" },
        *item.labels.toTypedArray(),
    ).joinToString(" · "))
    Text(item.title, style = MaterialTheme.typography.titleMedium)
    if (item.note.isNotBlank()) Text(item.note, style = MaterialTheme.typography.bodyMedium)
    val stopped = item.column == Column.STOPPED
    if (stopped && !item.ready) OutlinedTextField(
        value = answer, onValueChange = { answer = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, enabled = !acting,
        label = { Text(if (item.question) "Your answer" else "Hint for the next attempt (optional)") },
        supportingText = { Text("Becomes a comment on GitHub.") },
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (item.ready) SuggestedButton(true, enabled = !acting, onClick = { confirmMerge = true }) { Text("Merge") }
        if (stopped) SuggestedButton(item.question && answer.isNotBlank(), enabled = !acting && (!item.question || answer.isNotBlank()), onClick = { vm.queue(item, true, answer = answer) }) {
            Text(if (item.question) "Answer" else "Try again")
        }
        if (item.column == Column.OPEN && item.canQueue) SuggestedButton(false, enabled = !acting, onClick = { vm.queue(item, true) }) { Text("Queue") }
        if (item.column == Column.QUEUED) {
            if (!item.next) SuggestedButton(false, enabled = !acting, onClick = { vm.queue(item, true, first = true) }) { Text("Do next") }
            QuietButton(enabled = !acting, onClick = { vm.queue(item, false) }) { Text("Remove") }
        }
        QuietButton(onClick = { open(context, item.url) }) { Text("Open on GitHub") }
        if (item.pullUrl.isNotEmpty()) QuietButton(onClick = { open(context, item.pullUrl) }) { Text("Pull request") }
    }
    if (confirmMerge) AlertDialog(
        onDismissRequest = { confirmMerge = false },
        title = { Text("Merge #${item.number}?") },
        text = { Text("${item.repository}\n${item.title}\n\nNightshift merges exactly the commit that was tested and approved.") },
        confirmButton = { TextButton(onClick = { confirmMerge = false; vm.merge(item) }) { Text("Merge") } },
        dismissButton = { QuietButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
    )
}

private fun open(context: Context, url: String) {
    val uri = Uri.parse(url)
    runCatching { require(uri.scheme == "https"); context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }
}
