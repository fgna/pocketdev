package de.fgna.pocketdev.project

import de.fgna.pocketdev.data.ProjectConfigCodec
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RepositorySettingsTest {
    private val config = ForgejoConfig("https://forge.lan:3443/git", 2222)
    private val settings = RepositorySettings(config, GitProvider.Forgejo)
    private val forge = settings.endpoint(GitProvider.Forgejo)
    private val project = ProjectConfig("App", "/app", "test", "build", "me/app", "id")

    @Test fun oldProjectsStayOnGitHubAndMissingForgejoFailsClosed() {
        val old = ProjectConfigCodec.encode(listOf(project)).split('|').take(11).joinToString("|")
        assertEquals(project, ProjectConfigCodec.decode(old).single())
        val mixed = listOf(project, project.copy(id = "2", provider = GitProvider.Forgejo))
        assertEquals(mixed, ProjectConfigCodec.decode(ProjectConfigCodec.encode(mixed)))
        assertEquals(GitProvider.GitHub, RepositorySettings().defaultProvider)
        assertThrows(IllegalArgumentException::class.java) { RepositorySettings(null, GitProvider.Forgejo) }
        assertThrows(IllegalArgumentException::class.java) { ProjectProvisioning.createCommand(mixed.last()) }
        assertTrue(ProjectProvisioning.createCommand(mixed.last(), settings).contains("ssh://git@forge.lan:2222/me/app.git"))
        assertTrue(ProjectProvisioning.createCommand(project, settings).contains("git@github.com:me/app.git"))
    }

    @Test fun explicitHttpOnlyAndNoCredentialsOrCrossOriginImports() {
        listOf("http://forge", "https://u:pass@forge", "https://forge/a/../b", "https://forge?q",
            "ssh://forge", "https://forge:0", "https://forge/#bad", "https://GITHUB.COM").forEach {
            assertThrows(IllegalArgumentException::class.java) { ForgejoConfig(it) }
        }
        assertEquals("http://forge/me/app", RepositoryEndpoint(ForgejoConfig("http://forge", allowHttp = true)).web("me/app"))
        assertThrows(IllegalArgumentException::class.java) { ForgejoConfig("https://forge", certificate = "bad") }
        assertEquals("me/app", forge.parse("https://forge.lan:3443/git/me/app.git"))
        listOf("https://github.com/me/app", "http://forge.lan:3443/git/me/app", "https://forge.lan:3443/git/../app").forEach {
            assertThrows(IllegalArgumentException::class.java) { forge.parse(it) }
        }
    }

    @Test fun routesDraftToSelectedInstanceEvenWhenDefaultDiffers() {
        assertEquals("https://forge.lan:3443/git/me/app/issues/new", forge.issueUrl("me/app"))
        assertEquals("https://github.com/me/app/issues/new", settings.endpoint(project.provider).issueUrl("me/app"))
        assertThrows(IllegalArgumentException::class.java) { forge.issueUrl("me/app?token=abc") }
    }

    @Test fun verifiesActualGitCheckoutAndRejectsOtherPortsAndHosts() {
        val home = Files.createTempDirectory("import").toFile()
        fun run(vararg args: String): Int {
            val process = ProcessBuilder(*args).directory(home).apply {
                environment()["HOME"] = home.absolutePath
            }.start()
            return process.waitFor()
        }
        try {
            // Exercise the real clone path without a network or developer credentials.
            assertEquals(0, run("git", "init", "--bare", "source"))
            val local = home.resolve("source").toPath().toUri().toASCIIString()
            assertEquals(0, run("git", "config", "--global", "url.$local.insteadOf", forge.cloneUrl("me/app")))
            assertEquals(0, run("sh", "-c", QuickImport.command(forge, "me/app")))
            assertTrue(home.resolve("Projects/app/.git").isDirectory)
            assertEquals(0, run("git", "config", "--global", "--unset", "url.$local.insteadOf"))
            val command = QuickImport.command(forge, "me/app")
            assertEquals(0, run("sh", "-c", command))
            for (origin in listOf("git@github.com:me/app.git", "ssh://git@forge.lan:22/me/app.git", "https://forge.lan:3443/git/other/app")) {
                assertEquals(0, run("git", "-C", "Projects/app", "remote", "set-url", "origin", origin))
                assertEquals(20, run("sh", "-c", command))
            }
        } finally {
            home.deleteRecursively()
        }
    }
}
