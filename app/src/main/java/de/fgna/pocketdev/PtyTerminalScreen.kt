package de.fgna.pocketdev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.remember
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.agent.AgentProfile
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ui.PocketDevNavigationMenu
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.PocketDevHairlineSurface

/** Interactive PTY with a ViewModel-owned shell that survives Activity recreation. */
@Composable
fun PtyTerminalScreen(
    tabId: String,
    profile: SshProfile,
    projectPath: String,
    /** The agent to start, or null for a plain shell. */
    agent: AgentProfile? = null,
    onNavigate: (String) -> Unit,
    vm: PtyTerminalViewModel = viewModel(key = if (agent == null) "pty-$tabId" else "pty-$tabId-${agent.id}"),
) {
    val state by vm.state.collectAsState()
    var leaveTo by remember { mutableStateOf<String?>(null) }
    var selectionSnapshot by remember(tabId, profile, projectPath) { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val lineHeightPx = with(density) { 14.sp.roundToPx() }.coerceAtLeast(1)
    val charWidthPx = textMeasurer.measure("M", style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp)).size.width.coerceAtLeast(1)
    val horizontalPaddingPx = with(density) { 16.dp.roundToPx() }
    LaunchedEffect(profile, projectPath, tabId) { vm.start(profile, projectPath, agent?.command) }
    LaunchedEffect(state.output, selectionSnapshot == null) {
        if (selectionSnapshot == null) scroll.animateScrollTo(scroll.maxValue)
    }

    fun leave(destination: String) {
        if (state.running) leaveTo = destination
        else {
            vm.close()
            onNavigate(destination)
        }
    }
    BackHandler { leave("Workspace") }
    leaveTo?.let { destination ->
        AlertDialog(
            onDismissRequest = { leaveTo = null },
            title = { Text("End terminal session?") },
            text = { Text("Leaving the terminal closes the SSH session and ends the program running in it.") },
            confirmButton = {
                TextButton(onClick = {
                    leaveTo = null
                    vm.close()
                    onNavigate(destination)
                }) { Text("End session") }
            },
            dismissButton = { TextButton(onClick = { leaveTo = null }) { Text("Stay") } },
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${agent?.name ?: "Terminal"} · ${profile.label}", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                PocketDevNavigationMenu(onNavigate = { destination ->
                    if (destination != "Interactive SSH terminal") leave(destination)
                })
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PocketDevHairlineSurface(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(profile.account, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(projectPath, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PocketDevSectionLabel(if (selectionSnapshot == null) "Live output" else "Frozen · long-press to select", modifier = Modifier.weight(1f))
            if (!state.running) TextButton(onClick = vm::reconnect) { Text("Reconnect") }
            TextButton(enabled = selectionSnapshot != null || state.output.isNotEmpty(), onClick = {
                selectionSnapshot = if (selectionSnapshot == null) state.output else null
            }) { Text(if (selectionSnapshot == null) "Select text" else "Resume live") }
        }
        state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()
            .background(Color(0xFF171A1B), MaterialTheme.shapes.medium)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
            .onSizeChanged { size ->
                val columns = ((size.width - horizontalPaddingPx).coerceAtLeast(charWidthPx) / charWidthPx).coerceIn(20, 160)
                vm.resizeToViewport(columns, (size.height - horizontalPaddingPx) / lineHeightPx)
            }) {
            SelectionContainer(modifier = Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(horizontalScroll).padding(8.dp)) {
            val outputContent: @Composable () -> Unit = {
            Text(
                text = (selectionSnapshot ?: state.output).ifEmpty { if (state.running) "Connecting to terminal..." else "Terminal closed" },
                modifier = Modifier.fillMaxSize(),
                color = Color(0xFFF0F2F2),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                softWrap = false,
            )
            }
            if (selectionSnapshot == null) DisableSelection { outputContent() } else outputContent()
            }
        }
        key(tabId, state.session) {
            TerminalInput(
                running = state.running,
                secretPrompt = state.secretPrompt,
                onSendLine = vm::sendLine,
                onSend = vm::send,
                onArrow = vm::press,
                onInterrupt = vm::interrupt,
            )
        }
        }
    }
}

/**
 * Reply field and keys of one terminal session. A new session composes a new instance, so a draft
 * can never be sent to another program than the one it was written for.
 */
@Composable
internal fun TerminalInput(
    running: Boolean,
    secretPrompt: Boolean,
    onSendLine: (String, onSent: () -> Unit) -> Unit,
    onSend: (String) -> Unit,
    onArrow: (TerminalKey) -> Unit,
    onInterrupt: () -> Unit,
) {
    // Deliberately not saveable: a draft may be a password and must not enter Android's saved state.
    var input by remember { mutableStateOf("") }
    var hideInput by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val sensitive = hideInput || secretPrompt
    // A draft typed while input was hidden must never reappear in plain text on its own.
    LaunchedEffect(sensitive) {
        revealed = false
        if (!sensitive) input = ""
    }
    val submit = {
        val line = input
        if (sensitive) {
            input = ""
            hideInput = false
            onSendLine(line) {}
        } else onSendLine(line) { if (input == line) input = "" }
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            enabled = running,
            label = { Text(if (sensitive) "Hidden reply" else "Command or reply") },
            modifier = Modifier.weight(1f),
            singleLine = true,
            visualTransformation = if (sensitive && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = if (sensitive) KeyboardOptions(
                autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Send,
            ) else KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            trailingIcon = {
                IconButton(enabled = running, onClick = {
                    if (sensitive) revealed = !revealed else hideInput = true
                }) {
                    Icon(
                        painter = painterResource(if (sensitive && !revealed) R.drawable.ic_visibility else R.drawable.ic_visibility_off),
                        contentDescription = if (sensitive && !revealed) "Show reply" else "Hide reply",
                    )
                }
            },
        )
        // One button, one meaning: the label always says exactly what is sent.
        Button(enabled = running, onClick = submit) { Text(if (input.isEmpty()) "Enter ↵" else "Send ↵") }
    }
    if (sensitive) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Hidden on this phone and never saved. The remote program decides whether it echoes the reply.",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hideInput && !secretPrompt) TextButton(onClick = { hideInput = false }) { Text("Discard") }
        }
    }
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        @Composable
        fun Key(label: String, description: String, onClick: () -> Unit) = OutlinedButton(
            enabled = running,
            onClick = onClick,
            modifier = Modifier.semantics { contentDescription = description },
            contentPadding = PaddingValues(horizontal = 14.dp),
        ) { Text(label) }
        Key("Ctrl-C", "Control C") {
            if (sensitive) input = ""
            hideInput = false
            onInterrupt()
        }
        Key("Esc", "Escape") { onSend("\u001b") }
        Key("Tab", "Tab") { onSend("\t") }
        Key("↑", "Arrow up") { onArrow(TerminalKey.UP) }
        Key("↓", "Arrow down") { onArrow(TerminalKey.DOWN) }
        Key("←", "Arrow left") { onArrow(TerminalKey.LEFT) }
        Key("→", "Arrow right") { onArrow(TerminalKey.RIGHT) }
        Key("⇧Tab", "Shift Tab") { onSend("\u001b[Z") }
        Key("Ctrl-D", "Control D") { onSend("\u0004") }
    }
}
