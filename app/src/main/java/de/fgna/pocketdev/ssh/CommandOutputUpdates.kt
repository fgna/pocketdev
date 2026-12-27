package de.fgna.pocketdev.ssh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform

internal data class CommandOutputUpdate(
    val command: CommandUiState,
    val workingDirectory: String?,
    val trustFingerprint: String?,
)

/** Reduce every event off-main; only display snapshots may be coalesced, never input events.
 * The trailing snapshot (including completion) is always delivered, even after a short burst.
 */
internal fun Flow<CommandEvent>.commandOutputUpdates(
    initial: CommandUiState,
    commandId: String,
): Flow<CommandOutputUpdate> = flow {
    var state = initial
    var trustFingerprint: String? = null
    val parser = WorkingDirectoryOutputParser(commandId) { text ->
        state = CommandStateReducer.reduce(state, CommandEvent.Output(OutputStreamKind.STDOUT, text))
    }
    collect { event ->
        when {
            event is CommandEvent.Output && event.stream == OutputStreamKind.STDOUT -> parser.accept(event.text)
            else -> {
                if (event is CommandEvent.Completed || event is CommandEvent.ConnectionFailed || event is CommandEvent.Resumed) parser.finish()
                if (event is CommandEvent.HostKeyTrustRequired) trustFingerprint = event.fingerprint
                state = CommandStateReducer.reduce(state, event)
            }
        }
        emit(CommandOutputUpdate(state, parser.workingDirectory, trustFingerprint))
    }
}.flowOn(Dispatchers.Default).conflate().transform { update ->
    emit(update)
    // Limits main-thread state/persistence/layout work to at most 20 updates per second.
    delay(50)
}

/** Recognize the exact tab's cwd marker before display truncation. Ordinary input
 * prompts pass through immediately; only a possible marker at line start is withheld.
 */
internal class WorkingDirectoryOutputParser(commandId: String, private val output: (String) -> Unit) {
    private val marker = "__POCKETDEV_CWD__$commandId:"
    private var pending = ""
    private var lineStart = true
    var workingDirectory: String? = null
        private set

    fun accept(text: String) {
        var start = 0
        val visible = StringBuilder()
        while (start < text.length) {
            val newline = text.indexOf('\n', start)
            val end = if (newline < 0) text.length else newline + 1
            if (lineStart) {
                // A remote path cannot legitimately exceed this protocol limit. An
                // oversized candidate becomes ordinary visible output, never a growing buffer.
                val length = pending.length + end - start
                if (length <= 8192) {
                    pending += text.substring(start, end)
                    val candidate = pending.trimEnd('\r', '\n')
                    if (candidate.startsWith(marker) || marker.startsWith(candidate)) {
                        if (newline >= 0) {
                            val path = candidate.removePrefix(marker)
                            if (candidate.startsWith(marker) && path.startsWith('/')) workingDirectory = path
                            else visible.append(pending)
                            pending = ""
                        }
                    } else {
                        visible.append(pending)
                        pending = ""
                        lineStart = newline >= 0
                    }
                } else {
                    visible.append(pending).append(text, start, end)
                    pending = ""
                    lineStart = newline >= 0
                }
            } else {
                visible.append(text, start, end)
                lineStart = newline >= 0
            }
            start = end
        }
        if (visible.isNotEmpty()) output(visible.toString())
    }

    fun finish() {
        if (pending.startsWith(marker) && pending.removePrefix(marker).startsWith('/')) {
            workingDirectory = pending.removePrefix(marker)
        } else if (pending.isNotEmpty()) output(pending)
        pending = ""
    }
}
