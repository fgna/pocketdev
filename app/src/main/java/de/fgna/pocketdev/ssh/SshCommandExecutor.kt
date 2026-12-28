package de.fgna.pocketdev.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.direct.Signal
import java.io.BufferedWriter
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

interface SshCommandExecutor {
    fun execute(
        profile: SshProfile,
        secret: String,
        command: String,
        stdinText: String? = null,
        commandId: String? = null,
        interactiveSudo: Boolean = true,
    ): Flow<CommandEvent>

    fun sendInput(commandId: String, text: String): Boolean = false
    fun captureInput(commandId: String): CommandInputHandle? = null
    fun cancel(commandId: String): Boolean = false
}

class SshjCommandExecutor : SshCommandExecutor {
    private data class ActiveCommand(
        val ssh: SSHClient,
        val session: Session,
        val remote: Session.Command,
        val writer: BufferedWriter,
        val emit: (CommandEvent) -> Unit,
        val sudoGeneration: AtomicLong,
    )

    override fun sendInput(commandId: String, text: String): Boolean = sendInputTo(commandId, text)

    override fun captureInput(commandId: String): CommandInputHandle? = captureInputFor(commandId)

    override fun cancel(commandId: String): Boolean = cancelMatching(commandId)

    override fun execute(
        profile: SshProfile,
        secret: String,
        command: String,
        stdinText: String?,
        commandId: String?,
        interactiveSudo: Boolean,
    ): Flow<CommandEvent> = channelFlow {
        var ssh: SSHClient? = null
        var session: Session? = null
        var remote: Session.Command? = null
        var writer: BufferedWriter? = null
        var completion: CommandEvent? = null
        var discoveredFingerprint: String? = null
        // Anonymous status probes must never share a control slot, even when their text is identical.
        val controlKey = commandId ?: "probe-${UUID.randomUUID()}"
        cancelledCommands.remove(controlKey)
        send(CommandEvent.Connecting)

        try {
            val connected = withContext(Dispatchers.IO) {
                SshConnectionFactory.connect(profile, onClient = {
                    ssh = it
                    if (commandId != null) {
                        connectingCommands[controlKey] = it
                        notifyActiveCommandListeners()
                    }
                    check(!cancelledCommands.contains(controlKey)) { "Cancelled" }
                }, onDiscoveredFingerprint = { discoveredFingerprint = it }, keepAlive = true)
            }
            ssh = connected

            if (profile.hostKeySha256.isBlank()) {
                val fingerprint = discoveredFingerprint
                    ?: throw IllegalStateException("Server host key fingerprint could not be read.")
                send(CommandEvent.HostKeyTrustRequired(fingerprint))
                return@channelFlow
            }

            withContext(Dispatchers.IO) { SshConnectionFactory.authenticate(connected, profile, secret) }
            send(CommandEvent.Connected)

            session = withContext(Dispatchers.IO) { connected.startSession() }
            val effectiveCommand = RemoteShellCommand.build(command, profile.loginShell, interactiveSudo, profile.fish)
            remote = withContext(Dispatchers.IO) { session.exec(effectiveCommand) }
            writer = remote.outputStream.bufferedWriter()
            val sudoGeneration = AtomicLong(0)
            activeCommands[controlKey] = ActiveCommand(
                ssh = connected,
                session = session,
                remote = remote,
                writer = writer,
                emit = { event -> launch { send(event) }; Unit },
                sudoGeneration = sudoGeneration,
            )
            if (commandId != null) {
                activeUserCommands += controlKey
                connectingCommands.remove(controlKey)
                notifyActiveCommandListeners()
                // Stop may have arrived while authentication or channel setup was still in progress.
                if (cancelledCommands.contains(controlKey)) throw IllegalStateException("Cancelled")
            }

            if (stdinText != null) {
                withContext(Dispatchers.IO) {
                    synchronized(writer) {
                        writer.write(stdinText)
                        writer.newLine()
                        writer.flush()
                    }
                }
            }

            // Own scope: a dropped connection fails the readers. It must end as ConnectionFailed below
            // instead of cancelling the whole flow and crashing its collector.
            coroutineScope {
                suspend fun readOutput(input: InputStream, kind: OutputStreamKind) {
                    if (interactiveSudo) {
                        val events = mutableListOf<CommandEvent>()
                        val parser = SudoPromptParser { event ->
                            events.add(if (event is CommandEvent.Output) event.copy(stream = kind) else event)
                        }
                        suspend fun flushEvents() {
                            for (event in events) {
                                if (event == CommandEvent.SudoPasswordRequired) sudoGeneration.incrementAndGet()
                                send(event)
                            }
                            events.clear()
                        }
                        stream(input) { text ->
                            parser.accept(text)
                            flushEvents()
                        }
                        parser.finish()
                        flushEvents()
                    } else {
                        stream(input) { text -> send(CommandEvent.Output(kind, text)) }
                    }
                }
                val stdoutJob = launch(Dispatchers.IO) { readOutput(remote.inputStream, OutputStreamKind.STDOUT) }
                val stderrJob = launch(Dispatchers.IO) { readOutput(remote.errorStream, OutputStreamKind.STDERR) }

                withContext(Dispatchers.IO) { remote.join() }
                stdoutJob.join()
                stderrJob.join()
            }
            val exitCode = if (cancelledCommands.contains(controlKey)) 130 else remote.exitStatus ?: -1
            completion = CommandEvent.Completed(exitCode, confirmed = remote.exitStatus != null || exitCode != 130)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (cancelledCommands.contains(controlKey)) {
                completion = CommandEvent.Completed(130, confirmed = false)
            } else {
                completion = CommandEvent.ConnectionFailed(
                    error.message ?: error::class.java.simpleName, sshFailureKind(error),
                    (error as? SshConnectException)?.publicKeyFingerprint,
                )
            }
        } finally {
            connectingCommands.remove(controlKey)
            retireInput(controlKey)
            if (commandId != null) {
                activeUserCommands.remove(controlKey)
                notifyActiveCommandListeners()
            }
            cancelledCommands.remove(controlKey)
            // Also release the connection when the collector itself was cancelled.
            withContext(NonCancellable + Dispatchers.IO) {
                // Disconnect first: closing a channel waits for the server, which waits for the process.
                ssh?.let { client ->
                    runCatching { client.disconnect() }
                    runCatching { client.close() }
                }
                runCatching { writer?.close() }
                runCatching { remote?.close() }
                runCatching { session?.close() }
            }
        }
        // Publish the terminal state only after control handles and resources are retired.
        // A new run in the same project cannot be removed by the previous run's cleanup.
        send(completion)
    }

