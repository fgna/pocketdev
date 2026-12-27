package de.fgna.pocketdev.ssh

import de.fgna.pocketdev.PocketDevState
import de.fgna.pocketdev.ProjectSessionState
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.WorkspaceTab
import de.fgna.pocketdev.project.WorkspaceTabSelection
import java.io.StringWriter
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class Issue149CommandOutputTest {
    private fun append(state: CommandUiState, text: String, stream: OutputStreamKind = OutputStreamKind.STDOUT) =
        CommandStateReducer.reduce(state, CommandEvent.Output(stream, text))

    @Test fun largeMultilineAndSingleLineOutputStayBounded() {
        var state = CommandUiState(command = "synthetic", running = true)
        repeat(4096) { state = append(state, "synthetic $it: " + "x".repeat(256) + "\n") }
        assertTrue(state.stdout.length <= 160 * 1024)
        assertTrue(state.outputTail!!.length <= CommandStateReducer.MAX_OUTPUT_TAIL)
        assertTrue(state.outputTail!!.count { it == '\n' } <= 200)
        assertTrue(state.combinedOutput.startsWith("[Earlier output omitted;"))
        assertTrue(state.outputTail!!.endsWith("synthetic 4095: " + "x".repeat(256) + "\n"))

        state = append(state, "{\"synthetic\":\"")
        repeat(1024) { state = append(state, "x".repeat(8192)) }
        state = append(state, "\"}\n")
        assertTrue(state.stdout.length <= 160 * 1024)
        assertEquals(CommandStateReducer.MAX_OUTPUT_TAIL, state.outputTail!!.length)
        assertTrue(state.outputTail!!.endsWith("\"}\n"))
        assertNull(state.inputPrompt)
    }

    @Test(timeout = 10_000) fun burstyMixedStreamsRetainArrivalOrderAndCompletion() = runBlocking {
        val expected = StringBuilder()
        val allProduced = CompletableDeferred<Unit>()
        val updates = mutableListOf<CommandOutputUpdate>()
        flow {
            emit(CommandEvent.Connecting)
            repeat(4000) { index ->
                val text = "${index};"
                expected.append(text)
                emit(CommandEvent.Output(if (index % 2 == 0) OutputStreamKind.STDOUT else OutputStreamKind.STDERR, text))
            }
            emit(CommandEvent.Completed(7))
            allProduced.complete(Unit)
        }.commandOutputUpdates(CommandUiState(command = "synthetic"), "first").collect {
            // Hold the consumer while the producer finishes, proving bounded coalescing
            // without a machine-speed threshold or timing assertion.
            allProduced.await()
            updates.add(it)
        }
        val state = updates.last().command
        assertFalse(state.running)
        assertEquals(7, state.exitCode)
        assertEquals(expected.toString().takeLast(CommandStateReducer.MAX_OUTPUT_TAIL), state.outputTail)
        assertTrue(state.outputTruncated)
        // Thousands of input events must not become thousands of main-thread updates.
        assertTrue(updates.size <= 2)
    }

    @Test fun parserHandlesSplitMarkersBeforeTruncationAndPassesOrdinaryPrompts() = runBlocking {
        val states = flow {
            emit(CommandEvent.Connecting)
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "x".repeat(200_000) + "\n"))
            "__POCKETDEV_CWD__first:/srv/synthetic\n".forEach {
                emit(CommandEvent.Output(OutputStreamKind.STDOUT, it.toString()))
            }
            // Flood again after the marker: retained output cannot be the protocol source.
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "x".repeat(200_000) + "\n"))
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "Enter reply: "))
        }.commandOutputUpdates(CommandUiState(command = "synthetic"), "first").toList()
        val last = states.last()
        assertEquals("/srv/synthetic", last.workingDirectory)
        assertFalse(last.command.combinedOutput.contains("__POCKETDEV_CWD__"))
        assertEquals("Enter reply:", last.command.inputPrompt?.trim())

        val visible = StringBuilder()
        val parser = WorkingDirectoryOutputParser("first") { visible.append(it) }
        parser.accept("__POCKETDEV_CWD__other:/srv/other\n")
        parser.accept("__POCKETDEV_CWD__first:" + "x".repeat(20_000))
        parser.finish()
        assertNull(parser.workingDirectory)
        assertTrue(visible.contains("__POCKETDEV_CWD__other:"))
        assertTrue(visible.length >= 20_000)
    }

    @Test fun oversizedCodexRecordCannotMasqueradeAsASeparateEventAndNextRecordWorks() {
        var state = CommandUiState(command = "codex exec --json synthetic", running = true)
        state = append(state, "POCKETDEV_JOB_LOG:/tmp/synthetic\n")
        repeat(1024) {
            state = append(state, "x".repeat(8192))
            assertTrue(state.pendingCodexLine.length <= 64 * 1024)
        }
        state = append(state, "{\"type\":\"turn.completed\"}\n")
        assertNull(state.codexAction)
        state = append(state, "{\"type\":\"turn.started\"}\n")
        assertEquals("Working", state.codexAction)
        assertEquals("/tmp/synthetic", state.remoteLogPrefix)
    }

    @Test fun repeatedInputAndSudoGenerationsSurviveOutputBurstsAndStayInTheirTab() {
        var first = CommandUiState(command = "synthetic", running = true)
        val second = CommandUiState(command = "other", running = true)
        first = append(first, "x".repeat(1_000_000) + "\nEnter reply: ")
        assertEquals(1L, first.inputPromptGeneration)
        first = append(first, "\nEnter reply: ")
        assertEquals(2L, first.inputPromptGeneration)
        first = CommandStateReducer.reduce(first, CommandEvent.SudoPasswordRequired)
        repeat(100) { first = append(first, "synthetic output\n", OutputStreamKind.STDERR) }
        assertTrue(first.awaitingSudoPassword)
        first = CommandStateReducer.reduce(first, CommandEvent.SudoPasswordRequired)
        first = CommandStateReducer.reduce(first, CommandEvent.SudoPasswordSubmitted(1))
        assertTrue(first.awaitingSudoPassword)
        first = CommandStateReducer.reduce(first, CommandEvent.SudoPasswordSubmitted(2))
        assertFalse(first.awaitingSudoPassword)
        assertEquals("", second.stdout)
        assertNull(second.inputPrompt)
        assertEquals(0L, second.sudoPromptGeneration)
        first = append(first, "\nEnt")
        first = append(first, "er reply: ")
        assertEquals(3L, first.inputPromptGeneration)
        first = CommandStateReducer.reduce(first, CommandEvent.Completed(130))
        first = CommandStateReducer.reduce(first, CommandEvent.SudoPasswordSubmitted(2))
        assertEquals(130, first.exitCode)
        assertFalse(first.running)
        assertNull(first.inputPrompt)
    }

    @Test fun normalOutputAndCommandNotFoundHintRemainVisible() {
        var state = append(CommandUiState(), "hello\n")
        state = append(state, "warning\n", OutputStreamKind.STDERR)
        assertEquals("hello\nwarning\n", state.combinedOutput)
        assertFalse(state.outputTruncated)
        state = CommandStateReducer.reduce(state, CommandEvent.Completed(127))
        assertTrue(state.combinedOutput.contains("PocketDev hint: command not found"))
    }

    @Test(timeout = 10_000) fun normalOutputThroughBatchedPipelinePreservesStreamsAndCompletion() = runBlocking {
        val result = flow {
            emit(CommandEvent.Connecting)
            emit(CommandEvent.Connected)
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "Grüße 👋\n"))
            emit(CommandEvent.Output(OutputStreamKind.STDERR, "warning\n"))
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "done without newline"))
            emit(CommandEvent.Completed(0))
        }.commandOutputUpdates(CommandUiState(command = "synthetic"), "first").toList().last().command

        assertEquals("Grüße 👋\ndone without newline", result.stdout)
        assertEquals("warning\n", result.stderr)
        assertEquals("Grüße 👋\nwarning\ndone without newline", result.combinedOutput)
        assertFalse(result.outputTruncated)
        assertTrue(result.succeeded)
        assertNull(result.inputPrompt)
        assertFalse(result.awaitingSudoPassword)
    }

    @Test(timeout = 10_000) fun interactiveInputAndSudoRepliesSurviveBatchedPipeline() = runBlocking {
        val stdin = StringWriter()
        val replies = Channel<Unit>(Channel.UNLIMITED)
        var active = true
        val handle = CommandInputHandle(stdin.buffered(), { active }, { check(replies.trySend(Unit).isSuccess) })
        var inputGeneration = 0L
        var sudoGeneration = 0L
        val states = mutableListOf<CommandUiState>()
        flow {
            emit(CommandEvent.Connecting)
            emit(CommandEvent.Connected)
            // Each prompt waits for a real stdin write, so coalescing cannot hide it
            // behind completion as it could in a pre-recorded event list.
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "Ent"))
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "er reply: "))
            replies.receive()
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "\nEnter reply: "))
            replies.receive()
            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "\n"))

            val events = mutableListOf<CommandEvent>()
            val parser = SudoPromptParser { events.add(it) }
            repeat(2) { attempt ->
                parser.accept(if (attempt == 0) "warning\n" else "Sorry, try again.\n")
                SudoPromptParser.MARKER.chunked(3).forEach(parser::accept)
                for (event in events) emit(event)
                events.clear()
                replies.receive()
                emit(CommandEvent.SudoPasswordSubmitted(attempt + 1L))
            }
            parser.accept("sudo done\n")
            parser.finish()
            for (event in events) emit(event)
            emit(CommandEvent.Completed(0))
        }.commandOutputUpdates(CommandUiState(command = "synthetic interactive"), "first").collect { update ->
            val state = update.command
            states.add(state)
            if (state.awaitingSudoPassword && state.sudoPromptGeneration > sudoGeneration) {
                assertTrue(state.running)
                assertEquals(sudoGeneration + 1, state.sudoPromptGeneration)
                sudoGeneration = state.sudoPromptGeneration
                assertTrue(withContext(Dispatchers.IO) { handle.sendLine("synthetic-password-$sudoGeneration") })
            } else if (state.inputPrompt != null && state.inputPromptGeneration > inputGeneration) {
                assertTrue(state.running)
                assertEquals("Enter reply:", state.inputPrompt)
                assertEquals(inputGeneration + 1, state.inputPromptGeneration)
                inputGeneration = state.inputPromptGeneration
                assertTrue(withContext(Dispatchers.IO) { handle.sendLine(if (inputGeneration == 1L) "Grüße 👋" else "") })
            }
        }

        assertEquals(2L, inputGeneration)
        assertEquals(2L, sudoGeneration)
        assertEquals("Grüße 👋\n\nsynthetic-password-1\nsynthetic-password-2\n", stdin.toString())
        val completed = states.last()
        assertTrue(completed.succeeded)
        assertNull(completed.inputPrompt)
        assertFalse(completed.awaitingSudoPassword)
        assertFalse(completed.combinedOutput.contains(SudoPromptParser.MARKER))
        assertEquals("Enter reply: \nEnter reply: \nwarning\nSorry, try again.\nsudo done\n", completed.combinedOutput)
        active = false
        assertFalse(handle.sendLine("late reply"))
        replies.close()
        assertFalse(handle.isActive)
    }

    @Test(timeout = 10_000) fun concurrentBatchedPipelinesPreserveIndependentTabSelection() = runBlocking {
        val project = ProjectConfig("Synthetic", "/srv/synthetic", "test", "build", id = "project")
        var screen = PocketDevState(
            project = project,
            projects = listOf(project),
            sessions = mapOf("first" to ProjectSessionState(), "second" to ProjectSessionState()),
            tabSelection = WorkspaceTabSelection(
                listOf(WorkspaceTab("first", project.id), WorkspaceTab("second", project.id)), "first",
            ),
        )
        val inputReady = CompletableDeferred<Unit>()
        val sudoReady = CompletableDeferred<Unit>()
        val finishFirst = CompletableDeferred<Unit>()
        val finishSecond = CompletableDeferred<Unit>()
        fun apply(tabId: String, update: CommandOutputUpdate) {
            screen = screen.copy(sessions = screen.sessions + (tabId to screen.sessions.getValue(tabId).copy(
                command = update.command, workingDirectory = update.workingDirectory,
            )))
        }
        val first = launch {
            flow {
                emit(CommandEvent.Connecting)
                emit(CommandEvent.Output(OutputStreamKind.STDOUT, "first output\n__POCKETDEV_CWD__first:/srv/first\nEnter reply: "))
                finishFirst.await()
                emit(CommandEvent.Completed(130))
            }.commandOutputUpdates(CommandUiState(command = "first command"), "first").collect {
                apply("first", it)
                if (it.command.inputPrompt != null) inputReady.complete(Unit)
            }
        }
        val second = launch {
            flow {
                emit(CommandEvent.Connecting)
                emit(CommandEvent.Output(OutputStreamKind.STDOUT, "second output\n__POCKETDEV_CWD__second:/srv/second\n"))
                emit(CommandEvent.SudoPasswordRequired)
                finishSecond.await()
                emit(CommandEvent.Completed(0))
            }.commandOutputUpdates(CommandUiState(command = "second command"), "second").collect {
                apply("second", it)
                if (it.command.awaitingSudoPassword) sudoReady.complete(Unit)
            }
        }
        inputReady.await()
        sudoReady.await()
        val firstSession = screen.sessions.getValue("first")
        assertEquals("first output\nEnter reply: ", screen.command.combinedOutput)
        assertEquals("Enter reply:", screen.command.inputPrompt)
        assertFalse(screen.command.awaitingSudoPassword)
        assertEquals("/srv/first", screen.currentWorkingDirectory)
        screen = screen.copy(tabSelection = screen.tabSelection.select("second"))
        assertEquals("second command", screen.command.command)
        assertEquals("second output\n", screen.command.combinedOutput)
        assertNull(screen.command.inputPrompt)
        assertTrue(screen.command.awaitingSudoPassword)
        assertEquals("/srv/second", screen.currentWorkingDirectory)
        finishSecond.complete(Unit)
        second.join()
        assertTrue(screen.command.succeeded)
        assertEquals(firstSession, screen.sessions.getValue("first"))
        screen = screen.copy(tabSelection = screen.tabSelection.select("first"))
        assertTrue(screen.command.running)
        assertEquals("first command", screen.command.command)
        assertEquals("Enter reply:", screen.command.inputPrompt)
        finishFirst.complete(Unit)
        first.join()
        assertEquals(130, screen.command.exitCode)
        assertFalse(screen.command.running)
        assertTrue(screen.sessions.getValue("second").command.succeeded)
        assertEquals("second output\n", screen.sessions.getValue("second").command.combinedOutput)
    }

    @Test fun savedOutputRecreationKeepsTailAndExplicitTruncationAcrossManyTabs() {
        val snapshots = (1..14).map { tab ->
            append(CommandUiState(command = "tab $tab"), "x".repeat(1_000_000) + "tab $tab").compactOutput()
        }
        assertTrue(snapshots.sumOf { it.stdout.length + it.stderr.length + it.outputTail!!.length } < 300_000)
        snapshots.forEachIndexed { index, saved ->
            // These are the output fields actually written to SavedStateHandle and read on recreation.
            val recreated = CommandUiState(
                stdout = saved.stdout, stderr = saved.stderr,
                outputTail = saved.outputTail, outputTruncated = saved.outputTruncated,
            ).compactOutput()
            assertEquals(saved.combinedOutput, recreated.combinedOutput)
            assertTrue(recreated.combinedOutput.endsWith("tab ${index + 1}"))
            assertTrue(recreated.outputTruncated)
        }
        val legacyLines = CommandUiState(stdout = "\n".repeat(20_000)).compactOutput()
        assertTrue(legacyLines.outputTail!!.length <= 200)
        assertTrue(legacyLines.outputTruncated)
        val legacy = CommandUiState(stdout = "x".repeat(200_000), stderr = "legacy error").compactOutput()
        assertTrue(legacy.outputTruncated)
        assertTrue(legacy.combinedOutput.endsWith("legacy error"))
    }

    @Test fun ingestionRunsOffCollectorThreadWhileInputStopAndOtherTabCanProgress() = runBlocking {
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "synthetic-ui") }
            .asCoroutineDispatcher().use { ui ->
                val uiThread = withContext(ui) { Thread.currentThread() }
                withContext(ui) {
                    withTimeout(10_000) {
                        val ready = CompletableDeferred<Unit>()
                        val input = CompletableDeferred<Unit>()
                        val stop = CompletableDeferred<Unit>()
                        val firstPublished = CompletableDeferred<Unit>()
                        val tabs = mutableMapOf<String, CommandUiState>()
                        val command = launch {
                            flow {
                                assertNotSame(uiThread, Thread.currentThread())
                                emit(CommandEvent.Connecting)
                                repeat(256) { emit(CommandEvent.Output(OutputStreamKind.STDOUT, "x".repeat(8192))) }
                                emit(CommandEvent.Output(OutputStreamKind.STDOUT, "\nEnter reply: "))
                                ready.complete(Unit)
                                input.await()
                                while (!stop.isCompleted) {
                                    emit(CommandEvent.Output(OutputStreamKind.STDERR, "tick\n"))
                                    delay(1)
                                }
                                emit(CommandEvent.Completed(130))
                            }.commandOutputUpdates(CommandUiState(command = "synthetic"), "first").collect {
                                assertSame(uiThread, Thread.currentThread())
                                tabs["first"] = it.command
                                firstPublished.complete(Unit)
                            }
                        }
                        ready.await()
                        firstPublished.await()
                        flow {
                            emit(CommandEvent.Connecting)
                            emit(CommandEvent.Output(OutputStreamKind.STDOUT, "other tab\n"))
                            emit(CommandEvent.Completed(0))
                        }.commandOutputUpdates(CommandUiState(command = "other"), "second").collect {
                            tabs["second"] = it.command
                        }
                        val selectedTab = "second"
                        assertEquals("other tab\n", tabs.getValue(selectedTab).combinedOutput)
                        assertTrue(tabs.getValue("first").running)
                        assertEquals(0, tabs.getValue("second").exitCode)
                        input.complete(Unit)
                        stop.complete(Unit)
                        command.join()
                        assertEquals(130, tabs.getValue("first").exitCode)
                        assertFalse(tabs.getValue("first").running)
                        assertEquals("other tab\n", tabs.getValue("second").combinedOutput)
                    }
                }
            }
    }
}
