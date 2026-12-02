package de.fgna.pocketdev.ssh

import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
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
