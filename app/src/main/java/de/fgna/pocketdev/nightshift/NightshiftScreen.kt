package de.fgna.pocketdev.nightshift

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.fgna.pocketdev.checks.Card
import de.fgna.pocketdev.checks.Quiet
import de.fgna.pocketdev.R
import de.fgna.pocketdev.SettingsPage
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.NIGHTSHIFT_PAGE
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import de.fgna.pocketdev.ui.StaysOpen

private const val FOLLOW_MS = 15_000L

@Composable
internal fun NightshiftScreen(vm: NightshiftViewModel, state: NightshiftState, projects: List<String>, onNavigate: (String) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val active = state.board?.active == true
    // The board is read when it is opened and followed while a run is active, but only as long as someone looks at it.
    LaunchedEffect(owner, active) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            NightshiftScreenState.visible = true
            NightshiftWatch.dismiss(context)
            try {
                vm.refresh()
                while (active) {
                    delay(FOLLOW_MS)
                    vm.refresh()
                }
                awaitCancellation()
            } finally {
                NightshiftScreenState.visible = false
            }
        }
    }
    var column by rememberSaveable { mutableStateOf<Column?>(null) }
    var repository by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var queueing by rememberSaveable { mutableStateOf(false) }
    var dismissing by remember(state.serverId) { mutableStateOf<List<BoardItem>?>(null) }
    var answering by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.openQueue) {
        if (state.openQueue) {
            choosing = false
            queueing = true
            vm.requestQueue(false)
        }
    }
    if (choosing && (state.board != null || state.setup == NightshiftSetup.EMPTY)) {
        NightshiftRepositories(state.board?.repositories.orEmpty(), state.board?.manual.orEmpty(), projects, state, vm::addRepository, vm::removeRepository, vm::cancelRepositoryTest) { choosing = false }
        return
    }
    val candidates = state.board?.candidates
    if (queueing && candidates != null) {
        NightshiftReady(candidates, state, vm::queueAll) { queueing = false }
        return
    }
    state.task?.let {
        TaskPage(it, vm::closeTask)
        return
    }
    dismissing?.let { entries ->
        AlertDialog(
            onDismissRequest = { dismissing = null },
            title = { Text("Dismiss ${entries.size} queued ${if (entries.size == 1) "entry" else "entries"}?") },
            text = { Text("This removes waiting entries across all repositories from the queue. Issues, PRs and work are kept. Active runs continue.") },
            confirmButton = {
                QuietButton(enabled = !state.acting, onClick = { dismissing = null; vm.dismissAll(entries) }) { Text("Dismiss all") }
            },
            dismissButton = { QuietButton(onClick = { dismissing = null }) { Text("Cancel") } },
        )
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = HEADER_HEIGHT).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Nightshift", style = MaterialTheme.typography.titleLarge)
                }
                QuietButton(onClick = { vm.refresh(fresh = true) }, enabled = !state.loading && !state.acting) { Text("Refresh") }
            }
        }
        PocketDevTabs(NIGHTSHIFT_PAGE, onNavigate)
        if (state.acting || state.loading && state.board == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        val board = state.board
        val shown = board?.listed.orEmpty().filter { repository == null || it.repository == repository }
        val waiting = shown.filter { it.column == Column.STOPPED }
        val lists = Column.entries.filter { it != Column.STOPPED && (it != Column.RUNNING || shown.any { item -> item.column == it }) }
        val selected = column?.takeIf { it in lists } ?: lists.firstOrNull { it != Column.MERGED && shown.any { item -> item.column == it } } ?: Column.OPEN
        // At most one action stands out: a reply that is being written, then what can be merged, then the run.
        val next = (waiting.firstOrNull { it.question && it.key == answering } ?: waiting.firstOrNull { it.ready })?.key
        val needsModel = state.error?.let { "review_model" in it || "model for reviews" in it } == true
        // Not part of the list: the card whose button was tapped may be far down.
        if (state.error != null || state.message != null || state.boardLoadFailed) Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            // An agent needs a model to review its own work.
            if (needsModel) TextButton(onClick = { onNavigate(SettingsPage.NIGHTSHIFT.title) }) { Text("Choose models") }
            if (state.boardLoadFailed && board != null) Quiet("The values below are older.")
            state.message?.let { Quiet(it) }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.hints.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    InstallNightshift(state, vm::install)
                    if (state.setup == NightshiftSetup.EMPTY) {
                        Text("Nightshift is installed", style = MaterialTheme.typography.titleMedium)
                        Quiet("Choose what it may work on. It finds the test command of Android, Node and Python projects itself.")
                        SuggestedButton(true, enabled = !state.acting, onClick = { choosing = true }) { Text("Choose repositories") }
                    }
                    if (board == null) Line("Model settings", onClick = { onNavigate(SettingsPage.NIGHTSHIFT.title) })
                    board?.problems?.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (board != null) {
                item(key = "run") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Section("Run")
                        RunCard(board, state.acting, mayStandOut = next == null && !needsModel && !state.outdated, vm, onNavigate, onQueue = { queueing = true })
                        RunSettings(board, state.acting, state.boardLoadFailed, vm, onModels = { onNavigate(SettingsPage.NIGHTSHIFT.title) }) { choosing = true }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            lists.forEach { entry -> FilterChip(entry == selected, { column = entry }, { Text("${entry.label} ${shown.count { it.column == entry }}") }) }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Choice(
                                repository?.substringAfter('/') ?: "All repositories",
                                listOf(null to "All repositories") + board.repositories.map { it to it.substringAfter('/') } + (MANAGE to "Add or remove…"),
                            ) { if (it == MANAGE) choosing = true else repository = it }
                            if (selected == Column.OPEN) Choice(state.openSort.label, OpenSort.entries.map { it to it.label }, onChoose = vm::setOpenSort)
                        }
                        if (selected == Column.QUEUED && board.count(Column.QUEUED) > 0) {
                            QuietButton(enabled = !state.acting, onClick = { dismissing = board.items.filter { it.column == Column.QUEUED } }) { Text("Dismiss all") }
                        }
                        if (shown.none { it.column == selected }) Quiet(selected.empty)
                    }
                }
                items(if (selected == Column.OPEN) board.openIssues(repository, state.openSort) else shown.filter { it.column == selected }, key = { it.key }) { ItemRow(it, state.acting, vm, board.count(Column.QUEUED)) }
            }
            if (waiting.isNotEmpty()) item { Section(Column.STOPPED.label) }
            items(waiting, key = { it.key }) { item ->
                WaitingCard(item, state.acting, suggested = next == item.key, vm) { typed -> if (typed) answering = item.key else if (answering == item.key) answering = null }
            }
            if (board != null) item(key = "history") { HistoryAndLimits(board) }
        }
    }
}

