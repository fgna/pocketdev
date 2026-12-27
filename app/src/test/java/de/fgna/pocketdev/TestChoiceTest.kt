package de.fgna.pocketdev

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.data.TestSelectionStore
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import org.junit.Assert.assertEquals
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

/** Choosing the tests that run before the build, or on their own. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TestChoiceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        forgetEarlierApplication()
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test fun testsAreChosenOnceAndRunWithOrWithoutABuild(): Unit = LocalSshd().use { sshd ->
        val rules = """{"version": 1, "checks": [{"id": "browser", "name": "Browser tests", "command": "echo browser >> ../ran"}]}"""
        val process = ProcessBuilder("bash", "-c", """
            git init -q --bare -b main app.git; git clone -q app.git app 2>/dev/null; cd app
            git config user.name t; git config user.email t@example.org; mkdir -p app scripts .pocketdev; touch app/build.gradle
            printf '%s' '$rules' > .pocketdev/checks.json; echo 'echo emulator >> ../ran' > scripts/emulator-test.sh
            echo build/ > .gitignore; git add .; git commit -q -m one; git push -q -u origin HEAD
        """.trimIndent()).directory(sshd.home).start()
        check(process.waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val build = "echo build >> ../ran; mkdir -p app/build/outputs/apk/debug; echo x > app/build/outputs/apk/debug/app-debug.apk"
        ProjectConfigRepository(app).upsert(ProjectConfig("Demo", File(sshd.home, "app").path, "echo unit >> ../ran", build, id = "demo", actionProfileId = "android-gradle"))
        fun ran() = File(sshd.home, "ran").let { file -> if (file.exists()) file.readLines().also { file.delete() } else emptyList() }
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                    File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
            fun click(matcher: SemanticsMatcher) { waitFor(matcher); compose.onAllNodes(matcher).onFirst().performSemanticsAction(SemanticsActions.OnClick) }
            fun tests(names: String) = hasText("Tests before the build: $names") and hasClickAction() and isEnabled()

            fun menu(entry: SemanticsMatcher) {
                click(hasContentDescription("Project options"))
                click(entry)
            }

            compose.openProject("Demo")
            menu(tests("Project tests"))
            waitFor(hasText("Project tests") and isOn())
            click(hasText("Browser tests") and isOff())
            click(hasText("Android emulator") and isOff())
            waitFor(hasText("Android emulator") and isOn())
            compose.onNode(hasText("Run now")).assertIsEnabled()
            click(hasText("Done"))
            assertEquals(emptyList<String>(), ran())

            click(hasText("Get APK") and hasClickAction() and isEnabled())
            waitFor(hasText("Retrieve APK — APK ready"))
            waitFor(hasText("Browser tests — Passed"))
            assertEquals(listOf("unit", "browser", "emulator", "build"), ran())
            picture("t1-apk")

            // On their own, only the chosen tests run. What passed on the same files is not repeated.
            File(sshd.home, "app/new.txt").writeText("x")
            menu(tests("Project tests, Browser tests, Android emulator"))
            click(hasText("Project tests") and isOn())
            waitFor(hasText("Project tests") and isOff())
            click(hasText("Run now"))
            waitFor(hasText("Android emulator — Passed"))
            compose.onNode(hasText("Build", substring = true) and hasText("—", substring = true)).assertDoesNotExist()
            assertEquals(listOf("browser", "emulator"), ran())
            waitFor(hasText("Open APK"))
            picture("t2-tests")
            assertEquals(mapOf("check:browser" to "Browser tests", "emulator" to "Android emulator"), TestSelectionStore(app).load()["demo"])
        }
    }
}
