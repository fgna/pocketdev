package de.fgna.pocketdev.ssh

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PtyTerminalSessionTest {
    @Test fun startupAlwaysSelectsHomeForBothShellChoices() {
        val script = PtyTerminalSession.startupCommand()
        assertTrue(script.startsWith("cd || "))
        assertTrue(script.contains("home directory unavailable"))
        assertTrue(script.contains("exit 1"))
        assertTrue(script.endsWith("\n"))
        assertTrue(PtyTerminalSession.startupCommand(fish = true).startsWith("cd && exec fish -l -C "))
    }

    @Test fun startupUsesRemoteHomeInsteadOfTheInheritedDirectory() {
        val root = Files.createTempDirectory("terminal-startup").toFile()
        try {
            val home = File(root, "user's home").apply { mkdirs() }
            val inherited = File(root, "project").apply { mkdirs() }
            for (shell in listOf("bash", "sh")) {
                val process = ProcessBuilder(shell, "-c", PtyTerminalSession.startupCommand() + "pwd")
                    .directory(inherited).redirectErrorStream(true).apply { environment()["HOME"] = home.path }.start()
                val output = process.inputStream.bufferedReader().readText()
                assertEquals(output, 0, process.waitFor())
                assertEquals(shell, home.path, output.substringAfterLast('\u0007').trim())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun unavailableHomeStopsStartupInsteadOfRunningInAnUnrelatedDirectory() {
        val root = Files.createTempDirectory("terminal-startup").toFile()
        try {
            val process = ProcessBuilder("bash", "-c", PtyTerminalSession.startupCommand() + "echo should-not-run")
                .directory(root).redirectErrorStream(true).apply { environment()["HOME"] = File(root, "missing").path }.start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(output, process.waitFor() != 0)
            assertTrue(output, "home directory unavailable" in output)
            assertFalse(output, "should-not-run" in output)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun startupEchoContainsNoLiveProtocolMarkers() {
        for (fish in listOf(false, true)) {
            val script = PtyTerminalSession.startupCommand(fish)
            assertFalse(script, '\u001b' in script || '\u0007' in script)
            assertFalse("one line", '\n' in script.trimEnd('\n'))
        }
    }
}
