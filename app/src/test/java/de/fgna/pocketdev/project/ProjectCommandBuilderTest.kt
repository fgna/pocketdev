package de.fgna.pocketdev.project

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectCommandBuilderTest {
    private val project = ProjectConfig(
        name = "Notes",
        remotePath = "/home/dev/Projects/my task's OS",
        testCommand = "./gradlew test",
        buildCommand = "./gradlew assembleDebug",
    )

    @Test
    fun projectActionsReturnTheConfiguredCommandWithoutHardCodingCwd() {
        assertEquals("git status --short --branch", ProjectCommandBuilder.command(project, ProjectAction.GIT_STATUS))
        assertEquals("./gradlew test", ProjectCommandBuilder.command(project, ProjectAction.TEST))
        assertEquals("./gradlew assembleDebug", ProjectCommandBuilder.command(project, ProjectAction.BUILD))
    }

    @Test
    fun arbitraryCommandRunsInsideSafelyQuotedDirectory() {
        assertEquals(
            "cd '/home/dev/Projects/my task'\"'\"'s OS' && pwd",
            ProjectCommandBuilder.inProject(project, "pwd"),
        )
        assertEquals(
            "cd '/tmp/a b' && pwd",
            ProjectCommandBuilder.inDirectory("/tmp/a b", "pwd"),
        )
    }

    @Test
    fun trackedCommandReportsFinalPwdWithoutChangingExitCode() {
        val command = ProjectCommandBuilder.trackedInDirectory("/home/dev/Projects/notes", "cd android", "project-1")
        assertTrue(command.contains("cd '/home/dev/Projects/notes'"))
        assertTrue(command.contains("__POCKETDEV_CWD__project-1:"))
        assertTrue(command.contains("rc=\$?"))
        assertTrue(command.contains("\$PWD"))
        assertTrue(command.contains("exit \"\$rc\""))
    }

    @Test
    fun noninteractiveActionsKeepTheirDirectoryAndFailStrictlyWhenItIsMissing() {
        val root = Files.createTempDirectory("project-actions").toFile()
        try {
            val directory = File(root, "valid project").apply { mkdirs() }
            val init = ProcessBuilder("git", "init", "-q", directory.path).start()
            assertEquals(0, init.waitFor())
            val configured = project.copy(remotePath = directory.path, testCommand = "pwd; exit 23", buildCommand = "pwd")
            for (action in ProjectAction.entries) {
                val command = ProjectCommandBuilder.command(configured, action)
                fun execute(path: String): Pair<Int, String> {
                    val process = ProcessBuilder("bash", "-c", ProjectCommandBuilder.trackedInDirectory(path, command, "action"))
                        .directory(root).redirectErrorStream(true).start()
                    val output = process.inputStream.bufferedReader().readText()
                    return process.waitFor() to output
                }
                val (exit, output) = execute(directory.path)
                assertEquals(action.name, if (action == ProjectAction.TEST) 23 else 0, exit)
                assertEquals(action.name, directory.path, ProjectCommandBuilder.extractWorkingDirectory(output, "action"))
                val (missingExit, missingOutput) = execute(File(root, "missing").path)
                assertTrue(action.name, missingExit != 0)
                assertFalse(missingOutput, ProjectCommandBuilder.CWD_MARKER_PREFIX in missingOutput)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun trackedOutputExtractsAndRemovesWorkingDirectoryMarker() {
        val stdout = "hello\n__POCKETDEV_CWD__project-1:/home/dev/Projects/notes/android\n"
        assertEquals(
            "/home/dev/Projects/notes/android",
            ProjectCommandBuilder.extractWorkingDirectory(stdout, "project-1"),
        )
        assertEquals("hello", ProjectCommandBuilder.stripWorkingDirectoryMarker(stdout, "project-1"))
    }

    @Test
    fun blankActionCommandIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ProjectCommandBuilder.command(project.copy(testCommand = "   "), ProjectAction.TEST)
        }
    }

    @Test
    fun relativeWorkingDirectoryIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ProjectCommandBuilder.inDirectory("Projects/notes", "pwd")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProjectCommandBuilder.trackedInDirectory("Projects/notes", "pwd", "project-1")
        }
    }
}
