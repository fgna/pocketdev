package de.fgna.pocketdev

import android.content.ClipData
import android.os.Build
import android.widget.Toast

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import de.fgna.pocketdev.ssh.TerminalDisplay
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.remember
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.layout.layout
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import de.fgna.pocketdev.ssh.ShellActivity
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import de.fgna.pocketdev.ui.suggested

/** All open terminals. Leaving the page does not end them. */
@Composable
internal fun PtyTerminalScreen(vm: TerminalsViewModel, servers: (current: String) -> List<TerminalServer> = { emptyList() }, onNavigate: (String) -> Unit) {
    val state by vm.state.collectAsState()
    val terminal = state.selected ?: return
    val live by terminal.controller.state.collectAsState()
    var closing by remember(terminal.id) { mutableStateOf(false) }
    val close = {
        closing = false
        if (state.open.size == 1) onNavigate("Workspace")
        vm.close(terminal.id)
    }
    BackHandler { onNavigate("Workspace") }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(terminal.id, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.onScreen(terminal.id)
            try { awaitCancellation() } finally { vm.onScreen(null) }
        }
    }
    if (closing) AlertDialog(
        onDismissRequest = { closing = false },
        title = { Text("End terminal session?") },
        text = { Text("This closes ${terminal.title} and ends the program running in it.") },
        confirmButton = { TextButton(onClick = close) { Text("End session") } },
        dismissButton = { QuietButton(onClick = { closing = false }) { Text("Cancel") } },
    )

    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onNavigate("Workspace") }) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            terminal.place.profile.account, style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            terminal.place.directory, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    QuietButton(onClick = { if (live.running) closing = true else close() }) { Text("Close") }
                }
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(modifier = Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.open.forEach { TerminalTab(it, it.id == terminal.id, it.id in state.news, state.severalServers) { vm.select(it.id) } }
                    }
                    NewTerminal(terminal.place, servers(terminal.place.profile.id), !state.full) { vm.add(it) }
                }
                if (state.full) Text(
                    "${state.open.size} terminals are open. Close one to open another.", modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        // Drafts, selections and scroll positions never move to another terminal.
        key(terminal.id) {
            // A prepared command starts in the editor without changing the saved typing preference.
            var preview by terminal.preview
            TerminalPage(terminal, live, state.usePocketDevKeyboard, preview || state.useTextField) {
                preview = false
                vm.setTextField(it)
            }
        }
    }
}

/** Opens one like the [current] terminal. With several servers it asks for the server first. */
@Composable
private fun NewTerminal(current: TerminalPlace, servers: List<TerminalServer>, enabled: Boolean, onAdd: (TerminalPlace) -> Unit) = Box {
    var asking by remember { mutableStateOf(false) }
    QuietButton(
        onClick = { if (servers.size > 1) asking = true else onAdd(current) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "New terminal" },
    ) { Text("+") }
    DropdownMenu(expanded = asking, onDismissRequest = { asking = false }) {
        servers.forEach { (server, problem) ->
            val here = server.id == current.profile.id
            DropdownMenuItem(
                text = {
                    Column {
                        Text(server.label)
                        Text(problem ?: if (here) current.directory else "Home directory", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                    }
                },
                enabled = problem == null,
                onClick = { asking = false; onAdd(if (here) current else TerminalPlace.homeOf(server)) },
            )
        }
    }
}

@Composable
private fun TerminalTab(terminal: OpenTerminal, selected: Boolean, news: Boolean, severalServers: Boolean, onSelect: () -> Unit) {
    val state by terminal.controller.state.collectAsState()
    val server = terminal.place.profile.label.takeIf { severalServers && it != terminal.place.name }
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) view.bringIntoView() }
    FilterChip(selected, onSelect, modifier = Modifier.bringIntoViewRequester(view), label = {
        Text((if (news) "● " else "") + terminal.title + (server?.let { " · $it" } ?: "") + (if (state.running) "" else " · ended"), fontWeight = if (news) FontWeight.Bold else null)
    })
}