/** In the repository filter, opens the page where repositories are added and removed. No repository has this name. */
private const val MANAGE = "+"

/** The rules of the server for runs that start by themselves, see quota.py. */
private const val AUTOMATIC_START = "At the end of the week of Claude or Codex, a run starts just in time to use up what is left, if something is queued. Earlier, only you start runs."

private val BoardItem.key get() = "$repository#$number"

@Composable
private fun Section(title: String) = Text(
    title, modifier = Modifier.padding(start = 4.dp, top = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** One line that opens something: a page or dialog, or with [expanded] what follows below it. */
@Composable
private fun Line(text: String, expanded: Boolean? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(when (expanded) { null -> "›"; true -> "▴"; false -> "▾" }, style = MaterialTheme.typography.titleLarge, color = quiet, modifier = Modifier.clearAndSetSemantics { })
    }
}

@Composable
private fun RunCard(board: NightshiftBoard, acting: Boolean, mayStandOut: Boolean, vm: NightshiftViewModel, onNavigate: (String) -> Unit, onQueue: () -> Unit) = Card {
    val context = LocalContext.current
    var details by rememberSaveable { mutableStateOf<String?>(null) }
    val queued = board.count(Column.QUEUED)
    val shortage = if (board.active || queued == 0) null else board.shortage(System.currentTimeMillis())
    val runTitle = when {
        board.active && board.stopAfterPr -> "Stopping after current PR"
        board.active -> board.workingTitle
        else -> "No run is active"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(runTitle, style = MaterialTheme.typography.titleMedium)
            board.doing?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (!board.active && shortage == null && board.loggedOut == null) Quiet(when {
                board.whyEnded != null && queued > 0 -> "Last run: ${board.whyEnded}"
                board.spare.note.isNotEmpty() -> board.spare.note.replace("{at}", weekdayAndTime(board.spare.atMs))
                board.nightly.isNotEmpty() -> "Next run at ${board.nightly}"
                queued == 0 -> "Nothing is queued"
                else -> "$queued queued"
            })
        }
        if (!board.needsWork) SuggestedButton(
            mayStandOut && shortage == null && !board.active && board.nightly.isEmpty() && !board.spare.on && queued > 0,
            enabled = !acting, onClick = { vm.start(!board.active) },
        ) { Text(if (board.active) "Stop run" else "Start now") }
    }
    board.running.forEach { item ->
        Column(
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (item.pullUrl.isEmpty()) "Open issue" else "Open pull request") {
                open(context, item.pullUrl.ifEmpty { item.url })
            }.padding(vertical = 6.dp),
        ) {
            Text("${item.repository} #${item.number}: ${item.title}", style = MaterialTheme.typography.bodyMedium)
            item.stepInWords?.let { Quiet(it) }
        }
    }
    if (board.active && board.runId.isNotEmpty()) {
        QuietButton(enabled = !acting, onClick = { vm.stopAfterPr(!board.stopAfterPr) }) {
            Text(if (board.stopAfterPr) "Cancel stop after this PR" else "Stop after this PR")
        }
    }
    if (board.needsWork) {
        SuggestedButton(mayStandOut, modifier = Modifier.fillMaxWidth(), enabled = !acting, onClick = onQueue) {
            Text(board.queueAction)
        }
    }
    if (shortage != null) {
        val until = shortage.untilMs?.let { " until ${weekdayAndTime(it)}" }.orEmpty()
        Text("${shortage.agent.label} has no capacity left$until. A run needs it to ${if (shortage.reviews) "review" else "implement"} and would end at once.", style = MaterialTheme.typography.bodyMedium)
        shortage.substitute?.let { (free, needsModel) ->
            SuggestedButton(mayStandOut, modifier = Modifier.fillMaxWidth(), enabled = !acting, onClick = {
                when {
                    needsModel -> onNavigate(SettingsPage.NIGHTSHIFT.title)
                    shortage.reviews -> vm.choose(board.implementer, free.id)
                    else -> vm.choose(free.id, board.reviewer)
                }
            }) { Text(if (needsModel) "Choose a model for reviews by ${free.label}" else "Let ${free.label} ${if (shortage.reviews) "review" else "implement"}") }
        }
    }
    val loggedOut = board.loggedOut?.takeIf { shortage == null }
    if (loggedOut != null) {
        val login = when (loggedOut.id) {
            "claude" -> " Run claude there and enter /login."
            "codex" -> " Run codex login --device-auth there and open the link."
            else -> ""
        }
        Text("In the last run, the login of ${loggedOut.label} on the server was missing or expired.$login", style = MaterialTheme.typography.bodyMedium)
        QuietButton(onClick = { onNavigate("Terminal") }) { Text("Open terminal") }
    }
    Line(board.limitsInWords, onClick = { details = "Provider usage" })
    if (board.active) Line("Current run log", onClick = { details = "Current run log" })
    if (details != null) AlertDialog(
        onDismissRequest = { details = null },
        properties = StaysOpen,
        title = { Text(details.orEmpty()) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (details == "Provider usage") Limits(board)
                else SelectionContainer {
                    Text(board.log.ifBlank { "No log output available yet" }, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = { QuietButton(onClick = { details = null }) { Text("Close") } },
    )
    var left by remember { mutableStateOf<OwnerSteps?>(null) }
    left?.let { steps ->
        AlertDialog(
            onDismissRequest = { left = null },
            title = { Text(steps.inWords) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The change is merged. This part needs your own account or device:")
                    steps.steps.forEach { SelectionContainer { Text("• $it") } }
                    QuietButton(onClick = { open(context, steps.url) }) { Text(if (steps.pull != null) "Open pull request" else "Open on GitHub") }
                }
            },
            confirmButton = { QuietButton(enabled = !acting, onClick = { left = null; vm.stepsDone(steps) }) { Text("Done") } },
            dismissButton = { QuietButton(onClick = { left = null }) { Text("Later") } },
        )
    }
    board.ownerSteps.forEach { steps ->
        Line(steps.inWords) {
            // A count-only row refers to a live checklist; never dismiss it as a legacy merged item.
            if (steps.acceptanceCount != null) open(context, steps.url) else left = steps
        }
    }
    if (!board.needsWork) Line(if (board.candidates.isEmpty()) "Queue issues" else "Queue issues: ${board.readyCount} ready", onClick = onQueue)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RunSettings(board: NightshiftBoard, acting: Boolean, stale: Boolean, vm: NightshiftViewModel, onModels: () -> Unit, onRepositories: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var choosingTime by remember { mutableStateOf(false) }
    Column {
        Card {
            Roles(board, acting || stale, vm::choose)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val enabled = !acting && !stale && board.spare.available
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(board.spare.on, enabled = enabled, role = Role.Switch, onValueChange = vm::setSpare).heightIn(min = 48.dp).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Start before capacity expires", style = MaterialTheme.typography.bodyMedium)
                    Quiet(if (board.spare.available) AUTOMATIC_START else "Capacity-expiry starts are unavailable on this server version.")
                }
                Switch(checked = board.spare.on, onCheckedChange = null, enabled = enabled)
            }
            if (stale) Quiet("Settings are from the last successful refresh. Refresh to change them.")
        }
        Line("Run settings", expanded, onClick = { expanded = !expanded })
        if (expanded) Card {
            Line(if (board.nightly.isEmpty()) "Start every night…" else "Every night at ${board.nightly}", enabled = !acting && !stale, onClick = { choosingTime = true })
            Line("Model settings", onClick = onModels)
            Line("Repositories (${board.repositories.size})", onClick = onRepositories)
        }
    }
    if (choosingTime) {
        val time = board.nightly.split(':').mapNotNull(String::toIntOrNull)
        val picker = rememberTimePickerState(time.getOrElse(0) { 23 }, time.getOrElse(1) { 0 }, is24Hour = true)
        AlertDialog(
            onDismissRequest = { choosingTime = false },
            properties = StaysOpen,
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
private fun HistoryAndLimits(board: NightshiftBoard) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column {
        Line("History and limits", expanded, onClick = { expanded = !expanded })
        if (expanded) Card {
            PocketDevSectionLabel(board.limitsInWords)
            Limits(board)
            PocketDevSectionLabel("Results")
            Quiet("Last 24 h: ${board.mergedToday} merged, ${board.stoppedToday} stopped")
            board.whyEnded?.let { Quiet("Last run: $it") }
            if (board.weeks.isNotEmpty()) {
                board.weeks.take(4).forEach { ResultRow(it) }
                Quiet("Corrections and the share of the week are for one item. The share is approximate: what you use at the same time counts too.")
            }
            Column {
                if (board.byModel.isNotEmpty()) Fold("Models") { board.byModel.forEach { ResultRow(it) } }
                if (board.byRepository.size > 1) Fold("Projects") { board.byRepository.forEach { ResultRow(it) } }
                if (board.log.isNotBlank()) Fold(if (board.active) "Log" else "Log of the last runs") {
                    SelectionContainer { Text(board.log, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                }
            }
        }
    }
}

/** A line that opens its content below it, closed at first. */
@Composable
private fun Fold(title: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Line(title, expanded, onClick = { expanded = !expanded })
    if (expanded) Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun weekdayAndTime(at: Long): String =
    DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME)

@Composable
private fun Roles(board: NightshiftBoard, acting: Boolean, onChoose: (String, String) -> Unit) {
    val options = listOf(NightshiftBoard.AUTOMATIC to "Automatic") + board.agents.map { it.id to it.label }
    fun label(id: String) = options.firstOrNull { it.first == id }?.second ?: id
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Implements", style = MaterialTheme.typography.bodyMedium)
            Choice(label(board.implementer), options, !acting) { onChoose(it, board.reviewer) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Reviews", style = MaterialTheme.typography.bodyMedium)
            Choice(label(board.reviewer), options, !acting) { onChoose(board.implementer, it) }
        }
    }
}

@Composable
private fun ResultRow(result: Results) = Column {
    Text(result.title, style = MaterialTheme.typography.bodyMedium)
    Quiet(result.inWords)
}

@Composable
private fun Limits(board: NightshiftBoard) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    for ((id, label) in listOf("codex" to "Codex", "claude" to "Claude")) {
        if (board.agents.none { it.id == id }) Quiet("$label · limits not known yet")
    }
    board.agents.forEach { agent ->
        agent.maxUsd?.let { Quiet(String.format(Locale.ROOT, "%s · $%.2f of $%.2f in the last run", agent.label, agent.usd, it)) }
        if (agent.windows.isEmpty() && agent.maxUsd == null && agent.id != "local") Quiet("${agent.label} · limits not known yet")
        // Claude tells its limits only while it works.
        agent.readAtMs?.takeIf { agent.windows.isNotEmpty() && System.currentTimeMillis() - it > DateUtils.HOUR_IN_MILLIS }?.let { Quiet("${agent.label}, as of ${weekdayAndTime(it)}") }
        agent.windows.forEach { window ->
            val left = (100 - window.used).coerceIn(0f, 100f)
            val reset = window.resetsAtMs?.let { ", resets " + weekdayAndTime(it) + if (window.setByOwner) " (set by you)" else "" }.orEmpty()
            Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Quiet("${agent.label}, ${window.name} · ${left.roundToInt()} % left$reset")
                LinearProgressIndicator(progress = { left / 100 }, modifier = Modifier.fillMaxWidth(), color = if (left < 1) MaterialTheme.colorScheme.error else quiet, trackColor = MaterialTheme.colorScheme.outlineVariant, drawStopIndicator = {})
            }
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
internal fun WaitingCard(item: BoardItem, acting: Boolean, suggested: Boolean, vm: NightshiftViewModel, onTyping: (Boolean) -> Unit) = Card {
    val context = LocalContext.current
    var answer by rememberSaveable { mutableStateOf("") }
    var details by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmMerge by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.Top) {
        Column(modifier = Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Quiet("${item.repository} #${item.number}")
                if (item.pullUrl.isNotEmpty()) Text(
                    Uri.parse(item.pullUrl).lastPathSegment?.toIntOrNull()?.let { "PR #$it" } ?: "Pull request",
                    modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Open pull request on GitHub") { open(context, item.pullUrl) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textDecoration = TextDecoration.Underline,
                )
            }
            Text(
                item.title, modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Open on GitHub") { open(context, item.url) },
                style = MaterialTheme.typography.bodyLarge, textDecoration = TextDecoration.Underline,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), contentDescription = "Options for #${item.number}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                @Composable fun entry(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = { menu = false; action() })
                entry(if (details) "Hide details" else if (item.ready) "Details" else "Retry details") { details = !details }
                entry("Copy task", !acting) { vm.prepareTask(item) }
                entry("Open on GitHub") { open(context, item.url) }
                if (item.pullUrl.isNotEmpty()) entry("Pull request") { open(context, item.pullUrl) }
            }
        }
    }
    if (item.note.isNotBlank()) Text(
        AnnotatedString(item.note), style = MaterialTheme.typography.bodyMedium,
        maxLines = if (details) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
    )
    if (details) {
        Quiet(item.origin)
        if (!item.ready) OutlinedTextField(
            value = answer, onValueChange = { answer = it; onTyping(it.isNotBlank()) }, modifier = Modifier.fillMaxWidth(), minLines = 2, enabled = !acting,
            label = { Text(if (item.question) "Your answer" else "Hint for the next attempt (optional)") },
            supportingText = { Text("Becomes a comment on GitHub.") },
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (item.ready) SuggestedButton(suggested, enabled = !acting, onClick = { confirmMerge = true }) { Text("Merge") }
        SuggestedButton(suggested && item.question && answer.isNotBlank(), enabled = !acting && (!item.question || !details || answer.isNotBlank()), onClick = {
            if (item.question && answer.isBlank()) details = true else vm.queue(item, true, answer = answer)
        }) {
            Text(if (item.question) "Answer" else "Try again")
        }
        QuietButton(onClick = { vm.dismiss(item) }, enabled = !acting) { Text("Dismiss") }
    }
    if (confirmMerge) AlertDialog(
        onDismissRequest = { confirmMerge = false },
        title = { Text("Merge #${item.number}?") },
        text = { Text("${item.repository}\n${item.title}\n\nNightshift merges exactly the commit that was tested and approved.") },
        confirmButton = { TextButton(onClick = { confirmMerge = false; vm.merge(item) }) { Text("Merge") } },
        dismissButton = { QuietButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
    )
}

private val BoardItem.origin get() = listOfNotNull(
    repository.substringAfter('/'), "$kind #$number", minutes?.let { "$it min" },
    model.ifEmpty { null }, used?.let { "about ${it.brief()} % of the week" }, *labels.toTypedArray(),
).joinToString(" · ")

/** An item that does not need the owner. */
@Composable
private fun ItemRow(item: BoardItem, acting: Boolean, vm: NightshiftViewModel, queueSize: Int) = Card {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Quiet(item.origin)
                if (item.pullUrl.isNotEmpty()) Text(
                    Uri.parse(item.pullUrl).lastPathSegment?.toIntOrNull()?.let { "PR #$it" } ?: "Pull request",
                    modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Open pull request on GitHub") { open(context, item.pullUrl) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textDecoration = TextDecoration.Underline,
                )
            }
            Text(
                item.title, modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Open on GitHub") { open(context, item.url) },
                style = MaterialTheme.typography.bodyLarge, textDecoration = TextDecoration.Underline,
            )
            if (item.note.isNotBlank()) Quiet(item.note) else if (!item.gap.isNullOrEmpty()) Quiet("Not ready: ${item.gap}")
        }
        if (item.column == Column.OPEN && item.canQueue) SuggestedButton(false, enabled = !acting, onClick = { vm.queue(item, true) }) { Text("Queue") }
        if (item.column == Column.QUEUED) {
            Column {
                val position = item.queuePosition
                val colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(modifier = Modifier.size(48.dp), colors = colors, enabled = !acting && position != null && position > 0, onClick = { vm.move(item, -1) }) {
                    Icon(painterResource(R.drawable.ic_arrow_up), contentDescription = "Move #${item.number} up")
                }
                IconButton(modifier = Modifier.size(48.dp), colors = colors, enabled = !acting && position != null && position < queueSize - 1, onClick = { vm.move(item, 1) }) {
                    Icon(painterResource(R.drawable.ic_arrow_down), contentDescription = "Move #${item.number} down")
                }
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), contentDescription = "Options for #${item.number}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                @Composable fun entry(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = { menu = false; action() })
                if (item.column == Column.QUEUED) {
                    entry("Remove from the queue", !acting) { vm.queue(item, false) }
                }
                if (item.column != Column.MERGED) entry("Copy task…", !acting) { vm.prepareTask(item) }
                entry("Open on GitHub") { open(context, item.url) }
                if (item.pullUrl.isNotEmpty()) entry("Pull request") { open(context, item.pullUrl) }
            }
        }
    }
}

internal fun open(context: Context, url: String) {
    val uri = Uri.parse(url)
    runCatching { require(uri.scheme == "https"); context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }
}
