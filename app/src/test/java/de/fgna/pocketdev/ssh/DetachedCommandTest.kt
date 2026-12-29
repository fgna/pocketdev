package de.fgna.pocketdev.ssh

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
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
    private inner class Run(val sshd: LocalSshd, val relay: SshRelay, val id: String) {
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
        SshRelay(sshd.profile.port).use { relay ->
            runBlocking { withTimeout(120_000) { block(Run(sshd, relay, id)) } }
            assertEquals("still registered", false, SshjCommandExecutor.cancelMatching(id))
        }
    }

    private fun alive(pid: String) = runCatching { File("/proc/$pid/stat").readText().substringAfterLast(") ")[0] != 'Z' }.getOrDefault(false)

    @Test fun aNewProcessAttachesToRunningAndCompletedJobsWithoutStartingAnything() = test("process-resume") { run ->
        val jobId = java.util.UUID.randomUUID().toString()
        fun command(resume: Boolean) = DetachedCommand(run.id, jobId = jobId, resumeOnly = resume) { script, id ->
            run.executor.execute(run.sshd.profile.copy(port = run.relay.port), run.sshd.clientKey, script, commandId = id)
        }
        val first = launch(Dispatchers.IO) {
            command(false).execute("echo run >> \$HOME/runs; echo first; until [ -e \$HOME/go ]; do sleep 0.1; done; echo last; exit 7", false)
                .collect { run.events += it }
        }
        run.until("first output") { run.events.any { it is CommandEvent.Output && "first" in it.text } }
        first.cancel()
        // Process death closes every socket; cancellation alone cannot interrupt SSHJ's blocking join.
        run.relay.cut()
        first.join()
        val second = launch(Dispatchers.IO) {
            command(true).execute("echo DUPLICATE >> \$HOME/runs", false).collect { run.state = CommandStateReducer.reduce(run.state, it) }
        }
        run.until("replayed output") { "first" in run.state.stdout }
        run.file("go").writeText("")
        second.join()
        assertEquals("first\nlast\n", run.state.stdout)
        assertEquals(7, run.state.exitCode)
        run.state = CommandUiState()
        command(true).execute("echo DUPLICATE >> \$HOME/runs", false).collect { run.state = CommandStateReducer.reduce(run.state, it) }
        assertEquals("first\nlast\n", run.state.stdout)
        assertEquals(7, run.state.exitCode)
        assertEquals("run\n", run.file("runs").readText())
    }

    @Test fun answeredPasswordsAreNotReplayedAsPromptsAfterRecreation() = test("process-input") { run ->
        val jobId = java.util.UUID.randomUUID().toString()
        val answered = java.util.concurrent.atomic.AtomicInteger()
        fun command(resume: Boolean) = DetachedCommand(run.id, jobId = jobId, resumeOnly = resume,
            answered = answered.get(), onAnswered = { answered.set(it) }) { script, id ->
            run.executor.execute(run.sshd.profile.copy(port = run.relay.port), run.sshd.clientKey, script, commandId = id)
        }
        val marker = SudoPromptParser.MARKER
        val first = launch(Dispatchers.IO) {
            command(false).execute("printf %s $marker >&2; read -r a; echo answered; until [ -e \$HOME/go ]; do sleep 0.1; done; printf %s $marker >&2; read -r b; echo done", false)
                .collect { run.state = CommandStateReducer.reduce(run.state, it) }
        }
        run.until("first prompt") { run.state.awaitingSudoPassword }
        assertTrue(run.executor.sendInput(run.id, "fixture password"))
        run.until("answered") { answered.get() == 1 && "answered" in run.state.stdout }
        first.cancel()
        // Process death closes every socket; cancellation alone cannot interrupt SSHJ's blocking join.
        run.relay.cut()
        first.join()
        run.state = CommandUiState()
        val second = launch(Dispatchers.IO) {
            command(true).execute("", false).collect { run.state = CommandStateReducer.reduce(run.state, it) }
        }
        run.until("replay") { "answered" in run.state.stdout }
        delay(300)
        assertFalse(run.state.awaitingSudoPassword)
        run.file("go").writeText("")
        run.until("next prompt") { run.state.awaitingSudoPassword }
        assertTrue(run.executor.sendInput(run.id, "second fixture password"))
        second.join()
        assertEquals(0, run.state.exitCode)
        assertEquals(2, answered.get())
    }

    @Test fun missingOrExpiredJobsAreUnavailableAndNeverRecreated() = test("process-missing") { run ->
        val jobId = java.util.UUID.randomUUID().toString()
        repeat(3) { attempt ->
            if (attempt == 1) run.file(".cache/pocketdev/jobs/$jobId").mkdirs()
            if (attempt == 2) {
                // A stale PID belonging to some other process is not our running job.
                run.file(".cache/pocketdev/jobs/$jobId/pid").writeText("1")
                run.file(".cache/pocketdev/jobs/$jobId/out").writeText("partial\n")
                run.file(".cache/pocketdev/jobs/$jobId/err").writeText("")
            }
            DetachedCommand(run.id, jobId = jobId, resumeOnly = true) { script, id ->
                run.executor.execute(run.sshd.profile.copy(port = run.relay.port), run.sshd.clientKey, script, commandId = id)
            }.execute("touch \$HOME/duplicate", false).collect { run.state = CommandStateReducer.reduce(run.state, it) }
            assertTrue(run.state.stderr, (if (attempt == 2) DetachedCommand.NO_RESULT else DetachedCommand.UNAVAILABLE) in run.state.stderr)
            assertFalse(run.file("duplicate").exists())
        }
        assertEquals("1", run.file(".cache/pocketdev/jobs/$jobId/pid").readText())
        assertFalse(run.file(".cache/pocketdev/jobs/$jobId/exit").exists())
    }

    /** Following a build must not read the process list several times a second. A server without this ps works, too. */
    @Test fun followingIsCheapAndDoesNotNeedPs() = test("detached-ps") { run ->
        File(run.sshd.home, "bin").mkdirs()
        run.file("bin/ps").apply { writeText("#!/bin/sh\necho call >> \"${run.sshd.home}/calls\"\nexit 1\n"); setExecutable(true) }
        val follow = DetachedCommand(run.id) { script, id ->
            run.executor.execute(run.sshd.profile, run.sshd.clientKey, "PATH=\"${run.sshd.home}/bin:\$PATH\"; export PATH; $script", commandId = id)
        }
        follow.execute("sleep 2; echo done", false).collect { run.state = CommandStateReducer.reduce(run.state, it) }
        assertEquals("done\n", run.state.stdout)
        assertEquals(0, run.state.exitCode)
        assertEquals(1, run.file("calls").readLines().size)
    }

    /** Without a usable ps, Stop ends the own job, but never a process that only might be it. */
    @Test fun stopNeedsProofOfOwnership() = test("detached-owner") { run ->
        File(run.sshd.home, "bin").mkdirs()
        val ps = run.file("bin/ps").apply { writeText("#!/bin/sh\nexit 1\n"); setExecutable(true) }
        val jobId = java.util.UUID.randomUUID().toString()
        fun command(resume: Boolean) = DetachedCommand(run.id, jobId = if (resume) jobId else java.util.UUID.randomUUID().toString(), resumeOnly = resume) { script, id ->
            run.executor.execute(run.sshd.profile, run.sshd.clientKey, "PATH=\"${run.sshd.home}/bin:\$PATH\"; export PATH; $script", commandId = id)
        }
        suspend fun stopped(resume: Boolean) {
            run.state = CommandUiState()
            val job = launch(Dispatchers.IO) { command(resume).execute("echo \$\$ > \$HOME/own; echo here; exec sleep 100", false).collect { run.state = CommandStateReducer.reduce(run.state, it) } }
            run.until("output") { "here" in run.state.stdout }
            withContext(Dispatchers.IO) { assertTrue(SshjCommandExecutor.cancelMatching(run.id)) }
            job.join()
        }
        stopped(resume = false)
        run.until("the own job to end") { !alive(run.file("own").readText().trim()) }

        // The job is gone, and another process has its number.
        val stranger = ProcessBuilder("setsid", "sh", "-c", "echo \$\$ > ${run.file("stranger")}; exec sleep 100").start()
        try {
            ps.writeText("#!/bin/sh\nexit 0\n")
            val job = run.file(".cache/pocketdev/jobs/$jobId").apply { mkdirs() }
            run.until("the stranger") { run.file("stranger").let { it.exists() && it.readText().isNotBlank() } }
            File(job, "pid").writeText(run.file("stranger").readText())
            File(job, "out").writeText("here\n")
            File(job, "err").writeText("")
            stopped(resume = true)
            assertTrue("${run.state}", alive(run.file("stranger").readText().trim()))
            assertFalse("${run.state}", File(job, "exit").exists())
            assertTrue("${run.state}", run.state.exitCode != 130 && "may still be running" in "${run.state}")
        } finally {
            stranger.destroyForcibly()
        }
    }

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
