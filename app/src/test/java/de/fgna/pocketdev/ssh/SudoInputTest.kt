package de.fgna.pocketdev.ssh

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class SudoInputTest {
    @Test fun sudoInputBelongsToOneExecutionAndPromptAndNeverEntersOutput() = LocalSshd().use { sshd ->
        runBlocking {
            withTimeout(30_000) {
                val executor = SshjCommandExecutor()
                val events = CopyOnWriteArrayList<CommandEvent>()
                val command = """
                    printf '%s' '${SudoPromptParser.MARKER}' >&2
                    IFS= read -r password
                    [ "@password" = 'synthetic wrong' ] || exit 1
                    printf '\nSorry, try again.\n%s' '${SudoPromptParser.MARKER}' >&2
                    IFS= read -r password
                    [ "@password" = 'synthetic secret' ] || exit 2
                    echo authenticated
                """.trimIndent().replace('@', '$')
                fun start(id: String) = launch(Dispatchers.IO) {
                    executor.execute(sshd.profile, sshd.clientKey, command, commandId = id).collect(events::add)
                }
                suspend fun prompts(count: Int) {
                    while (events.count { it == CommandEvent.SudoPasswordRequired } < count) delay(10)
                }
                val first = start("workspace")
                try {
                    prompts(1)
                    val oldPrompt = SshjCommandExecutor.captureInputFor("workspace", 1)!!
                    assertTrue(withContext(Dispatchers.IO) { oldPrompt.sendLine("synthetic wrong") })
                    prompts(2)
                    assertFalse(oldPrompt.isActive)
                    assertFalse(withContext(Dispatchers.IO) { oldPrompt.sendLine("late secret") })
                    assertFalse(SshjCommandExecutor.captureInputFor("workspace", 1)!!.isActive)
                    val retry = SshjCommandExecutor.captureInputFor("workspace", 2)!!
                    assertTrue(withContext(Dispatchers.IO) { retry.sendLine("synthetic secret") })
                    first.join()
                    assertEquals(CommandEvent.Completed(0), events.last())
                    assertFalse(retry.isActive)
                    val output = events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text }
                    assertTrue(output.contains("authenticated"))
                    for (secret in listOf("synthetic wrong", "synthetic secret", "late secret")) assertFalse(output.contains(secret))

                    events.clear()
                    val replacement = start("workspace")
                    prompts(1)
                    val current = SshjCommandExecutor.captureInputFor("workspace", 1)!!
                    assertTrue(current.isActive)
                    assertFalse(withContext(Dispatchers.IO) { oldPrompt.sendLine("late secret") })
                    assertFalse(withContext(Dispatchers.IO) { retry.sendLine("late secret") })
                    assertTrue(withContext(Dispatchers.IO) { executor.cancel("workspace") })
                    replacement.join()
                    assertEquals(130, (events.last() as CommandEvent.Completed).exitCode)
                    assertFalse(current.isActive)
                    assertFalse(withContext(Dispatchers.IO) { current.sendLine("late secret") })
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { executor.cancel("workspace") }
                }
            }
        }
    }

    @Test fun redirectedSudoPromptStillRequestsProtectedInputAndKeepsStdoutLabel() = LocalSshd().use { sshd ->
        runBlocking {
            val executor = SshjCommandExecutor()
            val events = mutableListOf<CommandEvent>()
            try {
                withTimeout(15_000) {
                    executor.execute(sshd.profile, sshd.clientKey, """
                        exec 2>&1
                        printf 'before\n'
                        printf '%s' '${SudoPromptParser.MARKER}' >&2
                        IFS= read -r password
                        [ "@password" = 'synthetic secret' ] || exit 1
                        printf 'authenticated\n'
                    """.trimIndent().replace('@', '$'), commandId = "redirected").collect { event ->
                        events += event
                        if (event == CommandEvent.SudoPasswordRequired) {
                            val target = SshjCommandExecutor.captureInputFor("redirected", 1)!!
                            assertTrue(withContext(Dispatchers.IO) { target.sendLine("synthetic secret") })
                        }
                    }
                }
                assertEquals(CommandEvent.Completed(0), events.last())
                assertEquals(1, events.count { it == CommandEvent.SudoPasswordRequired })
                val output = events.filterIsInstance<CommandEvent.Output>()
                assertTrue(output.all { it.stream == OutputStreamKind.STDOUT })
                assertEquals("before\nauthenticated\n", output.joinToString("") { it.text })
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { executor.cancel("redirected") }
            }
        }
    }
}
