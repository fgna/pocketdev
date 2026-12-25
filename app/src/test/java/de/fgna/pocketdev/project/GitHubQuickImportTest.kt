package de.fgna.pocketdev.project

import org.junit.Assert.assertEquals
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
}
