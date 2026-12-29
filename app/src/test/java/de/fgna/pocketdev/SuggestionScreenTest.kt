package de.fgna.pocketdev

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import androidx.lifecycle.Lifecycle
import de.fgna.pocketdev.artifact.InstallFailures
import de.fgna.pocketdev.ui.SuggestedKey
import de.fgna.pocketdev.data.ApkEvidenceStore
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

/** Dark cockpit: only the next useful action stands out, and nothing does once everything is current. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SuggestionScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        forgetEarlierApplication()
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test fun getApkThenOpenApkThenNothingStandsOut(): Unit = LocalSshd().use { sshd ->
        val process = ProcessBuilder("bash", "-c", """
            git init -q --bare -b main phone.git; git clone -q phone.git phone 2>/dev/null; cd phone
            git config user.name t; git config user.email t@example.org
            echo build/ > .gitignore; echo one > source; git add .; git commit -q -m one; git push -q -u origin HEAD
        """.trimIndent()).directory(sshd.home).start()
        check(process.waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val config = ProjectConfigRepository(app).upsert(ProjectConfig(
            "phone", File(sshd.home, "phone").path, "true", "mkdir -p build/outputs/apk; cp source build/outputs/apk/app.apk", id = "phone", actionProfileId = "android-gradle",
        )).projects.single()
        ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
            fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                    File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            fun waitFor(matcher: SemanticsMatcher) = compose.waitForOnScreen(matcher)
            fun button(text: String, suggested: Boolean) = hasText(text) and isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, suggested)
            fun refresh() {
                compose.toggleDetails()
                compose.onNode(hasText("Refresh") and hasClickAction()).performScrollTo().performClick()
                compose.toggleDetails()
            }

            waitFor(hasText("Latest APK is not built yet"))
            waitFor(button("Get APK", true))
            picture("1-overview")
            compose.openProject("phone")
            waitFor(button("Get APK", true))
            picture("2-get")
            compose.onNode(button("Get APK", true)).performClick()
            waitFor(hasText("Retrieve APK — APK ready"))
            // The file is no real APK, so its package has to be named here.
            val server = SshProfileRepository(app).find("default")!!
            val store = ApkEvidenceStore(app)
            waitFor(button("Get APK", false))
            store.save(server, config, store.load(server, config).withPackage("build/outputs/apk/app.apk", "org.example.phone"))
            refresh()
            waitFor(hasText("Latest APK is not installed yet"))
            waitFor(button("Open APK", true))
            compose.onNode(button("Get APK", false)).assertExists()
            picture("3-install")

            val installed = File(app.filesDir, "base.apk").apply { writeText("one\n") }
            Shadows.shadowOf(app.packageManager).installPackage(PackageInfo().apply {
                packageName = "org.example.phone"
                applicationInfo = ApplicationInfo().apply { packageName = "org.example.phone"; sourceDir = installed.path }
            })
            refresh()
            waitFor(hasText("Latest APK is installed", substring = true))
            compose.waitUntilDoesNotExist(SemanticsMatcher.expectValue(SuggestedKey, true), 90_000)
            // How it got there is one tap away.
            compose.onNode(hasText("Retrieve APK", substring = true)).assertDoesNotExist()
            compose.onNode(hasText("SHA-256", substring = true)).assertDoesNotExist()
            picture("4-current")
            compose.toggleDetails()
            waitFor(hasText("Retrieve APK — APK ready"))
            waitFor(hasText("SHA-256", substring = true))
            waitFor(button("Open APK", false))

            // Downloading the same APK again is no problem, so the tab carries no mark.
            compose.onNode(button("Get APK", false)).performScrollTo().performClick()
            waitFor(hasText("unchanged since previous download", substring = true))
            compose.onNode(hasText("! phone")).assertDoesNotExist()
            compose.toggleDetails()

            // The status is unknown without a record of the build. The downloaded APK still has to be installed.
            val packages = Shadows.shadowOf(app.packageManager)
            app.dataDir.walk().filter { it.extension == "apk" && it != installed }.forEach { packages.setPackageArchiveInfo(it.path, PackageInfo().apply { packageName = "org.example.phone" }) }
            installed.writeText("older\n")
            val known = store.load(server, config).revisions
            store.save(server, config, store.load(server, config).copy(revisions = emptyMap()))
            refresh()
            waitFor(hasText("Status unknown"))
            fun returnToApp() { scenario.moveToState(Lifecycle.State.STARTED); scenario.moveToState(Lifecycle.State.RESUMED) }
            returnToApp()
            waitFor(button("Open APK", true))
            compose.onNode(button("Get APK", false)).assertExists()
            picture("5-unknown")
            store.save(server, config, store.load(server, config).copy(revisions = known))
            refresh()
            compose.waitUntilDoesNotExist(hasText("The APK was not built with Get APK", substring = true), 90_000)
            compose.onNode(hasText("Status unknown")).assertExists()
            installed.writeText("one\n")
            InstallFailures.finish("org.example.phone", null)
            waitFor(hasText("Latest APK is installed", substring = true))
            compose.toggleDetails()
            waitFor(button("Open APK", false))
            compose.onNode(button("Get APK", false)).assertExists()
            compose.onNode(hasText("! phone")).assertDoesNotExist()

            // An installation by another app is named, without tapping Refresh.
            compose.onNode(hasText("Installed by", substring = true)).assertDoesNotExist()
            packages.installPackage(PackageInfo().apply {
                packageName = "org.example.store"
                applicationInfo = ApplicationInfo().apply { packageName = "org.example.store"; nonLocalizedLabel = "Example Store" }
            })
            packages.setInstallSourceInfo("org.example.phone", "org.example.store", "org.example.store")
            app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REPLACED, Uri.parse("package:org.example.phone")))
            waitFor(hasText("Installed by Example Store", substring = true))
            waitFor(hasText("This APK is installed · by Example Store", substring = true))
            picture("6-other-installer")
        }
    }

    @Test fun failedGetApkTestsRemoveTheHighlightInWorkspaceAndOverview(): Unit = LocalSshd().use { sshd ->
        val process = ProcessBuilder("bash", "-c", """
            git init -q --bare -b main phone.git; git clone -q phone.git phone 2>/dev/null; cd phone
            git config user.name t; git config user.email t@example.org
            echo build/ > .gitignore; echo one > source; git add .; git commit -q -m one; git push -q -u origin HEAD
        """.trimIndent()).directory(sshd.home).start()
        check(process.waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig(
            "phone", File(sshd.home, "phone").path, "seq 45; echo 'ExampleTest FAILED'; echo 'BUILD FAILED'; exit 7", "true",
            id = "phone", actionProfileId = "android-gradle",
        ))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            fun button(suggested: Boolean) = hasText("Get APK") and isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, suggested)
            compose.waitForOnScreen(button(true))
            compose.openProject("phone")
            compose.waitForOnScreen(button(true))
            compose.onNode(button(true)).performClick()
            compose.waitForOnScreen(hasText("Tests — Failed"))
            compose.waitForOnScreen(button(false))
            compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(0)
            compose.onNode(hasText("Overview") and hasClickAction()).performClick()
            compose.waitForOverview()
            compose.waitUntilDoesNotExist(hasText("Get APK") and SemanticsMatcher.expectValue(SuggestedKey, true), 90_000)
            compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(0)
            compose.openProject("phone")
            compose.waitForOnScreen(button(false))
        }
    }

    @Test fun theServerIsUpdatedWithOneTap() = updatesTheServer("cp level ../running", "")

    /** #357: Overview uses the same verified download and installer as Workspace. */
    @Test fun overviewOpensTheInstallPendingApk(): Unit = LocalSshd().use { sshd ->
        val process = ProcessBuilder("bash", "-c", """
            git init -q --bare -b main phone.git; git clone -q phone.git phone 2>/dev/null; cd phone
            git config user.name t; git config user.email t@example.org
            echo build/ > .gitignore; echo one > source; git add .; git commit -q -m one; git push -q -u origin HEAD
        """.trimIndent()).directory(sshd.home).start()
        check(process.waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val config = ProjectConfigRepository(app).upsert(ProjectConfig(
            "phone", File(sshd.home, "phone").path, "echo test >> ../runs", "echo build >> ../runs; mkdir -p build/outputs/apk; cp source build/outputs/apk/app.apk",
            id = "phone", actionProfileId = "android-gradle",
        )).projects.single()
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            fun button(text: String) = hasText(text) and isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, true)
            fun waitFor(matcher: SemanticsMatcher) = compose.waitForOnScreen(matcher)
            fun overview() {
                compose.onNode(hasText("Overview") and hasClickAction()).performClick()
                compose.waitForOverview()
            }
            fun refresh() {
                compose.onNode(hasText("Refresh") and hasClickAction()).performClick()
                compose.waitUntilDoesNotExist(hasText("Checking…"), 90_000)
            }
            waitFor(button("Get APK"))
            compose.openProject("phone")
            compose.onNode(button("Get APK")).performClick()
            waitFor(hasText("Retrieve APK — APK ready"))
            val apk = app.cacheDir.resolve("artifacts").walk().single { it.extension == "apk" }
            val original = apk.readBytes()
            val marker = File(apk.path + SshArtifactRetriever.VERIFIED_SUFFIX)
            val sha256 = marker.readText()
            val server = SshProfileRepository(app).find("default")!!
            val store = ApkEvidenceStore(app)
            store.save(server, config, store.load(server, config).withPackage("build/outputs/apk/app.apk", "org.example.phone"))
            compose.toggleDetails()
            compose.onNode(hasText("Refresh") and hasClickAction()).performScrollTo().performClick()
            compose.toggleDetails()
            waitFor(button("Open APK"))
            overview()
            waitFor(hasText("Latest APK is not installed yet"))
            waitFor(button("Open APK"))
            compose.onNode(button("Open APK")).performClick()
            compose.waitUntil(90_000) { Shadows.shadowOf(app).peekNextStartedActivity()?.action == android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES }
            assertEquals("test\nbuild\n", File(sshd.home, "runs").readText())
            assertEquals(listOf(apk), app.cacheDir.resolve("artifacts").walk().filter { it.extension == "apk" }.toList())

            // Neither missing bytes nor a missing/mismatched verification record can be opened.
            apk.delete()
            refresh()
            waitFor(button("Get APK"))
            apk.writeBytes(original)
            marker.delete()
            refresh()
            waitFor(button("Get APK"))
            marker.writeText(sha256)
            apk.writeText("tampered")
            refresh()
            waitFor(button("Get APK"))
            apk.writeBytes(original)
            refresh()
            waitFor(button("Open APK"))

            // New source changes supersede even an intact, verified local download.
            File(sshd.home, "phone/source").writeText("two\n")
            refresh()
            waitFor(button("Get APK"))
            File(sshd.home, "phone/source").writeBytes(original)
            refresh()
            waitFor(button("Open APK"))

            val installed = File(app.filesDir, "base.apk").apply { writeBytes(original) }
            Shadows.shadowOf(app.packageManager).installPackage(PackageInfo().apply {
                packageName = "org.example.phone"
                applicationInfo = ApplicationInfo().apply { packageName = "org.example.phone"; sourceDir = installed.path }
            })
            InstallFailures.finish("org.example.phone", null)
            waitFor(hasText("Everything is up to date"))
            compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(0)
            assertEquals("test\nbuild\n", File(sshd.home, "runs").readText())
        }
    }

    @Test fun theRepositoryBringsTheServerUpdate() =
        updatesTheServer("", "mkdir .pocketdev; echo 'cp level ../running' > .pocketdev/server-update.sh; echo 'cat level >> ../restarted' > .pocketdev/server-restart.sh; git add .;") { sshd ->
            // #471: the menu restarts the same version, but only after a question. Later commits stay where they are.
            val process = ProcessBuilder("bash", "-c", "cd other; echo three > level; git commit -q -am three; git push -q").directory(sshd.home).start()
            check(process.waitFor() == 0)
            compose.onNodeWithContentDescription("Project options").performClick()
            compose.onNodeWithText("Restart server").performClick()
            compose.onNodeWithText("Run Restart server?").assertExists()
            assertFalse(File(sshd.home, "restarted").exists())
            compose.onNode(hasText("Run") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(90_000) {
                compose.onAllNodes(isRoot()).fetchSemanticsNodes() // lets the app go on
                File(sshd.home, "restarted").run { exists() && readText() == "two\n" }
            }
            assertEquals("two\n", File(sshd.home, "game/level").readText())
        }

    private fun updatesTheServer(command: String, script: String, then: (LocalSshd) -> Unit = {}): Unit = LocalSshd().use { sshd ->
        val process = ProcessBuilder("bash", "-c", """
            git init -q --bare -b main game.git; git clone -q game.git game 2>/dev/null; cd game
            git config user.name t; git config user.email t@example.org
            echo one > level; git add .; git commit -q -m one; git push -q -u origin HEAD
            cd ..; git clone -q game.git other; cd other; git config user.name t; git config user.email t@example.org
            echo two > level; $script git commit -q -am two; git push -q
        """.trimIndent()).directory(sshd.home).start()
        check(process.waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("game", File(sshd.home, "game").path, "", "", id = "game", actionProfileId = "generic", serverUpdate = command))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            fun waitFor(matcher: SemanticsMatcher) = compose.waitForOnScreen(matcher)
            waitFor(hasText("Update server") and hasClickAction())
            compose.onNodeWithContentDescription("Details of game").performClick()
            waitFor(hasText("Not updated with PocketDev yet", substring = true))
            compose.openProject("game")
            val button = hasText("Update server") and hasClickAction() and isEnabled()
            waitFor(button and SemanticsMatcher.expectValue(SuggestedKey, true))
            compose.onNode(button).performScrollTo().performClick()
            waitFor(hasText("The server is up to date", substring = true))
            compose.waitUntilDoesNotExist(SemanticsMatcher.expectValue(SuggestedKey, true), 90_000)
            assertEquals("two\n", File(sshd.home, "running").readText())
            then(sshd)
        }
    }

    @Test fun theWorkspaceNeedsNoScrollingEvenWithLargeText(): Unit = LocalSshd().use { sshd ->
        val project = File(sshd.home, "app").apply { mkdirs() }
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", project.path, "true", "true", actionProfileId = "android-gradle"))
        for (scale in listOf(1f, 1.5f)) {
            org.robolectric.RuntimeEnvironment.setFontScale(scale)
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                compose.waitForOverview()
                compose.openProject("app")
                val run = hasText("Run") and hasClickAction()
                compose.waitUntilAtLeastOneExists(run, 90_000)
                compose.onNode(hasSetTextAction()).performTextReplacement("seq 200; exit 75")
                compose.waitUntilAtLeastOneExists(run and isEnabled(), 90_000)
                compose.onNode(run).performClick()
                compose.waitUntilAtLeastOneExists(hasText("Failed · exit 75 (busy, try again later)", substring = true), 90_000)
                compose.waitUntilAtLeastOneExists(hasText("Last command failed: busy, try again later"), 90_000)
                compose.waitUntilAtLeastOneExists(run and isEnabled(), 90_000)
                System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                    scenario.onActivity { activity ->
                        val view = activity.window.decorView
                        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                        File(folder, "w-$scale.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
                for (matcher in listOf(hasText("Last command failed", substring = true), hasText("Failed · exit 75", substring = true), hasText("Get APK"), hasText("Git Issue"), hasSetTextAction(), run, hasContentDescription("Project options"))) {
                    compose.onNode(matcher).assertIsDisplayed()
                }
                val output = compose.onNode(hasText("199\n200", substring = true)).getUnclippedBoundsInRoot()
                val dock = compose.onNode(hasText("Get APK")).getUnclippedBoundsInRoot()
                assertTrue("the output starts at ${output.top}, the buttons at ${dock.top}", dock.top - output.top > 150.dp)
            }
        }
    }
}