@Composable
private fun ColumnScope.TerminalPage(
    terminal: OpenTerminal, state: PtyTerminalState, usePocketDevKeyboard: Boolean, useTextField: Boolean, onTextField: (Boolean) -> Unit,
) {
    val vm = terminal.controller
    var pocketDevKeyboardOpen by remember(state.session, usePocketDevKeyboard) { mutableStateOf(false) }
    var systemKeyboardRequested by remember(state.session, usePocketDevKeyboard) { mutableStateOf(false) }
    // A question for a secret always gets the masked field.
    val live = state.running && !useTextField && !state.secretPrompt
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ime = remember(state.session, live) { TerminalImeBuffer() }
    // Letters that the Android keyboard still holds come before the key.
    fun sendKey(text: String) {
        ime.flush(vm::sendLive, vm::typeLive)
        vm.sendLive(text)
    }
    fun pressKey(key: TerminalKey, modifier: Int) {
        ime.flush(vm::sendLive, vm::typeLive)
        vm.pressLive(key, modifier)
    }
    val hardware = remember(ime) { TerminalHardwareKeys(::sendKey, ::pressKey) }
    val showKeyboard by rememberUpdatedState {
        focusRequester.requestFocus()
        when {
            usePocketDevKeyboard -> pocketDevKeyboardOpen = true
            systemKeyboardRequested -> keyboard?.show()
            else -> systemKeyboardRequested = true
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val cell = textMeasurer.measure("M\nM", style = TERMINAL_TEXT_STYLE)
    val lineHeightPx = (cell.getLineTop(1) - cell.getLineTop(0)).coerceAtLeast(1f)
    val charWidthPx = cell.size.width.coerceAtLeast(1)
    val viewportPaddingPx = with(density) { (TERMINAL_PADDING * 2).roundToPx() }
    LaunchedEffect(live) { if (live) focusRequester.requestFocus() }
    BackHandler(enabled = live && pocketDevKeyboardOpen) { pocketDevKeyboardOpen = false }
    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        // Leaves room for a few lines of output above the keys.
        val keyboardHeight = (maxHeight - 200.dp).coerceIn(0.dp, TERMINAL_KEYBOARD_HEIGHT)
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            fun copyText(text: String) {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("PocketDev terminal", text)))
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    if (state.running) QuietButton(onClick = { onTextField(!useTextField) }) { Text(if (useTextField) "Type live" else "Use text field") }
                    else SuggestedButton(state.error != null, onClick = vm::reconnect) { Text("Reconnect") }
                }
                TerminalStatus(state.running, state.activity, connecting = state.display == null)
                QuietButton(enabled = state.copyableOutput.isNotEmpty(), onClick = { copyText(state.copyableOutput) }) { Text("Copy") }
                TerminalCopyMenu(state, ::copyText)
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val tap = if (live) Modifier
                .pointerInput(Unit) { detectTapGestures { showKeyboard() } }
                .semantics { onClick(label = "Show terminal keyboard") { showKeyboard(); true } }
            else Modifier
            val display = state.display
            val text = remember(display, state.output, state.running, live) {
                if (display != null && display.text.isNotEmpty()) styledTerminalText(display, live)
                else AnnotatedString(state.output.ifEmpty { if (state.running) "Connecting to terminal..." else "Terminal closed" })
            }
            TerminalOutput(
                text = text,
                cursorOffset = display?.cursor?.first,
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .background(TERMINAL_BACKGROUND, MaterialTheme.shapes.medium)
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                    .then(tap)
                    .onSizeChanged { size ->
                        vm.resizeToViewport((size.width - viewportPaddingPx) / charWidthPx, ((size.height - viewportPaddingPx) / lineHeightPx).toInt())
                    },
            )
            key(state.session) {
                if (live) {
                    TerminalSystemInput(
                        buffer = ime,
                        systemKeyboard = systemKeyboardRequested && !usePocketDevKeyboard,
                        onSend = vm::sendLive,
                        onType = vm::typeLive,
                        onEnter = { vm.sendLive("\r") },
                        modifier = Modifier.focusRequester(focusRequester).onPreviewKeyEvent { hardware.handle(it.nativeKeyEvent) },
                    )
                    TerminalKeys(
                        enabled = live && state.display != null,
                        commandRunning = state.activity == ShellActivity.RUNNING,
                        onSend = ::sendKey,
                        onArrow = ::pressKey,
                        onInterrupt = { sendKey("\u0003") },
                        onPaste = {
                            scope.launch {
                                val pasted = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                                if (!pasted.isNullOrEmpty()) {
                                    ime.flush(vm::sendLive, vm::typeLive)
                                    vm.typeLive(pasted)
                                }
                            }
                        },
                        onEnter = { sendKey("\r") },
                    )
                    if (pocketDevKeyboardOpen) TerminalKeyboard(
                        enabled = state.display != null, maxHeight = keyboardHeight, onHide = { pocketDevKeyboardOpen = false }, onSend = ::sendKey,
                    )
                // Its own field for a secret: a line that waits in the text field must not end up in the answer.
                } else key(state.secretPrompt) { TerminalInput(
                    running = state.running,
                    secretPrompt = state.secretPrompt,
                    onSendLine = vm::sendLine,
                    onSend = vm::send,
                    onArrow = vm::press,
                    onInterrupt = vm::interrupt,
                    draft = if (useTextField && !state.secretPrompt) vm.draft else remember { mutableStateOf("") },
                    commandRunning = state.activity == ShellActivity.RUNNING,
                    takesLine = state.takesLine,
                    onNoSecret = vm::continueTyping,
                ) }
            }
        }
    }
}

