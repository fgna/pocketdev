package de.fgna.pocketdev

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallStatusViewTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun followsTheInstaller() {
        val app = RuntimeEnvironment.getApplication()
        val packages = Shadows.shadowOf(app.packageManager)
        val apk = File(app.filesDir, "new.apk").apply { writeText("new") }
        val installed = File(app.filesDir, "base.apk")
        fun info() = PackageInfo().apply {
            packageName = "org.example.phone"
            applicationInfo = ApplicationInfo().apply { packageName = "org.example.phone"; sourceDir = installed.path }
        }
        fun expect(text: String) = compose.waitUntilAtLeastOneExists(hasText("Install — $text"), 15_000)
        /** Like returning from Android's installer. */
        fun install(content: String) {
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            installed.writeText(content)
            packages.installPackage(info())
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
        compose.setContent { InstallStatusView(apk.path, SshArtifactRetriever.localSha256(apk)) }
        compose.waitForIdle()
        compose.onNodeWithText("Install", substring = true).assertDoesNotExist()
        packages.setPackageArchiveInfo(apk.path, info())
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        expect("Not installed yet")
        install("old")
        expect("Not installed yet, tap Open APK")
        install("new")
        expect("This APK is installed")
    }
}
