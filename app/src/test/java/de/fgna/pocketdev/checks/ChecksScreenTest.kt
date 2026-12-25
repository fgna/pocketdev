package de.fgna.pocketdev.checks

import de.fgna.pocketdev.openProject
import de.fgna.pocketdev.waitForOverview
import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.InteractiveMainActivity
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.forgetEarlierApplication
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChecksScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        forgetEarlierApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun waitFor(text: String) = try {
        compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
    } catch (error: ComposeTimeoutException) {
        val shown = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        throw AssertionError("“$text” is missing. Shown: $shown", error)
    }

    private fun press(text: String) {
        val button = hasText(text, substring = true) and hasClickAction() and isEnabled()
        compose.waitUntilAtLeastOneExists(button, 90_000)
        compose.onAllNodes(button).onFirst().performScrollTo().performClick()
    }

    @Test fun aBranchIsCheckedFromTheProject() = LocalSshd().use { sshd ->
        val setup = ProcessBuilder("bash", "-c", """
            set -e
            export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@example.org GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@example.org
            git init -q --bare -b main app.git; git clone -q app.git app; cd app; git checkout -q -b main; mkdir .pocketdev web
            echo '{"version": 1, "checks": [{"id": "unit", "name": "Unit tests", "command": "echo unit ran", "required": true}, {"id": "browser", "name": "Browser tests", "command": "echo browser ran; false", "paths": ["web/**"]}]}' > .pocketdev/checks.json
            git add -A; git commit -q -m one; git push -q origin main; git checkout -q -b feature; echo hello > web/index.html; git add -A; git commit -q -m two; git push -q origin feature; git checkout -q main
        """).directory(sshd.home).redirectErrorStream(true).apply { environment()["HOME"] = sshd.home.path }.start()
        val output = setup.inputStream.bufferedReader().readText()
        check(setup.waitFor() == 0) { output }
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", File(sshd.home, "app").path, "", "", id = "app"))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                    File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            compose.waitForOverview()
            compose.openProject("app")
            waitFor("Pull main")
            compose.onNode(hasContentDescription("Project options")).performClick()
            press("Checks before merge")
            waitFor("Not checked")
            picture("1-list")
            press("feature")
            waitFor("Recommended: Full")
            compose.onNode(hasText("Skip") and hasClickAction()).assertIsNotEnabled()
            picture("2-choice")
            press("Run checks")
            waitFor("Failed: Browser tests")
            waitFor("Unit tests (required) — Passed")
            compose.onNode(hasText("Quick") and hasClickAction()).performScrollTo()
            press("Output")
            waitFor("unit ran")
            picture("3-result")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("Failed: Browser tests")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("Pull main")
        }
    }
}
