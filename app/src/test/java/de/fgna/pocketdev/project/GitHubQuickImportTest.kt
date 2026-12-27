package de.fgna.pocketdev.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubQuickImportTest {
    @Test fun parsesRepositoryAndUrl() {
        assertEquals("example/app", GitHubQuickImport.parse("example/app"))
        assertEquals("example/app", GitHubQuickImport.parse(" https://github.com/example/app.git "))
        assertEquals("example/app", GitHubQuickImport.parse("https://github.com/example/app/"))
    }

    @Test fun rejectsDangerousOrMalformedRepositoryNames() {
        listOf("../app", "example/../app", "example/app;rm -rf /", "github.com/example/app",
            "https://evil.example/example/app", "example/app/extra", "example/..", "example/.").forEach {
            assertThrows(IllegalArgumentException::class.java) { GitHubQuickImport.parse(it) }
        }
    }

    @Test fun commandVerifiesExistingCheckoutAndNeverOverwrites() {
        val command = GitHubQuickImport.command("example/app")
        assertTrue(command.contains("target=\"\$HOME/Projects/app\""))
        assertTrue(command.contains("git -C \"\$target\" remote get-url origin"))
        assertTrue(command.contains("POCKETDEV_IMPORT_CONFLICT"))
        assertTrue(command.contains("git clone 'git@github.com:example/app.git' \"\$target\""))
        assertTrue(!command.contains("git reset") && !command.contains("rm -rf"))
    }

    @Test fun aFailedCloneNamesItsCause() {
        fun problem(errors: String, output: String = "", provider: GitProvider = GitProvider.GitHub) =
            QuickImport.problem(provider, "me/weather-iland", output, "Cloning into '/home/me/Projects/x'...\n$errors\nfatal: Could not read from remote repository.\n")
        fun known(vararg names: String) = names.joinToString("\n") { "POCKETDEV_IMPORT_REPOSITORY:$it" }
        val missing = "ERROR: Repository not found."
        problem(missing, known("me/cookbook", "me/weather-land", "me/weather-island")).let {
            assertEquals(setOf("me/weather-land", "me/weather-island"), it.suggestions.toSet())
            assertFalse(it.showKey)
        }
        problem(missing).let { assertTrue(it.suggestions.isEmpty() && it.showKey && !it.retry) }
        assertTrue(problem(missing, known("me/Weather-Iland")).let { "exists" in it.message && it.showKey })
        listOf("git@github.com: Permission denied (publickey).", "Host key verification failed.").forEach {
            assertTrue(problem(it).run { showKey && retry })
            assertFalse(problem(it, provider = GitProvider.Forgejo).showKey)
        }
        assertTrue("timed out" in problem("ssh: connect to host github.com port 22: Connection timed out").message)
        // Not the key, although Git says the same words.
        problem("fatal: could not create work tree dir '/home/me/Projects/x': Permission denied").let {
            assertTrue("could not create work tree" in it.message)
            assertFalse(it.showKey)
        }
    }
}
