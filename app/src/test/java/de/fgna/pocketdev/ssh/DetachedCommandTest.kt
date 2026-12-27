package de.fgna.pocketdev.ssh

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Runs against a real OpenSSH server through a relay that can cut every connection. */
class DetachedCommandTest {
    private class Relay(private val target: Int) : AutoCloseable {
        private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        private val sockets = CopyOnWriteArrayList<Socket>()
        @Volatile var open = true
        val port get() = server.localPort

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    if (!open) { client.close(); continue }
                    val remote = Socket("127.0.0.1", target)
                    sockets += listOf(client, remote)
                    for ((from, to) in listOf(client to remote, remote to client)) thread(isDaemon = true) {
                        runCatching { from.getInputStream().copyTo(to.getOutputStream()) }
                        runCatching { from.close() }
                        runCatching { to.close() }
                    }
                }
            }
        }

        fun cut(stayDown: Boolean = false) {
            open = !stayDown
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
        }

        override fun close() { server.close(); cut(stayDown = true) }
    }

    private inner class Run(val sshd: LocalSshd, val relay: Relay, val id: String) {
        val events = CopyOnWriteArrayList<CommandEvent>()
        @Volatile var state = CommandUiState(command = "x")
        val executor = SshjCommandExecutor()

        suspend fun execute(command: String, patienceMs: Long = 20_000) {
            val profile = sshd.profile.copy(port = relay.port)
            DetachedCommand(id, patienceMs, listOf(200L)) { script, commandId ->
                executor.execute(profile, sshd.clientKey, script, commandId = commandId, interactiveSudo = commandId != null)
            }.execute(command, loginShell = false).collect {
                events += it
                state = CommandStateReducer.reduce(state, it)
            }
        }

        suspend fun until(what: String, condition: () -> Boolean) {
            withContext(Dispatchers.IO) {
                val deadline = System.nanoTime() + 90_000_000_000
                while (!condition()) {
                    check(System.nanoTime() < deadline) { "no $what: $events" }
                    delay(20)
                }
            }
        }

        fun file(name: String) = File(sshd.home, name)
        val resumed get() = events.count { it == CommandEvent.Resumed }
    }

    private fun test(id: String, block: suspend kotlinx.coroutines.CoroutineScope.(Run) -> Unit): Unit = LocalSshd().use { sshd ->
        Relay(sshd.profile.port).use { relay ->
            runBlocking { withTimeout(120_000) { block(Run(sshd, relay, id)) } }
            assertEquals("still registered", false, SshjCommandExecutor.cancelMatching(id))
        }
    }

    private fun alive(pid: String) = runCatching { File("/proc/$pid/stat").readText().substringAfterLast(") ")[0] != 'Z' }.getOrDefault(false)

    @Test fun outputAndExitCodeArriveLikeWithoutDetaching() = test("detached-plain") { run ->
        val expected = SshjCommandExecutor().let { plain ->
            val seen = StringBuilder()
            plain.execute(run.sshd.profile, run.sshd.clientKey, "umask").collect { if (it is CommandEvent.Output) seen.append(it.text) }
            seen.toString()
        }
        run.execute("printf 'ünï\\n'; umask; printf err >&2; exit 7")
        assertEquals("ünï\n$expected", run.state.stdout)
        assertEquals("err", run.state.stderr)
        assertEquals(7, run.state.exitCode)
        val job = File(run.sshd.home, ".cache/pocketdev/jobs")
        assertEquals("[OWNER_READ, OWNER_WRITE, OWNER_EXECUTE]",
            java.nio.file.Files.getPosixFilePermissions(job.toPath()).sorted().toString())
    }

    @Test fun aLostConnectionIsRestoredAndTheCommandRunsOnce() = test("detached-lost") { run ->
        val job = launch(Dispatchers.IO) {
            run.execute("echo run >> \$HOME/runs; echo first; until [ -e \$HOME/go ]; do sleep 0.1; done; echo last; exit 3")
        }
        run.until("output") { "first" in run.state.stdout }
        run.relay.cut(stayDown = true)
        run.until("notice") { "Reconnecting" in run.state.stderr }
        assertTrue(run.state.running)
        assertTrue("the notification must stay", SshjCommandExecutor.activeUserCommandCount() > 0)
        delay(600)
        run.relay.open = true
        run.until("reconnect") { run.resumed == 1 && "first" in run.state.stdout }
        run.relay.cut()
        run.until("second reconnect") { run.resumed == 2 && "first" in run.state.stdout }
        run.file("go").writeText("")
        job.join()
        assertEquals("first\nlast\n", run.state.stdout)
        assertEquals(3, run.state.exitCode)
        assertEquals("run\n", run.file("runs").readText())
    }

    @Test fun aCommandThatEndedMeanwhileDeliversItsResult() = test("detached-ended") { run ->
        val job = launch(Dispatchers.IO) { run.execute("echo first; sleep 1; seq 30000; echo done >&2; touch \$HOME/over; exit 5") }
        run.until("output") { "first" in run.state.stdout }
        run.relay.cut(stayDown = true)
        run.until("end") { run.file("over").exists() }
        delay(300)
        run.relay.open = true
        job.join()
        assertTrue(run.state.stdout.endsWith("\n29999\n30000\n"))
        assertEquals("done\n", run.state.stderr)
        assertEquals(5, run.state.exitCode)
    }

    @Test fun inputReachesTheCommandAndAnsweredPromptsStayAnswered() = test("detached-input") { run ->
        val marker = SudoPromptParser.MARKER
        val job = launch(Dispatchers.IO) {
            run.execute("printf %s $marker >&2; read -r a; until [ -e \$HOME/go ]; do sleep 0.1; done; printf %s $marker >&2; read -r b; echo \"\$a+\$b\"")
        }
        run.until("prompt") { run.state.awaitingSudoPassword }
        run.relay.cut()
        run.until("prompt again") { run.resumed == 1 && run.state.awaitingSudoPassword }
        assertTrue(run.executor.sendInput(run.id, "one"))
        run.until("answer") { !run.state.awaitingSudoPassword }
        delay(500)
        run.relay.cut()
        run.until("reconnect") { run.resumed == 2 }
        delay(1_000)
        assertFalse("asks for an answered password", run.state.awaitingSudoPassword)
        run.file("go").writeText("")
        run.until("second prompt") { run.state.awaitingSudoPassword }
        assertTrue(run.executor.sendInput(run.id, "two"))
        job.join()
        assertEquals("one+two\n", run.state.stdout)
        // Input never touches the disk.
        assertFalse(run.file(".cache/pocketdev/jobs").walk().filter { it.isFile && it.name !in setOf("in", "out") }.any { "one" in it.readText() })
    }

    @Test fun withoutAPrivateFolderItRunsLikeBeforeButOnlyOnce() = test("detached-direct") { run ->
        run.file(".cache").writeText("in the way")
        run.execute("echo hello; exit 4")
        assertEquals("hello\n", run.state.stdout)
        assertEquals(4, run.state.exitCode)
        val job = launch(Dispatchers.IO) { run.execute("echo run >> \$HOME/runs; echo started; sleep 2") }
        run.until("output") { "started" in run.state.stdout }
        run.relay.cut()
        job.join()
        assertTrue(run.state.stderr, "Its result is unknown" in run.state.stderr)
        assertEquals(1, run.state.exitCode)
        assertEquals("run\n", run.file("runs").readText())
    }

    private fun stubborn(trap: String) = "$trap sleep 300 & echo \$! > \$HOME/child; echo \$\$ > \$HOME/main; echo started; while :; do wait; done"

    private fun assertGone(run: Run) {
        for (name in listOf("child", "main")) {
            val pid = run.file(name).readText().trim()
            val deadline = System.nanoTime() + 4_000_000_000
            while (alive(pid) && System.nanoTime() < deadline) Thread.sleep(50)
            assertFalse("$name survived Stop", alive(pid))
        }
        assertEquals(130, run.state.exitCode)
        assertNull(run.state.connectionError)
    }

    @Test fun stopEndsTheCommandWhileConnected() {
        for (trap in listOf("", "trap '' INT;", "trap '' INT TERM;")) test("detached-stop") { run ->
            val job = launch(Dispatchers.IO) { run.execute(stubborn(trap)) }
            run.until("output") { "started" in run.state.stdout }
            withContext(Dispatchers.IO) { assertTrue(SshjCommandExecutor.cancelMatching(run.id)) }
            job.join()
            assertGone(run)
        }
    }

    @Test fun stopWithoutAConnectionReachesTheServerLater() = test("detached-offline") { run ->
        val job = launch(Dispatchers.IO) { run.execute(stubborn("trap '' INT TERM;")) }
        run.until("output") { "started" in run.state.stdout }
        run.relay.cut(stayDown = true)
        run.until("notice") { "Reconnecting" in run.state.stderr }
        withContext(Dispatchers.IO) { assertTrue(SshjCommandExecutor.cancelMatching(run.id)) }
        run.relay.open = true
        job.join()
        assertGone(run)
    }

    @Test fun stopThatCannotReachTheServerSaysSo() = test("detached-unreached") { run ->
        val job = launch(Dispatchers.IO) { run.execute("echo \$\$ > \$HOME/main; echo started; exec sleep 300") }
        try {
            run.until("output") { "started" in run.state.stdout }
            run.relay.cut(stayDown = true)
            run.until("notice") { "Reconnecting" in run.state.stderr }
            SshjCommandExecutor.cancelMatching(run.id)
            job.join()
            assertTrue(run.state.connectionError.orEmpty(), run.state.connectionError.orEmpty().contains("may still be running"))
            assertNull(run.state.exitCode)
        } finally {
            ProcessHandle.of(run.file("main").readText().trim().toLong()).ifPresent { it.destroyForcibly() }
        }
    }

    @Test fun waitingEndsAndAFirstFailureIsNotRepeated() = test("detached-patience") { run ->
        val job = launch(Dispatchers.IO) { run.execute("echo started; sleep 3", patienceMs = 500) }
        run.until("output") { "started" in run.state.stdout }
        run.relay.cut(stayDown = true)
        job.join()
        assertTrue(run.state.connectionError.orEmpty().contains("could not be restored"))
        run.events.clear()
        run.execute("echo no")
        assertEquals(1, run.events.count { it is CommandEvent.ConnectionFailed })
        assertFalse(run.state.connectionError.orEmpty().contains("may still be running"))
    }
}
