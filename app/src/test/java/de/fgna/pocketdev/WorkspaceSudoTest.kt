package de.fgna.pocketdev

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.ViewModelProvider
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.diagnostics.DiagnosticDraftBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** #415: real Workspace, SSH, sudo marker parsing and protected stdin, with synthetic credentials only. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
// Keep Robolectric's default width: https://github.com/robolectric/robolectric/issues/8460
@Config(sdk = [35], qualifiers = "h780dp-xhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class WorkspaceSudoTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private var vm: PocketDevViewModel? = null

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        forgetEarlierApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun click(text: String) {
        compose.mainClock.advanceTimeBy(32)
        compose.onNode(hasText(text) and hasClickAction()).performClick()
        compose.mainClock.advanceTimeBy(32)
    }
    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun waitFor(text: String) {
        try {
            compose.waitUntil(90_000) {
                compose.mainClock.advanceTimeBy(32)
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
                compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: Exception) {
            val windows = android.view.inspector.WindowInspector.getGlobalWindowViews().joinToString { view ->
                "${view.javaClass.simpleName} ${view.width}x${view.height} layout=${view.isLayoutRequested} focus=${view.hasWindowFocus()}"
            }
            throw AssertionError("Waiting for $text; command: ${vm?.state?.value?.command}; windows: $windows", error)
        }
    }

    private fun launch() = ActivityScenario.launch(InteractiveMainActivity::class.java).also { scenario ->
        scenario.onActivity { vm = ViewModelProvider(it)[PocketDevViewModel::class.java] }
    }

    private fun run(command: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(command)
        click("Run")
    }

    private fun sudo(sshd: LocalSshd): String {
        val bin = File(sshd.home, "bin").apply { mkdirs() }
        File(bin, "sudo").apply {
            writeText("""
                #!/bin/sh
                if [ "@1" = -S ]; then
                  [ "@{SUDO_NO_PASSWORD:-}" != 1 ] || exit 0
                  while :; do
                    printf '%s' "@{SUDO_PROMPT:-@3}" >&2
                    IFS= read -r password || exit 1
                    [ "@password" != 'synthetic secret' ] || exit 0
                    printf 'Sorry, try again.\n' >&2
                  done
                fi
                [ "@1" = -n ] || exit 2
                shift
                exec "__ARGS__"
            """.trimIndent().replace("@", "$").replace("__ARGS__", "$@"))
            setExecutable(true, false)
        }
        return "PATH='${bin.path}':\"\$PATH\"; sudo printf authenticated"
    }

    @Test fun workspaceAutomaticallyOpensMaskedSudoPromptAndSubmitsRetries() = LocalSshd().use { sshd ->
        // Fail after sudo succeeds so the real output can be checked in a diagnostic draft.
        val command = sudo(sshd) + " 2>&1; false"
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        launch().use {
            waitFor("Terminal")
            run(command)
            waitFor("Input · sudo password")
            field("Password").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            field("Password").performTextInput("synthetic wrong")
            click("Continue")
            waitFor("Sorry, try again.")
            field("Password").assertTextEquals("Password", "")
            field("Password").performTextInput("synthetic secret")
            click("Continue")
            waitFor("authenticated")
            waitFor("Failed · exit 1")
            compose.onNodeWithText("Input · sudo password").assertDoesNotExist()
            compose.onNodeWithText("Stop · Ctrl-C").assertDoesNotExist()
            compose.onNode(hasSetTextAction()).assertTextEquals(command)
            compose.onNodeWithText("synthetic secret", substring = true).assertDoesNotExist()
            compose.onNodeWithText("synthetic wrong", substring = true).assertDoesNotExist()
            val state = vm!!.state.value.command
            assertEquals(1, state.exitCode)
            assertTrue(state.stdout.contains("authenticated"))
            val draft = DiagnosticDraftBuilder.build(ProjectConfig("example", sshd.home.path, "", ""), state)
            for (secret in listOf("synthetic secret", "synthetic wrong")) {
                assertFalse(state.toString().contains(secret))
                assertFalse(draft.body.contains(secret))
            }
        }
    }

    @Test fun nativeSudoPromptUsesThePasswordDialogAndCancellationStopsTheCommand() = LocalSshd().use { sshd ->
        val command = "export SUDO_PROMPT='[sudo] password for example: '; " + sudo(sshd)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        launch().use {
            waitFor("Terminal")
            run(command)
            waitFor("Input · sudo password")
            val sessionId = vm!!.state.value.commandSessionId!!
            val cancelledRun = vm!!.state.value.sessions.getValue(sessionId).run
            field("Password").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            field("Password").performTextInput("unsent synthetic secret")
            click("Cancel command")
            waitFor("Failed · exit 130")
            compose.onNodeWithText("Input · sudo password").assertDoesNotExist()
            compose.onNodeWithText("authenticated", substring = false).assertDoesNotExist()

            run(command)
            waitFor("Input · sudo password")
            // A delayed Cancel from the previous dialog must leave this new run alone.
            kotlinx.coroutines.runBlocking { vm!!.stopCommand(sessionId, cancelledRun) }
            assertTrue(vm!!.state.value.command.running)
            field("Password").assertTextEquals("Password", "")
            field("Password").performTextInput("synthetic secret")
            click("Continue")
            waitFor("✓")
            compose.onNodeWithText("Input · sudo password").assertDoesNotExist()

            run("export SUDO_NO_PASSWORD=1; " + sudo(sshd))
            waitFor("✓")
            assertEquals(0L, vm!!.state.value.command.sudoPromptGeneration)
            compose.onNodeWithText("Input · sudo password").assertDoesNotExist()
        }
    }

    @Test fun ordinaryWorkspaceInputAndStopStillWorkWithoutASudoDialog() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        launch().use {
            waitFor("Terminal")
            run("printf 'Reply: ' >&2; read -r reply; printf 'received %s' \"\$reply\"")
            waitFor("Command input")
            compose.onNodeWithText("Input · sudo password").assertDoesNotExist()
            field("Reply").performTextInput("hello")
            click("Send")
            waitFor("received hello")
            waitFor("✓")
            run("echo waiting; read -r reply; echo unexpected")
            waitFor("waiting")
            click("Stop · Ctrl-C")
            waitFor("Failed · exit 130")
            compose.onNodeWithText("Command input").assertDoesNotExist()
            compose.onNodeWithText("Input · sudo password").assertDoesNotExist()
        }
    }
}
