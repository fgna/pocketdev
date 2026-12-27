package de.fgna.pocketdev

import android.app.Application
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.GitHubKeyScripts
import de.fgna.pocketdev.ssh.GitHubStep
import de.fgna.pocketdev.ssh.GitSshAgent
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real ssh-keygen, ssh-agent and ssh-add. Only the connection to GitHub is a stand-in. */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class GitHubKeysTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val homes = mutableListOf<File>()

    @org.junit.Before fun prepare() {
        FakeAndroidKeyStore.install()
        forgetEarlierApplication()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** The agent outlives the commands on purpose. */
    @After fun endAgents() = homes.forEach { home ->
        ProcessBuilder("pkill", "-f", "ssh-agent -a $home/").start().waitFor()
    }

    /** Knows a key as soon as it is in the file "account", and needs a known host like the real one. */
    private fun gitHub(home: File) {
        homes += home
        File(home, "bin").mkdirs()
        File(home, "bin/ssh").apply {
            writeText("""
                #!/bin/sh
                case "$*" in *StrictHostKeyChecking=yes*git@github.com|*"git@github.com git-upload-pack "*) ;; *) echo "unexpected: $*"; exit 99 ;; esac
                ssh-keygen -F github.com -f "${'$'}HOME/.ssh/known_hosts" >/dev/null 2>&1 || { echo "Host key verification failed." >&2; exit 255; }
                ssh-add -L 2>/dev/null | cut -d' ' -f2 | grep -qF -f - "${'$'}HOME/account" 2>/dev/null && {
                  case "$*" in *git-upload-pack*)
                    for last; do :; done
                    name=${'$'}{last#git-upload-pack \'}; name=${'$'}{name%\'}
                    [ -d "${'$'}HOME/remotes/${'$'}name" ] || { echo "ERROR: Repository not found." >&2; exit 1; }
                    exec git-upload-pack "${'$'}HOME/remotes/${'$'}name" ;;
                  esac
                  echo "Hi octo-cat! You've successfully authenticated, but GitHub does not provide shell access." >&2; exit 1; }
                echo "git@github.com: Permission denied (publickey)." >&2; exit 255
            """.trimIndent() + "\n")
            setExecutable(true)
        }
        File(home, ".profile").writeText("PATH=\"$home/bin:\$PATH\"\n")
    }

    private fun run(home: File, script: String, stdin: String = "", shell: String = "bash"): Pair<Int, String> {
        val process = ProcessBuilder(shell, "-c", script).redirectErrorStream(true)
            .apply { environment()["HOME"] = home.path; environment()["PATH"] = "$home/bin:" + System.getenv("PATH"); environment().remove("SSH_AUTH_SOCK") }.start()
        process.outputStream.use { it.write(stdin.toByteArray()) }
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        return process.exitValue() to output
    }

    @Test fun aKeyIsCreatedAndUsedStepByStep() = listOf("bash", "dash").forEach { shell ->
        val home = folder.newFolder("home $shell".replace(' ', '-'))
        gitHub(home)
        fun check() = GitHubKeyScripts.parse(run(home, GitHubKeyScripts.check, shell = shell).second)
        assertEquals(GitHubStep.UNTRUSTED to null, check().let { it.step to it.publicKey })
        File(home, ".ssh").mkdirs()
        File(home, ".ssh/known_hosts").writeText("example.org ssh-ed25519 AAAA")
        repeat(2) { assertEquals(0, run(home, GitHubKeyScripts.trustGitHub, shell = shell).first) }
        assertEquals(listOf("example.org ssh-ed25519 AAAA", GitHubKeyScripts.HOST_KEY), File(home, ".ssh/known_hosts").readLines())
        assertEquals(GitHubStep.NO_KEY, check().step)

        val (exit, output) = run(home, GitHubKeyScripts.create, "correct 'horse' \$battery\n", shell)
        assertEquals(output, 0, exit)
        assertFalse(output.contains("horse"))
        val key = File(home, ".ssh/id_ed25519")
        val private = key.readText()
        val public = File(home, ".ssh/id_ed25519.pub").readText().trim()
        assertEquals("Protected by the passphrase", 0, run(home, "ssh-keygen -y -P \"correct 'horse' \\\$battery\" -f '$key'").first)
        assertNotEquals(0, run(home, "ssh-keygen -y -P '' -f '$key'").first)
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(key.toPath())))
        assertEquals("Ready to use without another question", GitHubStep.NOT_ACCEPTED to public, check().let { it.step to it.publicKey })

        // Never replaced, not even with another passphrase.
        assertEquals(0, run(home, GitHubKeyScripts.create, "another one\n", shell).first)
        assertEquals(private, key.readText())

        File(home, "account").writeText(public.split(' ')[1] + "\n")
        assertEquals(GitHubStep.READY to "octo-cat", check().let { it.step to it.account })
        run(home, GitSshAgent.wrap("ssh-add -D"), shell = shell)
        assertEquals(GitHubStep.LOCKED, check().step)
        run(home, GitSshAgent.unlockCommand(), "correct 'horse' \$battery\n", shell)
        assertEquals(GitHubStep.READY, check().step)
    }

    @Test fun aKeyWithoutAPassphraseNeedsNoUnlocking() {
        val home = folder.newFolder("home")
        gitHub(home)
        assertEquals(0, run(home, GitHubKeyScripts.trustGitHub + "\n" + GitHubKeyScripts.create, "\n").first)
        assertEquals(GitHubStep.NOT_ACCEPTED, GitHubKeyScripts.parse(run(home, GitHubKeyScripts.check).second).step)
    }

    @Test fun answersOfSshAreToldApart() {
        fun step(vararg lines: String) = GitHubKeyScripts.parse(lines.joinToString("\n") { "POCKETDEV_GITHUB:$it" })
        assertEquals(GitHubStep.FAILED, step("@ WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED! @", "Host key verification failed.").step)
        assertEquals("ssh: connect to host github.com port 22: Connection timed out", step("ssh: connect to host github.com port 22: Connection timed out").problem)
        assertEquals("octo-cat", step("Hi octo-cat/weather-app! You've successfully authenticated, but GitHub does not provide shell access.").account)
        assertEquals(GitHubStep.FAILED, GitHubKeyScripts.parse("").step)
    }

    @Test fun theKeyIsSetUpFromTheGitHostingPage(): Unit = LocalSshd().use { sshd ->
        gitHub(sshd.home)
        SshProfileRepository(app).save(sshd.profile.copy(name = "build-box", loginShell = true), sshd.clientKey)
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 60_000)
            fun press(text: String) { val button = hasText(text) and hasClickAction() and isEnabled(); waitFor(button); compose.onNode(button).performClick() }
            fun picture(name: String) = picture(scenario, name)
            press("More")
            waitFor(hasText("Git hosting"))
            compose.onNode(hasText("Git hosting") and hasClickAction()).performScrollTo().performClick()
            waitFor(hasText("No key for GitHub yet"))
            picture("github-1-none")
            press("Set up GitHub key")
            compose.onNode(hasText("Passphrase") and hasSetTextAction()).performTextInput("a long secret")
            compose.onNode(hasText("Repeat passphrase") and hasSetTextAction()).performTextInput("a long secret")
            picture("github-1b-passphrase")
            press("Create key")
            waitFor(hasText("GitHub does not know this key yet", substring = true))
            picture("github-2-copy")
            press("Copy and open GitHub")
            val copied = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
            assertEquals(File(sshd.home, ".ssh/id_ed25519.pub").readText().trim(), copied)
            File(sshd.home, "account").writeText(copied.split(' ')[1] + "\n")
            press("Check")
            waitFor(hasText("Signed in as octo-cat"))
            picture("github-3-ready")
        }
    }

    private fun picture(scenario: ActivityScenario<InteractiveMainActivity>, name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
        compose.waitForIdle()
        scenario.onActivity { activity ->
            val view = (org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window ?: activity.window).decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** From a server without any key to the project, with a mistyped name, without leaving the dialog. */
    @Config(sdk = [35], qualifiers = "w320dp-h891dp-xhdpi") // on a wider screen, Robolectric never finishes the layout of a dialog with a text field
    @Test fun aFailedCloneIsSolvedInTheDialog(): Unit = LocalSshd().use { sshd ->
        gitHub(sshd.home)
        val origin = File(sshd.home, "remotes/me/weather-island.git").apply { mkdirs() }
        listOf(listOf("init", "-q", "--bare", "-b", "main", "."), listOf("config", "--global", "--add", "safe.directory", "*")).forEach {
            assertEquals(0, ProcessBuilder(listOf("git") + it).directory(origin).apply { environment()["HOME"] = sshd.home.path }.start().waitFor())
        }
        File(sshd.home, "bin/gh").apply {
            writeText("#!/bin/sh\n[ \"$1 $2 $3\" = 'repo list me' ] && printf 'me/weather-island\\nme/cookbook\\n'\n")
            setExecutable(true)
        }
        SshProfileRepository(app).save(sshd.profile.copy(name = "build-box", loginShell = true), sshd.clientKey)
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 60_000)
            fun press(text: String) { val button = hasText(text) and hasClickAction() and isEnabled(); waitFor(button); compose.onNode(button).performScrollTo().performClick() }
            waitFor(hasText("More") and hasClickAction())
            compose.onNode(hasText("More") and hasClickAction()).performClick()
            waitFor(hasText("Projects") and hasClickAction())
            compose.onNode(hasText("Projects") and hasClickAction()).performScrollTo().performClick()
            waitFor(hasText("Add project") and hasClickAction())
            compose.onNode(hasText("Add project") and hasClickAction()).performClick()
            waitFor(hasText("GitHub repository") and hasSetTextAction())
            compose.onNode(hasText("GitHub repository") and hasSetTextAction()).performTextInput("me/weather-iland")

            // A stray touch next to the dialog keeps what was typed.
            scenario.onActivity {
                val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
                listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP).forEach { action ->
                    dialog.onTouchEvent(android.view.MotionEvent.obtain(0, 0, action, -50f, -50f, 0))
                }
            }
            compose.waitForIdle()
            waitFor(hasText("me/weather-iland"))

            compose.onNode(hasText("Add project") and hasClickAction() and isEnabled() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
            waitFor(hasText("This server could not sign in to GitHub."))
            press("Set up GitHub key")
            press("Create without passphrase")
            waitFor(hasText("GitHub does not know this key yet", substring = true))
            picture(scenario, "import-1-key")
            press("Copy and open GitHub")
            File(sshd.home, "account").writeText(File(sshd.home, ".ssh/id_ed25519.pub").readText().split(' ')[1] + "\n")
            press("Check")
            // Tries again on its own and now learns that the name is wrong.
            waitFor(hasText("Add me/weather-island"))
            picture(scenario, "import-2-name")
            press("Add me/weather-island")
            compose.waitUntil(60_000) { compose.onAllNodes(hasText("GitHub repository")).fetchSemanticsNodes().isEmpty() }
            assertTrue(File(sshd.home, "Projects/weather-island/.git").isDirectory)
        }
    }
}