    private suspend fun stream(input: InputStream, onChunk: suspend (String) -> Unit) {
        // A Reader preserves UTF-8 characters split across network reads.
        val reader = input.reader(Charsets.UTF_8)
        val buffer = CharArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            if (count > 0) onChunk(String(buffer, 0, count))
        }
    }

    companion object {
        private const val SUDO_PROMPT = SudoPromptParser.MARKER

        /** Reuse the exact stdin-backed sudo prompt in nested Bash shells. */
        internal fun interactiveSudoPrelude(): String = """
            exec 3<&0
            sudo() {
              command sudo -S -p '$SUDO_PROMPT' -v <&3 || return
              command sudo -n "$@"
            }
        """.trimIndent()
        private val activeCommands = ConcurrentHashMap<String, ActiveCommand>()
        private val connectingCommands = ConcurrentHashMap<String, SSHClient>()
        private val activeUserCommands = ConcurrentHashMap.newKeySet<String>()
        private val activeCommandListeners = ConcurrentHashMap.newKeySet<(Int) -> Unit>()
        private val cancelledCommands = ConcurrentHashMap.newKeySet<String>()

        /** Commands that go on without a connection. Each can be stopped at any time, also between two connections. */
        private val detachedCommands = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

        internal fun holdDetached(commandId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also {
            detachedCommands[commandId] = it
            notifyActiveCommandListeners()
        }

        internal fun releaseDetached(commandId: String, stop: CompletableDeferred<Unit>) {
            detachedCommands.remove(commandId, stop)
            notifyActiveCommandListeners()
        }

        private fun userCommands() = (activeUserCommands + connectingCommands.keys + detachedCommands.keys).distinct()

        fun activeUserCommandCount(): Int = userCommands().size

        fun cancelAllActiveUserCommands(): Int {
            // Each Stop may wait for its process, and callers include the notification on the main thread.
            val commandIds = userCommands()
            commandIds.forEach { commandId ->
                thread(name = "pocketdev-stop", isDaemon = true) { cancelMatching(commandId) }
            }
            return commandIds.size
        }

        fun addActiveCommandListener(listener: (Int) -> Unit): () -> Unit {
            activeCommandListeners += listener
            listener(activeUserCommandCount())
            return {
                activeCommandListeners -= listener
            }
        }

        private fun notifyActiveCommandListeners() {
            val count = activeUserCommandCount()
            activeCommandListeners.forEach { listener -> runCatching { listener(count) } }
        }

        private fun retireInput(commandId: String) {
            val active = activeCommands[commandId] ?: return
            synchronized(active.writer) {
                activeCommands.remove(commandId, active)
            }
        }

        fun captureInputFor(commandId: String, sudoGeneration: Long? = null): CommandInputHandle? {
            val active = activeCommands[commandId] ?: return null
            val submitted = AtomicBoolean(false)
            return CommandInputHandle(
                writer = active.writer,
                isCurrent = {
                    activeCommands[commandId] === active && !cancelledCommands.contains(commandId) &&
                        (sudoGeneration == null || !submitted.get() && active.sudoGeneration.get() == sudoGeneration)
                },
                onSent = {
                    if (sudoGeneration != null) {
                        submitted.set(true)
                        active.emit(CommandEvent.SudoPasswordSubmitted(sudoGeneration))
                    }
                },
            )
        }

        fun sendInputTo(commandId: String, text: String): Boolean {
            val active = activeCommands[commandId] ?: return false
            val generation = active.sudoGeneration.get()
            val handle = captureInputFor(commandId) ?: return false
            if (!handle.sendLine(text)) return false
            active.emit(CommandEvent.SudoPasswordSubmitted(generation))
            return true
        }

        /**
         * Stop exactly this command. Blocks while the remote process group gets a chance to finish cleanly,
         * so call it from a background thread. Closing the channel alone would leave the process running,
         * because a command without a terminal receives no hangup.
         */
        fun cancelMatching(commandId: String): Boolean {
            val detached = detachedCommands[commandId]
            detached?.complete(Unit)
            val active = activeCommands[commandId]
            if (active == null) {
                val connecting = connectingCommands[commandId] ?: return detached != null
                cancelledCommands += commandId
                // A polite disconnect leaves a running key exchange waiting for its timeout. The closed socket ends it.
                runCatching { connecting.socket?.close() }
                return true
            }
            if (!cancelledCommands.add(commandId)) return true // Stop is already in progress.
            for ((signal, graceMs) in STOP_SIGNALS) {
                if (!signalProcessGroup(active.ssh, signal) && runCatching { active.remote.signal(signal) }.isFailure) break
                if (runCatching { active.remote.join(graceMs, TimeUnit.MILLISECONDS) }.isSuccess) break
            }
            // The interrupted command releases its own channels once the connection is gone.
            runCatching { active.ssh.disconnect() }
            runCatching { active.ssh.close() }
            return true
        }

        /**
         * OpenSSH silently ignores signal requests for root logins and before version 7.9. A second channel
         * on the same connection can signal instead: each command has its own connection, so the only other
         * child of this connection's server process is the process group that Stop owns.
         */
        private fun signalProcessGroup(ssh: SSHClient, signal: Signal): Boolean {
            val delivered = AtomicBoolean(false)
            // Bounded separately, because opening a channel on a dead connection waits much longer.
            thread(name = "pocketdev-signal", isDaemon = true) {
                runCatching {
                    ssh.startSession().use { session ->
                        val command = session.exec(signalSiblingsCommand(signal))
                        command.join(SIGNAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        delivered.set(command.exitStatus == 0)
                    }
                }
            }.join(SIGNAL_TIMEOUT_MS)
            return delivered.get()
        }

        /** The login shell may be anything, so it is replaced by sh; exec keeps the parent process. */
        private fun signalSiblingsCommand(signal: Signal) = RemoteShellCommand.posix(
            "found=1; for p in \$(ps -A -o pid= -o ppid= | while read -r p q; do [ \"\$q\" = \"\$PPID\" ] && echo \"\$p\"; done); do " +
            "[ \"\$p\" = \"\$\$\" ] || { kill -s ${signal.name} -- \"-\$p\" && found=0; }; done; exit \$found",
        )

        private const val SIGNAL_TIMEOUT_MS = 2_000L

        private val STOP_SIGNALS = listOf(Signal.INT to 1_500L, Signal.TERM to 1_000L, Signal.KILL to 500L)
    }
}
