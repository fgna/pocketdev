package de.fgna.pocketdev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.semantics.onClick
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
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
        key(terminal.id) { TerminalPage(terminal, live, state.usePocketDevKeyboard) }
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
private fun ColumnScope.TerminalPage(terminal: OpenTerminal, state: PtyTerminalState, usePocketDevKeyboard: Boolean) {
    val vm = terminal.controller
    var pocketDevKeyboardOpen by remember(state.session, usePocketDevKeyboard) { mutableStateOf(false) }
    var systemKeyboardRequested by remember(state.session, usePocketDevKeyboard) { mutableStateOf(false) }
    var selectionSnapshot by remember { mutableStateOf<String?>(null) }
    var manualSecretReply by remember(state.session) { mutableStateOf(false) }
    val secretReply = state.running && (state.secretPrompt || manualSecretReply)
    val focused = !secretReply && state.running && selectionSnapshot == null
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
    val showKeyboard: () -> Unit = {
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
    LaunchedEffect(focused) {
        if (focused) focusRequester.requestFocus() else systemKeyboardRequested = false
    }
    LaunchedEffect(secretReply) {
        if (secretReply) {
            keyboard?.hide()
            pocketDevKeyboardOpen = false
            selectionSnapshot = null
        }
    }
    BackHandler(enabled = !secretReply && pocketDevKeyboardOpen) { pocketDevKeyboardOpen = false }
    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp)) {
        val keyboardHeight = (maxHeight - 164.dp).coerceIn(0.dp, 270.dp)
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PocketDevSectionLabel(
                    if (selectionSnapshot == null) "Live output" else "Frozen · long-press to select",
                    modifier = Modifier.weight(1f),
                )
                if (!state.running) TextButton(onClick = vm::reconnect) { Text("Reconnect") }
                if (focused) QuietButton(onClick = { manualSecretReply = true }) { Text("Secret reply") }
                QuietButton(enabled = selectionSnapshot != null || state.output.isNotEmpty(), onClick = {
                    selectionSnapshot = if (selectionSnapshot == null) state.output else null
                }) { Text(if (selectionSnapshot == null) "Select text" else "Resume live") }
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val showOnTap by rememberUpdatedState(showKeyboard)
            val liveTap = if (focused) Modifier
                .pointerInput(Unit) { detectTapGestures { showOnTap() } }
                .semantics {
                    onClick(label = "Show terminal keyboard") {
                        showOnTap()
                        true
                    }
                }
            else Modifier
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
                if (secretReply) {
                    TerminalSecretInput(
                        onReply = { reply ->
                            manualSecretReply = false
                            vm.sendLine(reply)
                        },
                        onInterrupt = {
                            manualSecretReply = false
                            vm.interrupt()
                        },
                        onDiscard = if (manualSecretReply && !state.secretPrompt) {
                            { manualSecretReply = false }
                        } else null,
                    )
                } else {
                    if (focused) TerminalSystemInput(
                        buffer = ime,
                        systemKeyboard = systemKeyboardRequested && !usePocketDevKeyboard,
                        onSend = vm::sendLive,
                        onEnter = vm::enterLive,
                        modifier = Modifier.focusRequester(focusRequester)
                            .onPreviewKeyEvent { hardware.handle(it.nativeKeyEvent) },
                    )
                    TerminalLiveInput(
                        enabled = focused && state.display != null,
                        keyboardOpen = pocketDevKeyboardOpen,
                        maxKeyboardHeight = keyboardHeight,
                        onHideKeyboard = { pocketDevKeyboardOpen = false },
                        onSend = ::sendFromTerminal,
                        onArrow = ::pressFromTerminal,
                        onEnter = {
                            ime.flush(vm::sendLive)
                            vm.enterLive()
                        },
                        showInterrupt = !usePocketDevKeyboard,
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

/** Only shown for protected replies. The text is dropped as soon as the field leaves the session. */
@Composable
internal fun TerminalSecretInput(
    onReply: (String) -> Unit,
    onInterrupt: () -> Unit,
    onDiscard: (() -> Unit)? = null,
) {
    var input by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    fun clear() {
        input = ""
        revealed = false
    }
    val submit = {
        val reply = input
        clear()
        onReply(reply)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("Hidden reply") },
            modifier = Modifier.weight(1f),
            singleLine = true,
            visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Send,
            ),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            trailingIcon = {
                IconButton(onClick = { revealed = !revealed }) {
                    Icon(
                        painter = painterResource(if (revealed) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                        contentDescription = if (revealed) "Hide reply" else "Show reply",
                    )
                }
            },
        )
        SuggestedButton(input.isNotEmpty(), onClick = submit) { Text(if (input.isEmpty()) "Enter ↵" else "Send ↵") }
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        QuietButton(onClick = {
            clear()
            onInterrupt()
        }) { Text("Ctrl-C") }
        Text(
            "Hidden on this phone. The remote program can still echo the reply.",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        onDiscard?.let { discard ->
            QuietButton(onClick = {
                clear()
                discard()
            }) { Text("Discard") }
        }
    }
}
