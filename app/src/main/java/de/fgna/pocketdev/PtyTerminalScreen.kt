package de.fgna.pocketdev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import de.fgna.pocketdev.ssh.TerminalDisplay
import de.fgna.pocketdev.ui.PocketDevSectionLabel
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton

/** All open terminals. Leaving the page does not end them. */
@Composable
internal fun PtyTerminalScreen(vm: TerminalsViewModel, onNavigate: (String) -> Unit) {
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
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onNavigate("Workspace") }) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Terminal", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${terminal.place.profile.account} · ${terminal.place.directory}", maxLines = 1, overflow = TextOverflow.StartEllipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    QuietButton(onClick = { if (live.running) closing = true else close() }) { Text("Close") }
                }
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    state.open.forEach { TerminalTab(it, it.id == terminal.id, it.id in state.news) { vm.select(it.id) } }
                    QuietButton(onClick = { vm.add() }, enabled = !state.full, modifier = Modifier.semantics { contentDescription = "New terminal" }) { Text("+") }
                }
                if (state.full) Text(
                    "${state.open.size} terminals are open. Close one to open another.", modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        // Drafts, selections and scroll positions never move to another terminal.
        key(terminal.id) { TerminalPage(terminal, live) }
    }
}

@Composable
private fun TerminalTab(terminal: OpenTerminal, selected: Boolean, news: Boolean, onSelect: () -> Unit) {
    val state by terminal.controller.state.collectAsState()
    FilterChip(selected, onSelect, {
        Text((if (news) "● " else "") + terminal.title + (if (state.running) "" else " · ended"), fontWeight = if (news) FontWeight.Bold else null)
    })
}

