package de.fgna.pocketdev.branches

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.InteractiveMainActivity
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.forgetEarlierApplication
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real Git with a local origin. */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class BranchesTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        forgetEarlierApplication()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun run(directory: File, script: String, shell: String = "bash"): String {
        val process = ProcessBuilder(shell, "-c", script).directory(directory).redirectErrorStream(true)
            .apply { environment()["HOME"] = directory.path }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        return output
    }

    /** main is current, "feature/sun" is newer and local, "rain" only on origin, "gone" was deleted there. */
    private fun checkout(root: File): File {
        val output = run(root, """
            set -e
            git config --global user.name Test; git config --global user.email test@example.org; git config --global init.defaultBranch main
            at() { GIT_COMMITTER_DATE="${'$'}1 12:00 +0000"; export GIT_COMMITTER_DATE; }
            git init -q --bare origin.git
            git clone -q origin.git other 2>/dev/null; cd other
            at 2026-01-01; echo one > file; git add file; git commit -qm "Start"; git push -q origin main
            git switch -qc gone; git push -q origin gone; git switch -q main
            cd ..; git clone -q origin.git weather-app
            cd weather-app; git switch -qc feature/sun; at 2026-01-03; echo sun > file; git commit -qam "Show the sun"; git switch -q main
            cd ../other; git push -q origin --delete gone
            git switch -qc rain; at 2026-01-02; echo rain > file; git commit -qam "Show	the rain"; git push -q origin rain
        """.trimIndent())
        assertEquals("", output)
        return File(root, "weather-app")
    }

    @Test fun branchesOfTheServerAndOfOriginAreListed() = listOf("bash", "dash").forEach { shell ->
        val project = checkout(folder.newFolder(shell))
        val output = run(project.parentFile!!, BranchScripts.list(project.path), shell)
        assertNull(output, BranchScripts.problem(output))
        // Before origin has answered, only what Git knew already.
        assertEquals(listOf("main", "feature/sun", "gone"), BranchScripts.parse(output.substringBefore("live:"))!!.map { it.name })
        val branches = BranchScripts.parse(output)!!
        assertEquals(listOf("main", "feature/sun", "rain"), branches.map { it.name })
        assertEquals(listOf(true, false, false), branches.map { it.current })
        assertEquals(listOf(true, true, false), branches.map { it.local })
        assertEquals("Show\tthe rain", branches.last().subject)
        assertNull(BranchScripts.parse("half a li"))

        run(project, branches.last().switchCommand, shell)
        assertEquals("rain\norigin/rain\n", run(project, "git branch --show-current; git rev-parse --abbrev-ref '@{upstream}'"))
        // Git refuses rather than losing an edit.
        run(project, "echo mine > file")
        assertTrue("would be overwritten" in run(project, branches[1].switchCommand, shell))
        assertEquals("mine\nrain\n", run(project, "cat file; git branch --show-current"))
    }

    @Test fun problemsAreNamed() {
        val project = checkout(folder.newFolder("one"))
        fun list(path: String) = run(project.parentFile!!, BranchScripts.list(path))
        assertEquals("The project folder does not exist on the server", BranchScripts.problem(list("/no such folder")))
        assertEquals("The project folder is not a Git repository", BranchScripts.problem(list(folder.newFolder("plain").path)))
        File(project.parentFile, "origin.git").renameTo(File(project.parentFile, "moved.git"))
        val offline = list(project.path)
        assertTrue(offline, BranchScripts.problem(offline)!!.startsWith("Origin could not be asked: "))
        assertEquals(listOf("main", "feature/sun", "gone"), BranchScripts.parse(offline)!!.map { it.name })
        run(project, "git remote remove origin")
        val local = list(project.path)
        assertNull(BranchScripts.problem(local))
        assertEquals(listOf("main", "feature/sun"), BranchScripts.parse(local)!!.map { it.name })
    }

    @Test fun aBranchIsChosenInTheWorkspace(): Unit = LocalSshd().use { sshd ->
        val directory = checkout(sshd.home)
        SshProfileRepository(app).save(sshd.profile.copy(name = "build-box"), sshd.clientKey)
        val project = ProjectConfig("weather-app", directory.path, "", "")
        ProjectConfigRepository(app).upsert(project)
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 60_000)
            fun press(matcher: SemanticsMatcher) { val button = matcher and hasClickAction() and isEnabled(); waitFor(button); compose.onNode(button).performScrollTo().performClick() }
            fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                    File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            val open = hasText("weather-app") and hasClickAction()
            waitFor(open)
            compose.onAllNodes(open)[0].performClick()
            waitFor(hasContentDescription("Branch main, show branches"))
            picture("branches-1-workspace")
            press(hasContentDescription("Branch main, show branches"))
            waitFor(hasText("rain"))
            waitFor(hasText("Refresh"))
            picture("branches-2-list")
            compose.onNode(hasText("✓ main")).assertIsNotEnabled()
            press(hasText("rain"))
            waitFor(hasContentDescription("Branch rain, show branches"))
            assertEquals("rain\n", run(directory, "git branch --show-current"))

            // A refusal is shown, and the edit is still there.
            File(directory, "file").writeText("mine\n")
            press(hasContentDescription("Branch rain, show branches"))
            press(hasText("feature/sun"))
            waitFor(hasText("would be overwritten", substring = true))
            compose.onNodeWithContentDescription("Branch rain, show branches").assertExists()
            assertEquals("mine\n", File(directory, "file").readText())

            // Many branches get a filter.
            run(directory, "for i in 1 2 3 4 5 6 7 8; do git branch topic-${'$'}i; done")
            press(hasContentDescription("Branch rain, show branches"))
            waitFor(hasText("Filter") and hasSetTextAction())
            compose.onNode(hasText("Filter") and hasSetTextAction()).performTextInput("PIC-7")
            waitFor(hasText("topic-7"))
            assertTrue(compose.onAllNodes(hasText("topic-6")).fetchSemanticsNodes().isEmpty())
        }
    }
}
