package de.fgna.pocketdev

import android.Manifest
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.ApkRecoveryStore
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.SshRelay
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.workflow.ApkStage
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** New ViewModels share only disk preferences; the disposable OpenSSH job outlives the old scope. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ApkRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun await(what: String, details: () -> Any? = { null }, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 60_000_000_000
        while (!condition()) {
            assertTrue("timed out: $what: ${details()}", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    private fun git(directory: File, vararg args: String) {
        val process = ProcessBuilder("git", "-C", directory.path, "-c", "user.name=t", "-c", "user.email=t@example.org", *args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
    }

    private fun exercise(stage: ApkStage, completeWhileAway: Boolean, moved: Boolean = false, expired: Boolean = false) = LocalSshd().use { sshd -> SshRelay(sshd.profile.port).use scenario@ { relay ->
        val profile = sshd.profile.copy(port = relay.port)
        val origin = File(sshd.home, "origin.git").apply { mkdirs() }
        git(origin, "init", "--bare", "-b", "main")
        git(sshd.home, "clone", origin.path, "app")
        val project = File(sshd.home, "app")
        File(project, ".gitignore").writeText("build/\n")
        File(project, "app").mkdirs()
        File(project, "app/build.gradle").writeText("")
        val wait = "echo waiting; until [ -e \"\$HOME/go\" ]; do sleep 0.1; done; echo recovered-output"
        File(project, "test.sh").writeText("echo test >> \"\$HOME/runs\"; ${if (stage == ApkStage.TEST) wait else "echo tests"}\n")
        File(project, "build.sh").writeText("echo build >> \"\$HOME/runs\"; ${if (stage == ApkStage.BUILD) wait else "echo build"}; mkdir -p app/build/outputs/apk/debug; echo apk > app/build/outputs/apk/debug/app-debug.apk\n")
        git(project, "add", "-A")
        git(project, "commit", "-m", "app")
        git(project, "push", "-u", "origin", "main")
        File(sshd.home, ".gitconfig").writeText("[safe]\n\tdirectory = *\n")
        val config = ProjectConfig("app", project.path, "sh test.sh", "sh build.sh", id = "app")
        SshProfileRepository(app).save(profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(config)
        val old = PocketDevViewModel(app, SavedStateHandle())
        old.selectProject(config.id)
        old.getApk()
        assertNotNull(old.state.value.workflow)
        await("stage output: ${old.state.value.workflow}") { "waiting" in old.state.value.command.stdout }
        val saved = ApkRecoveryStore(app).load().getValue(config.id)
        assertEquals(stage, saved.checkpoint!!.stage)
        old.viewModelScope.cancel()
        relay.cut()
        await("old collector ended") { !old.state.value.command.running }
        if (completeWhileAway) {
            File(sshd.home, "go").writeText("")
            await("server completion") { File(sshd.home, ".cache/pocketdev/jobs/${saved.checkpoint.jobId}/exit").exists() }
        }
        if (expired) File(sshd.home, ".cache/pocketdev/jobs/${saved.checkpoint.jobId}").deleteRecursively()
        /** The app after a restart. Every other route to running a command is blocked until recovery is resolved. */
        fun restarted() = PocketDevViewModel(app, SavedStateHandle()).also { fresh ->
            fresh.selectProject(config.id)
            assertEquals(saved, fresh.state.value.apkRecoveries[config.id]?.copy(problem = null))
            fresh.setCommand("touch \"\$HOME/duplicate\"")
            fresh.runCommand()
            fresh.runTests()
            assertFalse(File(sshd.home, "duplicate").exists())
            assertEquals(saved, fresh.state.value.apkRecoveries[config.id]?.copy(problem = null))
        }
        if (moved) {
            fun refused() = restarted().let { fresh ->
                try {
                    assertTrue(fresh.state.value.apkRecoveries.getValue(config.id).message.contains("unavailable"))
                    assertEquals("Dismiss recovery", fresh.state.value.apkRecoveries.getValue(config.id).action)
                    fresh.getApk() // Explicit dismissal never starts a replacement.
                    assertFalse(File(sshd.home, "duplicate").exists())
                    assertFalse(fresh.state.value.command.running)
                    // The first tap reports unavailable; the second explicitly dismisses it.
                    assertNull(fresh.state.value.apkRecoveries[config.id])
                } finally {
                    fresh.viewModelScope.cancel()
                }
            }
            ProjectConfigRepository(app).upsert(config.copy(remotePath = File(sshd.home, "other-app").path))
            refused()
            ProjectConfigRepository(app).upsert(config)
            ApkRecoveryStore(app).save(config.id, saved)
            SshProfileRepository(app).save(profile.copy(username = "other"), sshd.clientKey)
            refused()
            assertEquals(listOf("test", "build"), File(sshd.home, "runs").readLines())
            return@scenario
        }
        val fresh = restarted()
        try {
            fresh.getApk()
            fresh.getApk() // A rapid second tap must not start another collector or job.
            if (expired) {
                await("unavailable job") { fresh.state.value.workflow?.running == false && !fresh.state.value.command.running }
                assertTrue(fresh.state.value.workflow.toString(), fresh.state.value.workflow!!.stages.any { "unavailable or expired" in it.note })
                assertNull(fresh.state.value.artifact.localPath)
                assertTrue(ApkRecoveryStore(app).load().isEmpty())
                assertEquals(listOf("test", "build"), File(sshd.home, "runs").readLines())
                return@scenario
            }
            if (!completeWhileAway) {
                await("replayed output", { "${fresh.state.value.workflow} ${fresh.state.value.command} ${fresh.state.value.apkRecoveries}" }) { "waiting" in fresh.state.value.command.stdout }
                assertFalse(fresh.state.value.workflow!!.ready)
                File(sshd.home, "go").writeText("")
            }
            await("recovered APK", { "${fresh.state.value.workflow} ${fresh.state.value.command} ${fresh.state.value.artifact} ${fresh.state.value.apkRecoveries}" }) { fresh.state.value.workflow?.running == false && !fresh.state.value.command.running }
            assertTrue("${fresh.state.value.workflow} ${fresh.state.value.artifact}", fresh.state.value.workflow!!.ready)
            assertTrue(fresh.state.value.workflow!!.recovered)
            assertEquals("apk\n", File(fresh.state.value.artifact.localPath!!).readText())
            assertNotNull(fresh.state.value.artifact.sha256)
            assertTrue(ApkRecoveryStore(app).load().isEmpty())
            assertEquals(listOf("test", "build"), File(sshd.home, "runs").readLines())
            fresh.getApk()
            await("cached APK") { fresh.state.value.workflow?.ready == true && !fresh.state.value.command.running }
            assertEquals(listOf("test", "build"), File(sshd.home, "runs").readLines())
        } finally {
            fresh.viewModelScope.cancel()
            File(sshd.home, "go").writeText("")
        }
    } }

    @Test fun reconnectsToRunningTestsAfterProcessRecreation() = exercise(ApkStage.TEST, false)
    @Test fun recoversBuildCompletedWhileTheProcessWasAbsent() = exercise(ApkStage.BUILD, true)
    @Test fun expiredServerMetadataCannotStartAReplacement() = exercise(ApkStage.BUILD, true, expired = true)
    @Test fun aMovedProjectOrAnotherAccountCannotAttachOrLaunchAReplacement() = exercise(ApkStage.BUILD, true, moved = true)
}