@Composable
internal fun TerminalCopyMenu(state: PtyTerminalState, onCopy: (String) -> Unit) {
    var expanded by remember(state.session) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                painterResource(R.drawable.ic_more),
                contentDescription = "Copy terminal text",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val command = state.lastCommandAndOutput
            DropdownMenuItem(
                text = { Text("Last command and output") },
                enabled = command != null,
                onClick = {
                    expanded = false
                    command?.let(onCopy)
                },
            )
            for (count in listOf(5, 10, 20)) {
                val text = state.recentLines(count)
                DropdownMenuItem(
                    text = { Text("Last $count lines") },
                    enabled = text.isNotEmpty(),
                    onClick = {
                        expanded = false
                        onCopy(text)
                    },
                )
            }
        }
    }
}

/** A long press selects text to copy, as everywhere on Android. */
@Composable
internal fun TerminalOutput(
    text: AnnotatedString, cursorOffset: Int?, modifier: Modifier = Modifier, scroll: ScrollState = rememberScrollState(),
) {
    val horizontalScroll = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val currentText by rememberUpdatedState(text.text)
    val currentCursor by rememberUpdatedState(cursorOffset)
    fun cursorTop() = layout?.takeIf { it.layoutInput.text.text == currentText }?.let { measured ->
        currentCursor?.takeIf { it in currentText.indices }?.let { offset ->
            measured.getLineTop(measured.getLineForOffset(offset)).toInt()
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow {
            // Keyboard toggles change the available height even when the shell prints nothing.
            Triple(scroll.maxValue, cursorTop(), currentText)
        }.collect { (bottom, cursorTop) ->
            if (bottom != Int.MAX_VALUE) scroll.scrollTo(minOf(bottom, cursorTop ?: bottom))
        }
    }
    // The effect above comes one frame late. Without this, the whole page would jump with every new line.
    val measuredBottom = remember { intArrayOf(-1) }
    val followsAtOnce = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        Snapshot.withoutReadObservation {
            val bottom = scroll.maxValue
            if (bottom != Int.MAX_VALUE && bottom != measuredBottom[0]) {
                measuredBottom[0] = bottom
                scroll.dispatchRawDelta((minOf(bottom, cursorTop() ?: bottom) - scroll.value).toFloat())
            }
        }
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    Box(modifier) {
        SelectionContainer(
            modifier = Modifier.fillMaxSize().then(followsAtOnce).verticalScroll(scroll).horizontalScroll(horizontalScroll).padding(TERMINAL_PADDING),
        ) {
            Text(
                text = text, modifier = Modifier.fillMaxSize(), color = TERMINAL_FOREGROUND,
                style = TERMINAL_TEXT_STYLE, softWrap = false, onTextLayout = { layout = it },
            )
        }
    }
}

private val TERMINAL_PADDING = 8.dp
private val TERMINAL_TEXT_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)

private val TERMINAL_BACKGROUND = Color(0xFF171A1B)
private val TERMINAL_FOREGROUND = Color(0xFFF0F2F2)

private fun styledTerminalText(display: TerminalDisplay, showCursor: Boolean) = buildAnnotatedString {
    append(display.text)
    display.spans.forEach { span ->
        val style = span.style
        fun Int.color() = Color(this or 0xFF000000.toInt())
        val foreground = style.foreground?.color() ?: TERMINAL_FOREGROUND
        val background = style.background?.color() ?: TERMINAL_BACKGROUND
        val ink = if (style.reverse) background else foreground
        addStyle(
            SpanStyle(
                color = if (style.dim) ink.copy(alpha = 0.65f) else ink,
                background = when {
                    style.reverse -> foreground
                    style.background != null -> background
                    else -> Color.Unspecified
                },
            ),
            span.start, span.end,
        )
    }
    if (showCursor) display.cursor?.let {
        addStyle(SpanStyle(color = TERMINAL_BACKGROUND, background = TERMINAL_FOREGROUND), it.first, it.last + 1)
    }
}

