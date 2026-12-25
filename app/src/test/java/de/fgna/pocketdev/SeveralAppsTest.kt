package de.fgna.pocketdev

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ui.SuggestedKey
import de.fgna.pocketdev.data.ApkEvidenceStore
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

/** A repository with two apps, such as LightScenes and Saugi. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SeveralAppsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        forgetEarlierApplication()
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test fun everyAppHasItsOwnStateAndIsOneTapAway(): Unit = LocalSshd().use { sshd ->
        val process = ProcessBuilder("bash", "-c", """
            git init -q --bare -b main lights.git; git clone -q lights.git lights 2>/dev/null; cd lights
            git config user.name t; git config user.email t@example.org; mkdir app saugi; touch app/build.gradle saugi/build.gradle
            echo build/ > .gitignore; echo one > app/source; echo two > saugi/source; git add .; git commit -q -m one; git push -q -u origin HEAD
        """.trimIndent()).directory(sshd.home).start()
        check(process.waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val build = "echo x >> ../builds; for m in app saugi; do mkdir -p ${'$'}m/build/outputs/apk/debug; cp ${'$'}m/source ${'$'}m/build/outputs/apk/debug/${'$'}m-debug.apk; done"
        fun config() = ProjectConfigRepository(app).load().projects.single()
        ProjectConfigRepository(app).upsert(ProjectConfig("LightScenes", File(sshd.home, "lights").path, "true", build, id = "lights", actionProfileId = "android-gradle"))
        fun path(module: String) = "$module/build/outputs/apk/debug/$module-debug.apk"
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
            fun chip(name: String, selected: Boolean) = hasText(name) and isSelectable() and isEnabled() and if (selected) isSelected() else isNotSelected()
            fun getApk() = click(hasText("Get APK") and isEnabled() and SemanticsMatcher.keyIsDefined(SuggestedKey))
            // The files are no real APKs, so their packages have to be named here.
            fun install(module: String, content: String) {
                val server = SshProfileRepository(app).find("default")!!
                val store = ApkEvidenceStore(app)
                store.save(server, config(), store.load(server, config()).withPackage(path(module), "org.example.$module"))
                val file = File(app.filesDir, "$module.apk").apply { writeText(content) }
                Shadows.shadowOf(app.packageManager).installPackage(PackageInfo().apply {
                    packageName = "org.example.$module"
                    applicationInfo = ApplicationInfo().apply { packageName = "org.example.$module"; sourceDir = file.path }
                })
            }

            compose.openProject("LightScenes")
            getApk()
            waitFor(hasText("Choose APK"))
            picture("a1-choose")
            click(hasText(path("app"), substring = true) and hasClickAction())
            waitFor(hasText("Retrieve APK — APK ready"))
            install("app", "one\n")
            compose.toggleDetails(); click(hasText("Refresh") and hasClickAction() and isEnabled()); compose.toggleDetails()
            waitFor(hasText("Latest APK is installed", substring = true))
            waitFor(chip("LightScenes", true)); waitFor(chip("Saugi", false))
            compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(0)
            picture("a2-first")

            // An app that was never used is offered, but does not count as outdated.
            click(hasText("Overview") and hasClickAction())
            waitFor(hasText("Everything is up to date"))
            click(hasContentDescription("Details of LightScenes"))
            waitFor(hasText("Not on this phone yet"))
            picture("a3-overview")
            click(hasText("Get APK") and hasClickAction())
            waitFor(hasText("Retrieve APK — APK ready"))
            waitFor(chip("Saugi", true))
            assertEquals(path("saugi"), config().apkPath)
            assertEquals("both apps came from one build", 1, File(sshd.home, "builds").readLines().size)
            install("saugi", "old\n")
            compose.toggleDetails(); click(hasText("Refresh") and hasClickAction() and isEnabled()); compose.toggleDetails()
            waitFor(hasText("Status unknown"))

            // Changing back shows the other app at once and never offers the wrong download.
            click(chip("LightScenes", false))
            waitFor(hasText("Latest APK is installed", substring = true))
            compose.onNode(hasText("Open APK")).assertDoesNotExist()
            click(hasText("Overview") and hasClickAction())
            waitFor(hasText("1 project is unclear"))
            waitFor(hasText("Saugi: The installed version has an unknown origin"))
            picture("a4-overview")
        }
    }
}