@Composable
private fun ColumnScope.TerminalPage(terminal: OpenTerminal, state: PtyTerminalState) {
    val vm = terminal.controller
    var liveInput by vm.liveInput
    var pocketDevKeyboardOpen by remember(state.session) { mutableStateOf(false) }
    var systemKeyboardRequested by remember(state.session) { mutableStateOf(false) }
    var selectionSnapshot by remember { mutableStateOf<String?>(null) }
    val live = liveInput && !state.secretPrompt
    val focused = live && state.running && selectionSnapshot == null
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = remember(state.session, focused) { TerminalImeBuffer() }
    fun sendFromTerminal(text: String) {
        ime.flush(vm::sendLive)
        vm.sendLive(text)
    }
    fun pressFromTerminal(arrow: TerminalKey, modifiers: Int) {
        ime.flush(vm::sendLive)
        vm.pressLive(arrow, modifiers)
    }
    val hardware = remember(ime) { TerminalHardwareKeys(::sendFromTerminal, ::pressFromTerminal) }
    val showSystemKeyboard: () -> Unit = {
        focusRequester.requestFocus()
        if (systemKeyboardRequested) keyboard?.show() else systemKeyboardRequested = true
    }
    val secretDraft = remember(state.session) { mutableStateOf("") }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val cell = textMeasurer.measure("M\nM", style = TERMINAL_TEXT_STYLE)
    val lineHeightPx = (cell.getLineTop(1) - cell.getLineTop(0)).coerceAtLeast(1f)
    val charWidthPx = cell.size.width.coerceAtLeast(1)
    val viewportPaddingPx = with(density) { (TERMINAL_PADDING * 2).roundToPx() }
    LaunchedEffect(focused) {
        if (focused) focusRequester.requestFocus() else systemKeyboardRequested = false
    }
    LaunchedEffect(state.secretPrompt) {
        if (state.secretPrompt) {
            pocketDevKeyboardOpen = false
            selectionSnapshot = null
        }
    }
    BackHandler(enabled = live && pocketDevKeyboardOpen) { pocketDevKeyboardOpen = false }
    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp)) {
        val keyboardHeight = (maxHeight - 164.dp).coerceIn(0.dp, 270.dp)
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PocketDevSectionLabel(
                    if (selectionSnapshot == null) "Live output" else "Frozen · long-press to select",
                    modifier = Modifier.weight(1f),
                )
                if (!state.running) TextButton(onClick = vm::reconnect) { Text("Reconnect") }
                if (!state.secretPrompt) QuietButton(onClick = {
                    keyboard?.hide()
                    liveInput = !liveInput
                    pocketDevKeyboardOpen = false
                }) { Text(if (liveInput) "Draft" else "Live input") }
                QuietButton(enabled = selectionSnapshot != null || state.output.isNotEmpty(), onClick = {
                    selectionSnapshot = if (selectionSnapshot == null) state.output else null
                }) { Text(if (selectionSnapshot == null) "Select text" else "Resume live") }
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val showOnTap by rememberUpdatedState(showSystemKeyboard)
            val liveTap = if (focused) Modifier.pointerInput(pocketDevKeyboardOpen) {
                detectTapGestures {
                    if (pocketDevKeyboardOpen) focusRequester.requestFocus() else showOnTap()
                }
            } else Modifier
            val display = state.display
            val snapshot = selectionSnapshot
            val text = remember(display, snapshot, state.output, state.running, focused) {
                if (display != null && snapshot == null && display.text.isNotEmpty()) styledTerminalText(display, focused)
                else buildAnnotatedString {
                    append((snapshot ?: state.output).ifEmpty { if (state.running) "Connecting to terminal..." else "Terminal closed" })
                }
            }
            TerminalOutput(
                text = text,
                cursorOffset = display?.cursor?.first,
                follow = snapshot == null,
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .background(TERMINAL_BACKGROUND, MaterialTheme.shapes.medium)
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                    .then(liveTap)
                    .onSizeChanged { size ->
                        val columns = (size.width - viewportPaddingPx) / charWidthPx
                        val rows = ((size.height - viewportPaddingPx) / lineHeightPx).toInt()
                        vm.resizeToViewport(columns, rows)
                    },
            )
            key(state.session) {
                if (live) {
                    if (focused) TerminalSystemInput(
                        buffer = ime,
                        systemKeyboard = systemKeyboardRequested && !pocketDevKeyboardOpen,
                        onSend = vm::sendLive,
                        onEnter = vm::enterLive,
                        modifier = Modifier.focusRequester(focusRequester)
                            .onPreviewKeyEvent { hardware.handle(it.nativeKeyEvent) },
                    )
                    TerminalLiveInput(
                        enabled = focused && state.display != null,
                        keyboardOpen = pocketDevKeyboardOpen,
                        maxKeyboardHeight = keyboardHeight,
                        onShowSystemKeyboard = showSystemKeyboard,
                        onToggleKeyboard = {
                            ime.flush(vm::sendLive)
                            keyboard?.hide()
                            systemKeyboardRequested = false
                            pocketDevKeyboardOpen = !pocketDevKeyboardOpen
                            if (focused) focusRequester.requestFocus()
                        },
                        onSend = ::sendFromTerminal,
                        onArrow = ::pressFromTerminal,
                        onEnter = {
                            ime.flush(vm::sendLive)
                            vm.enterLive()
                        },
                    )
                } else key(state.secretPrompt) {
                    TerminalInput(
                        running = state.running,
                        secretPrompt = state.secretPrompt,
                        onSendLine = vm::sendLine,
                        onSend = vm::send,
                        onArrow = vm::press,
                        onInterrupt = vm::interrupt,
                        draft = if (state.secretPrompt) secretDraft else vm.draft,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TerminalOutput(text: AnnotatedString, cursorOffset: Int?, follow: Boolean, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val currentText by rememberUpdatedState(text.text)
    val currentCursor by rememberUpdatedState(cursorOffset)
    LaunchedEffect(follow) {
        if (follow) snapshotFlow {
            val cursorTop = layout?.takeIf { it.layoutInput.text.text == currentText }?.let { measured ->
                currentCursor?.takeIf { it in currentText.indices }?.let { offset ->
                    measured.getLineTop(measured.getLineForOffset(offset)).toInt()
                }
            }
            // Keyboard toggles change the available height even when the shell prints nothing.
            Triple(scroll.maxValue, cursorTop, currentText)
        }.collect { (bottom, cursorTop) ->
            if (bottom != Int.MAX_VALUE) scroll.scrollTo(minOf(bottom, cursorTop ?: bottom))
        }
    }
    Box(modifier) {
        SelectionContainer(
            modifier = Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(horizontalScroll).padding(TERMINAL_PADDING),
        ) {
            val output: @Composable () -> Unit = {
                Text(
                    text = text, modifier = Modifier.fillMaxSize(), color = TERMINAL_FOREGROUND,
                    style = TERMINAL_TEXT_STYLE, softWrap = false, onTextLayout = { layout = it },
                )
            }
            if (follow) DisableSelection { output() } else output()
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
    draft: MutableState<String> = remember { mutableStateOf("") },
) {
    // Deliberately not saveable: a draft may be a password and must not enter Android's saved state.
    var input by draft
    var hideInput by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val sensitive = hideInput || secretPrompt
    // A draft typed while input was hidden must never reappear in plain text on its own.
    var wasSensitive by remember { mutableStateOf(false) }
    LaunchedEffect(sensitive) {
        revealed = false
        if (wasSensitive && !sensitive) input = ""
        wasSensitive = sensitive
    }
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
        SuggestedButton(running && input.isNotEmpty(), enabled = running, onClick = submit) { Text(if (input.isEmpty()) "Enter ↵" else "Send ↵") }
    }
    if (sensitive) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Hidden on this phone and never saved. The remote program decides whether it echoes the reply.",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hideInput && !secretPrompt) QuietButton(onClick = { hideInput = false }) { Text("Discard") }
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
