package de.fgna.pocketdev.project

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ProjectReadinessTest {
    private fun fixture(test: (File, File, ProjectConfig, () -> ProjectReadiness) -> Unit) {
        val home = Files.createTempDirectory("readiness").toFile()
        val bin = home.resolve("bin").apply { mkdir() }
        val checkout = home.resolve("app's checkout")
        val source = home.resolve("source")
        fun run(vararg args: String): String {
            val process = ProcessBuilder(*args).apply {
                environment()["HOME"] = home.path
                environment()["GIT_CONFIG_GLOBAL"] = home.resolve(".gitconfig").path
                environment()["GIT_CONFIG_NOSYSTEM"] = "1"
            }.redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
            return output
        }
        try {
            val git = run("which", "git").trim()
            Files.createSymbolicLink(bin.resolve("git").toPath(), File(git).toPath())
            run(git, "init", "--bare", source.path)
            run(git, "clone", source.path, checkout.path)
            run(git, "-C", checkout.path, "remote", "set-url", "origin", "git@github.com:example/app.git")
            run(git, "config", "--global", "url.${source.toPath().toUri().toASCIIString()}.insteadOf", "git@github.com:example/app.git")
            val project = ProjectConfig("app", checkout.path, "", "", "example/app")
            val probe = {
                val process = ProcessBuilder("/bin/sh", "-c", ProjectReadiness.command(project)).apply {
                    environment()["HOME"] = home.path
                    environment()["PATH"] = bin.path
                    environment()["GIT_CONFIG_GLOBAL"] = home.resolve(".gitconfig").path
                    environment()["GIT_CONFIG_NOSYSTEM"] = "1"
                }.redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().readText()
                assertEquals(output, 0, process.waitFor())
                assertFalse(output.contains("do not display account or token details"))
                ProjectReadiness.parse(output)
            }
            test(home, bin, project, probe)
            assertFalse(home.resolve(".cache/pocketdev").exists())
            assertFalse(home.resolve("unexpected-login").exists())
        } finally {
            home.deleteRecursively()
        }
    }

    private fun gh(home: File, bin: File, status: Int) {
        bin.resolve("gh").apply {
            writeText("""
                #!/bin/sh
                if [ "${'$'}*" != 'auth status --hostname github.com' ]; then
                  : > '${home.path}/unexpected-login'; exit 99
                fi
                printf 'do not display account or token details\n'
                exit $status
            """.trimIndent())
            setExecutable(true)
        }
    }

    @Test fun githubReadyUsesTheActualCheckoutAndReadOnlyAccess() = fixture { home, bin, project, probe ->
        gh(home, bin, 0)
        fun checkoutFiles() = File(project.remotePath).walkTopDown().filter(File::isFile)
            .associate { it.relativeTo(File(project.remotePath)).path to it.readBytes().toList() }
        val before = checkoutFiles()
        assertEquals(ProjectReadiness(Capability.READY, Capability.READY, Capability.READY), probe())
        assertEquals(before, checkoutFiles())
    }

    @Test fun missingGhDoesNotBlockGitAccess() = fixture { _, _, _, probe ->
        assertEquals(ProjectReadiness(Capability.READY, Capability.READY, Capability.MISSING), probe())
    }

    @Test fun unauthenticatedGhIsSeparateFromGitAccess() = fixture { home, bin, _, probe ->
        gh(home, bin, 1)
        assertEquals(ProjectReadiness(Capability.READY, Capability.READY, Capability.UNAUTHENTICATED), probe())
    }

    @Test fun unavailableGhIsNotMistakenForMissingAuthentication() = fixture { home, bin, _, probe ->
        gh(home, bin, 2)
        assertEquals(Capability.UNAVAILABLE, probe().githubCli)
    }

    @Test fun missingGitIsIdentified() = fixture { home, bin, _, probe ->
        gh(home, bin, 0)
        bin.resolve("git").delete()
        assertEquals(ProjectReadiness(Capability.NO_GIT, Capability.UNAVAILABLE, Capability.READY), probe())
    }

    @Test fun missingCheckoutAndInaccessibleRepositoryAreReported() = fixture { home, _, project, probe ->
        home.resolve("source").deleteRecursively()
        assertEquals(Capability.UNAVAILABLE, probe().gitAccess)
        File(project.remotePath).deleteRecursively()
        val result = probe()
        assertEquals(Capability.MISSING, result.checkout)
        assertEquals(Capability.UNAVAILABLE, result.gitAccess)
    }

    @Test fun mismatchedCheckoutIsNotReportedReady() = fixture { _, _, project, probe ->
        val process = ProcessBuilder("git", "-C", project.remotePath, "remote", "set-url", "origin", "git@github.com:other/app.git").start()
        assertEquals(0, process.waitFor())
        assertEquals(Capability.WRONG_REPOSITORY, probe().checkout)
        assertEquals(Capability.UNAVAILABLE, probe().gitAccess)
    }

    @Test fun incompleteProbeNeverClaimsReadiness() {
        assertEquals(ProjectReadiness(), ProjectReadiness.parse(""))
        assertEquals(Capability.UNAVAILABLE, ProjectReadiness.parse("POCKETDEV_READY_GH:unknown\n").githubCli)
    }
}