/** Says in words what the highlighted Ctrl-C key shows, and never calls a terminal ready without evidence. */
@Composable
internal fun TerminalStatus(connected: Boolean, activity: ShellActivity, connecting: Boolean = false) {
    val status = when {
        !connected -> "Disconnected"
        connecting -> "Connecting"
        activity == ShellActivity.RUNNING -> "Running"
        activity == ShellActivity.READY -> "Ready"
        else -> "Unknown"
    }
    Text(
        status,
        modifier = Modifier.padding(horizontal = 8.dp).semantics {
            contentDescription = "Terminal status: $status"
            liveRegion = LiveRegionMode.Polite
        },
        maxLines = 1,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private const val BUSY_AFTER_MS = 1_000L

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
    onArrow: (TerminalKey, Int) -> Unit,
    onInterrupt: () -> Unit,
    draft: MutableState<String> = remember { mutableStateOf("") },
    commandRunning: Boolean = false,
    /** Whether the running command seems to wait for a line. */
    takesLine: Boolean = true,
    /** Goes back to typing if this is no question for a secret after all. */
    onNoSecret: (() -> Unit)? = null,
) {
    // Deliberately not saveable: a draft may be a password and must not enter Android's saved state.
    var input by draft
    var hideInput by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val sensitive = hideInput || secretPrompt
    val blocked = commandRunning && !takesLine && !secretPrompt
    // Short commands must not close the keyboard.
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(blocked) {
        if (blocked) delay(BUSY_AFTER_MS)
        busy = blocked
    }
    val enabled = running && !busy
    val sendable = enabled && !blocked && input.isNotEmpty()
    // A draft typed while input was hidden must never reappear in plain text on its own.
    var wasSensitive by remember { mutableStateOf(false) }
    LaunchedEffect(sensitive) {
        revealed = false
        if (wasSensitive && !sensitive) input = ""
        wasSensitive = sensitive
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(secretPrompt) { if (secretPrompt) focus.requestFocus() }
    val currentlySensitive by rememberUpdatedState(sensitive)
    // A hidden reply is gone once it leaves the screen; other drafts wait for the return to this terminal.
    DisposableEffect(draft) { onDispose { if (currentlySensitive) draft.value = "" } }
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
            enabled = enabled,
            label = { Text(if (busy) "A command is running" else if (sensitive) "Hidden reply" else "Command or reply") },
            modifier = Modifier.weight(1f).focusRequester(focus),
            singleLine = true,
            visualTransformation = if (sensitive && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = if (sensitive) KeyboardOptions(
                autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Send,
            ) else KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            trailingIcon = {
                IconButton(enabled = enabled, onClick = {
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
        SuggestedButton(sendable, enabled = enabled, onClick = submit) { Text(if (input.isEmpty()) "Enter ↵" else "Send ↵") }
    }
    if (busy) Text(
        "Type live sends keys to it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    ) else if (sensitive) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Hidden on this phone and never saved. The remote program decides whether it echoes the reply.",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hideInput && !secretPrompt) QuietButton(onClick = { hideInput = false }) { Text("Discard") }
            if (secretPrompt && onNoSecret != null) QuietButton(onClick = onNoSecret) { Text("Not a secret") }
        }
    }
    TerminalKeys(running, commandRunning && !sendable, onSend, onArrow, onInterrupt = {
        if (sensitive) input = ""
        hideInput = false
        onInterrupt()
    })
}

/** The keys a phone keyboard lacks, the same for every way of typing. [onEnter] stays in reach while the others scroll. */
@Composable
internal fun TerminalKeys(
    enabled: Boolean,
    commandRunning: Boolean,
    onSend: (String) -> Unit,
    onArrow: (TerminalKey, Int) -> Unit,
    onInterrupt: () -> Unit,
    onPaste: (() -> Unit)? = null,
    onEnter: (() -> Unit)? = null,
) = Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    @Composable
    fun Key(label: String, description: String, highlighted: Boolean = false, onClick: () -> Unit) = OutlinedButton(
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description; suggested = highlighted },
        // Always the same button: replacing it when a command ends would swallow a tap in progress.
        colors = if (highlighted) ButtonDefaults.buttonColors() else ButtonDefaults.outlinedButtonColors(),
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) { Text(label) }
    Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Key("Ctrl-C", "Control C", highlighted = enabled && commandRunning, onClick = onInterrupt)
        Key("Tab", "Tab") { onSend("\t") }
        Key("→", "Arrow right") { onArrow(TerminalKey.RIGHT, 1) }
        // What fish accepts one word of a suggestion with.
        Key("Alt →", "Next word") { onArrow(TerminalKey.RIGHT, 3) }
        Key("↑", "Arrow up") { onArrow(TerminalKey.UP, 1) }
        Key("↓", "Arrow down") { onArrow(TerminalKey.DOWN, 1) }
        Key("←", "Arrow left") { onArrow(TerminalKey.LEFT, 1) }
        onPaste?.let { Key("Paste", "Paste", onClick = it) }
        Key("Esc", "Escape") { onSend("\u001b") }
        Key("⇧Tab", "Shift Tab") { onSend("\u001b[Z") }
        Key("Ctrl-D", "Control D") { onSend("\u0004") }
        Key("Ctrl-X", "Control X") { onSend("\u0018") }
    }
    onEnter?.let { Key("Enter ↵", "Enter", onClick = it) }
}
