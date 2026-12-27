package de.fgna.pocketdev.ssh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated SSH PTY lifecycle. The non-PTY command runner is deliberately unchanged.
 * A shell with a real SSH PTY allows interactive programs to read from /dev/tty.
 */
class PtyTerminalSession(username: String = "") {
    @Volatile private var ssh: SSHClient? = null
    @Volatile private var session: Session? = null
    @Volatile private var shell: Session.Shell? = null
    @Volatile private var input: OutputStream? = null
    private val active = AtomicBoolean(false)
    private val activityId = java.util.UUID.randomUUID().toString()
    private val lifecycle = ShellLifecycle()
    private val transcript = TerminalCommandTranscript(username)
    internal val lastCommandAndOutput: String? get() = transcript.lastCompleted
    /** Whether the user has already typed something into this session. */
    private var typed = false

    /** What the shell reported last. Only meaningful after [watch], on the thread that delivers the output. */
    val activity: ShellActivity get() = lifecycle.activity

    /** Follows the shell through the control strings that arrive on its [screen]. Call before [run]. */
    fun watch(screen: TerminalScreen) {
        screen.onControlString = { control ->
            lifecycle.accept(
                control,
                install = { hooks -> sendUnlessTyped(hooks).also { if (it) screen.mark() } },
                // The hooks are of no interest to the user, but their own input must stay visible.
                installed = { if (!hasTyped()) screen.rewind() },
            )?.let { transcript.onActivity(it, screen) }
        }
    }

    suspend fun run(
        profile: SshProfile,
        secret: String,
        directory: String,
        size: () -> Pair<Int, Int>,
        onOutput: (String) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        require(profile.hostKeySha256.isNotBlank()) { "Trust this SSH host in PocketDev first." }
        val startup = projectStartupCommand(directory, profile.fish, lifecycle)
        check(active.compareAndSet(false, true)) { "PTY session is already running" }
        PtyActivityRegistry.begin(activityId)
        try {
            // Keepalive detects a lost network; otherwise a dead terminal would look alive forever.
            val client = SshConnectionFactory.connect(profile, keepAlive = true, onClient = {
                ssh = it
                check(active.get()) { "Terminal closed" }
            })
            SshConnectionFactory.authenticate(client, profile, secret)
            val channel = client.startSession()
            session = channel
            val (columns, rows) = size()
            channel.allocatePTY("xterm", columns, rows, 0, 0, emptyMap())
            val remote = channel.startShell()
            shell = remote
            // A viewport measurement can arrive during SSH authentication.
            size().let { (width, height) ->
                if (width != columns || height != rows) runCatching { remote.changeWindowDimensions(width, height, 0, 0) }
            }
            // Never leave users in $HOME when the project directory is missing.
            // A failed initial write also aborts the PTY instead of showing a misleading shell.
            val stream = remote.outputStream
            check(active.get() && runCatching {
                stream.write(startup.toByteArray(Charsets.UTF_8))
                stream.flush()
            }.isSuccess) { "Could not initialize the remote project directory." }
            // Only now: input typed earlier would run first, still in the home directory.
            input = stream
            // Reader buffers split UTF-8 sequences across SSH network chunks.
            // Decoding each byte chunk independently corrupts Unicode terminal output.
            val reader = remote.inputStream.reader(Charsets.UTF_8)
            val buffer = CharArray(4096)
            while (active.get()) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (count > 0) onOutput(String(buffer, 0, count))
            }
            remote.join()
            Unit // PTY shell exit status is not a reliable command result.
        } catch (error: java.io.IOException) {
            if (active.get()) throw error // Otherwise close() ended the connection on purpose.
        } finally {
            active.set(false)
            PtyActivityRegistry.end(activityId)
            // Disconnect first: closing a channel waits for the server, which waits for the shell.
            runCatching { ssh?.disconnect() }
            runCatching { ssh?.close() }
            runCatching { shell?.close() }
            runCatching { session?.close() }
            input = null
            shell = null
            session = null
            ssh = null
        }
    }

    /** Sends what the user typed. */
    @Synchronized fun send(text: String): Boolean {
        if (input != null) typed = true
        return write(text)
    }

    /** Answers a query of the remote program on behalf of the terminal. */
    @Synchronized fun reply(text: String): Boolean = write(text)

    /** After user input a program may be reading, and it must never receive a line of PocketDev. */
    @Synchronized private fun sendUnlessTyped(text: String): Boolean = !typed && write(text)

    @Synchronized private fun hasTyped() = typed

    private fun write(text: String): Boolean {
        if (!active.get()) return false
        return runCatching { input?.apply { write(text.toByteArray(Charsets.UTF_8)); flush() } != null }.getOrDefault(false)
    }

    fun resize(columns: Int, rows: Int): Boolean {
        if (columns !in 20..500 || rows !in 5..300) return false
        val current = shell ?: return false
        return runCatching {
            current.changeWindowDimensions(columns, rows, 0, 0)
            true
        }.getOrDefault(false)
    }

    fun interrupt(): Boolean = send("\u0003")

    fun close() {
        active.set(false)
        // Hangs up the remote terminal; run() then releases its own channels.
        runCatching { ssh?.disconnect() }
    }

    companion object {
        /** Stands for the home directory, whose path is not known before the first connection. */
        const val HOME = "~"

        /** One line that sh, Bash, zsh and fish understand, because the login shell reads it. */
        internal fun projectStartupCommand(directory: String, fish: Boolean = false, lifecycle: ShellLifecycle = ShellLifecycle()): String {
            require((directory == HOME || directory.startsWith("/")) && '\n' !in directory && '\r' !in directory) {
                "Project directory must be a valid absolute path."
            }
            val change = if (directory == HOME) "cd" else "cd " + RemoteShellCommand.quote(directory)
            fun end(reason: String) = " || " + RemoteShellCommand.posix("echo \"PocketDev: $reason\" >&2; exit 1")
            return if (fish) "$change && exec fish -l -C ${RemoteShellCommand.quote(lifecycle.reportFish)}" + end("fish or the project directory is unavailable") + "\n"
            else change + end("project directory unavailable") + "; ${lifecycle.report}\n"
        }
    }
}
