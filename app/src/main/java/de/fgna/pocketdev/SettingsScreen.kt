package de.fgna.pocketdev

import androidx.compose.foundation.clickable
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.nightshift.Agent
import de.fgna.pocketdev.nightshift.AgentModels
import de.fgna.pocketdev.nightshift.WeeklyReset
import de.fgna.pocketdev.nightshift.Choice
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.nightshift.InstallNightshift
import de.fgna.pocketdev.nightshift.NightshiftSetup
import de.fgna.pocketdev.ui.MORE_PAGE
import de.fgna.pocketdev.ui.PocketDevHairlineSurface
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.SshVersions
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import de.fgna.pocketdev.ui.StaysOpen

/** What is not needed all the time: files, the terminal and the settings. The titles are also the destinations used for navigation. */
enum class SettingsPage(val title: String) {
    MENU(MORE_PAGE), PROJECTS("Projects"), SERVERS("Servers"), GIT("Git hosting"),
    /** Not only "Nightshift", which is the main page. */
    NIGHTSHIFT("Nightshift settings"), ABOUT("About PocketDev"),
}

@Composable
internal fun SettingsMenu(
    state: PocketDevState,
    nightshift: NightshiftState,
    openTerminals: Int,
    usePocketDevKeyboard: Boolean,
    onPocketDevKeyboard: (Boolean) -> Unit,
    onNavigate: (String) -> Unit,
    onSetup: () -> Unit,
) {
    PocketDevPage(SettingsPage.MENU.title, onBack = null, onNavigate = onNavigate) {
        fun count(number: Int, name: String) = if (number == 1) "1 $name" else "$number ${name}s"
        val failed = state.servers.count { state.connection(it.id).sshStatus.state == CheckState.FAILED }
        Group("Tools") {
            Entry("Files") { onNavigate("Files") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Entry(
                "Terminal",
                when {
                    openTerminals > 0 -> "$openTerminals open"
                    state.terminalAvailable -> state.currentWorkingDirectory.orEmpty()
                    else -> "Not connected"
                },
                enabled = state.terminalAvailable || openTerminals > 0,
            ) { onNavigate("Terminal") }
        }
        Group("Connections") {
            Entry(SettingsPage.PROJECTS.title, count(state.projects.size, "project")) { onNavigate(SettingsPage.PROJECTS.title) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Entry(
                SettingsPage.SERVERS.title,
                when {
                    state.servers.size == 1 -> "${state.servers.single().label} · ${state.connection(state.servers.single().id).sshStatus.label}"
                    failed > 0 -> "$failed of ${state.servers.size} not connected"
                    else -> count(state.servers.size, "server")
                },
                attention = failed > 0,
            ) { onNavigate(SettingsPage.SERVERS.title) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Entry(
                SettingsPage.GIT.title,
                if (state.repositories.forgejo == null) "GitHub" else "GitHub and Forgejo · ${state.forgejoStatus.label}",
                attention = state.forgejoStatus.state == CheckState.FAILED,
            ) { onNavigate(SettingsPage.GIT.title) }
        }
        Group("App") {
            if (OFFER_TERMINAL_KEYBOARD) {
                TerminalKeyboardSetting(usePocketDevKeyboard, onPocketDevKeyboard)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Entry("Nightshift", if (nightshift.enabled) "On" else "Off") { onNavigate(SettingsPage.NIGHTSHIFT.title) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Entry("Setup wizard", onClick = onSetup)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Entry(SettingsPage.ABOUT.title) { onNavigate(SettingsPage.ABOUT.title) }
        }
    }
}

@Composable
internal fun TerminalKeyboardSetting(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = onChange).heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("PocketDev terminal keyboard", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (enabled) "For typing in the SSH terminal" else "Off: the Android keyboard is used",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

@Composable
internal fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(
        title, modifier = Modifier.padding(start = 4.dp, top = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) { Column(content = content) }
}

@Composable
internal fun Entry(title: String, detail: String = "", attention: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Color.Unspecified else quiet)
        Text(
            detail, modifier = Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium,
            color = if (attention) MaterialTheme.colorScheme.error else quiet,
        )
        Text("›", style = MaterialTheme.typography.titleLarge, color = quiet, modifier = Modifier.clearAndSetSemantics { })
    }
}

@Composable
internal fun ProjectsPage(
    state: PocketDevState,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
) {
    PocketDevPage(SettingsPage.PROJECTS.title, onBack, onNavigate) {
        SuggestedButton(state.projects.isEmpty(), modifier = Modifier.fillMaxWidth(), onClick = onNew) { Text("Add project") }
        if (state.projects.isEmpty()) Text("No projects configured yet.", style = MaterialTheme.typography.bodyMedium)
        state.projects.forEach { project ->
            val server = state.servers.takeIf { it.size > 1 }?.firstOrNull { it.id == project.serverId }?.let { " · ${it.label}" }.orEmpty()
            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Open project") { onSelect(project.id) }) {
                Row(modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text((if (project.id == state.project?.id) "✓ ${project.name}" else project.name) + server, style = MaterialTheme.typography.titleMedium)
                        Text(project.remotePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    QuietButton(onClick = { onEdit(project.id) }) { Text("Edit") }
                }
            }
        }
    }
}

@Composable
internal fun ServerEditorPage(
    state: PocketDevState,
    onChange: ((ProfileEditorState) -> ProfileEditorState) -> Unit,
    onDismiss: () -> Unit,
    onTest: () -> Unit,
    onSave: () -> Unit,
) {
    val checking = state.editorTestStatus?.state == CheckState.CHECKING
    val verified = state.editorTestStatus?.state == CheckState.OK
    val feedback: (@Composable () -> Unit)? = state.editorTestStatus?.let { status ->
        { ServiceStatusRow("Connection test", status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }
    PocketDevPage(
        if (state.editorServerId == null) "Add server" else "Edit server", onBack = onDismiss,
        problem = state.editor.error,
        buttons = {
            SuggestedButton(!verified && !checking, onClick = onTest, enabled = !checking) {
                Text("Test Connection")
            }
            SuggestedButton(verified, onClick = onSave, enabled = !checking) {
                Text("Save")
            }
        },
        feedback = feedback,
    ) { SshProfileFields(state.editor, state.keepsStoredSecret, onChange) }
}

@Composable
internal fun AboutPage(servers: List<SshProfile>, onNavigate: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    @Suppress("DEPRECATION")
    val installed = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    @Suppress("DEPRECATION")
    val buildId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) installed.longVersionCode else installed.versionCode.toLong()
    PocketDevPage(SettingsPage.ABOUT.title, onBack, onNavigate) {
        Text("Version ${installed.versionName}", style = MaterialTheme.typography.titleMedium)
        Text("Build ID $buildId", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (BuildConfig.COMMIT.isNotEmpty()) {
            Text("Built from ${BuildConfig.COMMIT}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        QuietButton(onClick = { uriHandler.openUri("https://github.com/fgna/pocketdev/blob/main/docs/README.md") }) { Text("Help and workflows") }
        val components = listOf(
            "SSH client" to SshVersions.client,
            "Cryptography" to SshVersions.cryptography,
            "Android" to "${Build.VERSION.RELEASE} · security update ${Build.VERSION.SECURITY_PATCH.ifBlank { "unknown" }}",
        )
        Text("Components", style = MaterialTheme.typography.titleMedium)
        components.forEach { (name, version) -> Text("$name · $version", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        QuietButton(onClick = {
            // Neither hosts nor accounts, so that it can be pasted into an issue.
            val connected = servers.mapNotNull(SshVersions::of).distinct().map { "SSH server · ${it.software} · ${it.algorithms}" }
            copyText(context, (listOf("PocketDev ${installed.versionName} ($buildId)" + BuildConfig.COMMIT.let { if (it.isEmpty()) "" else " · $it" }) +
                components.map { (name, version) -> "$name · $version" } + connected).joinToString("\n"))
        }) { Text("Copy versions") }
        Text("The software of your SSH servers is under Servers.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun NightshiftPage(
    state: PocketDevState,
    nightshift: NightshiftState,
    onEnabled: (Boolean) -> Unit,
    onNotify: (Boolean) -> Unit,
    onServer: (String) -> Unit,
    onRefresh: () -> Unit,
    onModels: (AgentModels) -> Unit,
    onReset: (Agent, WeeklyReset?) -> Unit,
    onInstall: () -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
) {
    LaunchedEffect(nightshift.enabled, nightshift.serverId) { if (nightshift.enabled) onRefresh() }
    PocketDevPage("Nightshift", onBack, onNavigate) {
        PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().toggleable(nightshift.enabled, role = Role.Switch, onValueChange = onEnabled)) {
            Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Show Nightshift at the top", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = nightshift.enabled, onCheckedChange = null)
            }
        }
        Text(
            "Nightshift lets coding agents work through your queued issues and pull requests on the server. PocketDev shows its board and controls it.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.servers.isEmpty()) Text("Add the server on which it is installed under Servers.", color = MaterialTheme.colorScheme.error)
        if (nightshift.enabled && state.servers.size > 1) {
            Text("Server", style = MaterialTheme.typography.titleMedium)
            ServerPicker(state.servers, nightshift.serverId.takeIf { id -> state.servers.any { it.id == id } } ?: state.servers.first().id, select = onServer)
        }
        if (nightshift.enabled) {
            PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth().toggleable(nightshift.notify, role = Role.Switch, onValueChange = onNotify)) {
                Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Notify when runs finish or capacity may go unused", style = MaterialTheme.typography.titleMedium)
                        Text("Looks at the server about every 15 minutes. Android may delay it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = nightshift.notify, onCheckedChange = null)
                }
            }
        }
        if (nightshift.enabled && state.servers.isNotEmpty()) {
            nightshift.hints.forEach { Text(it) }
            InstallNightshift(nightshift, onInstall)
            if (nightshift.setup != NightshiftSetup.MISSING) {
                NightshiftModels(nightshift, onModels)
                WeeklyResets(nightshift, onReset)
            }
        }
    }
}

@Composable
private fun WeeklyResets(nightshift: NightshiftState, onReset: (Agent, WeeklyReset?) -> Unit) {
    val board = nightshift.board ?: return
    var editing by remember { mutableStateOf<Agent?>(null) }
    var changed by remember { mutableStateOf<String?>(null) }
    Text("Weekly reset", style = MaterialTheme.typography.titleMedium)
    Text(
        "Set it only if a subscription reports the wrong time, for example after you have used a limit reset. Nightshift then plans with your time.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (nightshift.outdated) Text("Update Nightshift above first. The version on the server does not know this setting.", color = MaterialTheme.colorScheme.error)
    // The same as further up, which may be out of sight here.
    else changed?.let { if (!nightshift.acting) Text(nightshift.error ?: it, color = if (nightshift.error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) }
    board.agents.filter { it.id != "local" && it.maxUsd == null }.forEach { agent ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(agent.label, modifier = Modifier.weight(1f))
            QuietButton(onClick = { editing = agent }, enabled = !nightshift.acting && !nightshift.outdated) { Text(agent.reset?.inWords ?: "As reported") }
        }
    }
    editing?.let { agent -> ResetDialog(agent, { editing = null }) { editing = null; changed = "Saved for ${agent.label}."; onReset(agent, it) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ResetDialog(agent: Agent, onDismiss: () -> Unit, onSave: (WeeklyReset?) -> Unit) {
    fun name(day: DayOfWeek) = day.getDisplayName(TextStyle.FULL, Locale.getDefault())
    var day by remember { mutableStateOf(agent.reset?.day ?: DayOfWeek.MONDAY) }
    val time = agent.reset?.at.orEmpty().split(':').mapNotNull(String::toIntOrNull)
    val picker = rememberTimePickerState(time.getOrElse(0) { 9 }, time.getOrElse(1) { 0 }, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = StaysOpen,
        title = { Text("Weekly reset of ${agent.label}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(name(day), DayOfWeek.entries.map { it to name(it) }) { day = it }
                TimeInput(picker)
                Text("In the time zone of this phone, ${ZoneId.systemDefault().id}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(WeeklyReset(day, String.format(Locale.ROOT, "%02d:%02d", picker.hour, picker.minute))) }) { Text("Save") } },
        dismissButton = {
            if (agent.reset != null) QuietButton(onClick = { onSave(null) }) { Text("As reported") }
            QuietButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/** Names Claude Code understands without a version. Others can be typed. */
private val CLAUDE_MODELS = listOf("opus" to "Opus", "sonnet" to "Sonnet", "haiku" to "Haiku")

@Composable
private fun NightshiftModels(nightshift: NightshiftState, onModels: (AgentModels) -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text("Models", style = MaterialTheme.typography.titleMedium)
    Text("The reviewer selected under Run settings uses its configured default model when reviewing another provider’s work. Each provider can also have a same-provider review fallback. Model changes apply from the next run.", style = MaterialTheme.typography.bodySmall, color = quiet)
    nightshift.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    nightshift.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
    when {
        nightshift.setup == NightshiftSetup.EMPTY -> Text("Choose the repositories on the Nightshift page first.", color = quiet)
        nightshift.board == null && nightshift.setup == null -> if (nightshift.error == null) Text("Asking the server…", color = quiet)
        nightshift.board?.models.isNullOrEmpty() -> Text("Model settings are unavailable from this server.", color = quiet)
        else -> {
            if (nightshift.boardLoadFailed) Text("Showing the last successful refresh. Refresh to change models.", color = quiet)
            nightshift.board?.models?.forEach { ModelsOf(it, !nightshift.acting && !nightshift.boardLoadFailed, onModels) }
        }
    }
}

@Composable
private fun ModelsOf(chosen: AgentModels, enabled: Boolean, onModels: (AgentModels) -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val names = if (chosen.agent.id == "claude") CLAUDE_MODELS else chosen.choices
    val other = null to "Other…"
    fun label(model: String) = names.toMap()[model] ?: model.ifEmpty { "Default" }
    fun withEffort(effort: String, model: String) =
        chosen.copy(byEffort = if (model.isEmpty()) chosen.byEffort - effort else chosen.byEffort + (effort to model))
    // What the name is for, what it is now, and what to save with a new one.
    var typing by remember(chosen) { mutableStateOf<Triple<String, String, (String) -> AgentModels>?>(null) }
    // The same model is an entry of its own, because the default has no name.
    val reviewers = listOf("" to "Never", AgentModels.SAME to "The same model") + names.filter { it.first != chosen.model }

    @Composable
    fun line(title: String, value: String, options: List<Pair<String?, String>>, current: String, field: String, change: (String) -> AgentModels) =
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.weight(1f))
            Choice(value, options + other, enabled) { model -> if (model == null) typing = Triple(field, current, change) else onModels(change(model)) }
        }

    PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Text(chosen.agent.label, style = MaterialTheme.typography.titleMedium)
            line("Model", label(chosen.model), listOf("" to "Default") + names, chosen.model, "Name of the model") { chosen.copy(model = it) }
            line(
                "Reviews its own work with", reviewers.toMap()[chosen.review] ?: label(chosen.review),
                reviewers, chosen.review.takeIf { it != AgentModels.SAME }.orEmpty(), "Model for its own reviews",
            ) { chosen.copy(review = it) }
            if (chosen.review.isNotEmpty()) Text(
                "This is a weaker check than one by another agent.",
                modifier = Modifier.padding(end = 10.dp), style = MaterialTheme.typography.bodySmall, color = quiet,
            )
            chosen.byEffort.let { byEffort ->
                Text(
                    "The effort label of an issue can choose who writes. If a correction does not help, the next higher model takes over.",
                    modifier = Modifier.padding(top = 8.dp, end = 10.dp), style = MaterialTheme.typography.bodySmall, color = quiet,
                )
                AgentModels.EFFORTS.forEach { effort ->
                    val source = chosen.source(effort)
                    val unset = if (source == null || source == effort) "Model above" else "Same as $source"
                    line(
                        "effort: $effort", byEffort[effort]?.let(::label) ?: unset, listOf("" to "None") + names,
                        byEffort[effort].orEmpty(), "Model for effort: $effort",
                    ) { withEffort(effort, it) }
                }
                val suggested = AgentModels.EFFORTS.zip(CLAUDE_MODELS.reversed()).filter { (_, model) -> model in names && model.first != chosen.review }
                if (byEffort.isEmpty() && suggested.isNotEmpty()) QuietButton(
                    enabled = enabled, onClick = { onModels(chosen.copy(byEffort = suggested.associate { (effort, model) -> effort to model.first })) },
                ) { Text("Use " + suggested.joinToString { (_, model) -> model.second }) }
            }
            typing?.let { (title, current, change) ->
                var name by remember(title) { mutableStateOf(current) }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(end = 10.dp), label = { Text(title) }, singleLine = true)
                Row {
                    TextButton(enabled = name.isNotBlank(), onClick = {
                        typing = null
                        onModels(change(name.trim()))
                    }) { Text("Save") }
                    TextButton(onClick = { typing = null }) { Text("Cancel") }
                }
            }
        }
    }
}
