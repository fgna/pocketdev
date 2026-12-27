package de.fgna.pocketdev

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import de.fgna.pocketdev.artifact.ApkInstallResultReceiver
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import java.io.File
import org.junit.Assert.assertEquals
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
        fun expect(text: String) = compose.waitUntilAtLeastOneExists(hasText("Install — $text"), 90_000)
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
        // Android's dialog closes first, and the installation finishes a moment later.
        installed.writeText("new")
        ApkInstallResultReceiver().onReceive(app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS))
        expect("This APK is installed")
    }

    @Suppress("DEPRECATION")
    @Test fun saysWhyAndroidRefusesTheUpdate() {
        val app = RuntimeEnvironment.getApplication()
        val packages = Shadows.shadowOf(app.packageManager)
        val apk = File(app.filesDir, "new.apk").apply { writeText("new") }
        val installed = File(app.filesDir, "base.apk").apply { writeText("old") }
        fun info(key: String, version: Int) = PackageInfo().apply {
            packageName = "org.example.vacuum"
            versionCode = version
            signatures = arrayOf(Signature(key))
            applicationInfo = ApplicationInfo().apply { packageName = "org.example.vacuum"; sourceDir = installed.path }
        }
        fun onPhone(key: String, version: Int) {
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            packages.installPackage(info(key, version))
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
        val button = hasText("Show the app in Android's settings")
        packages.setPackageArchiveInfo(apk.path, info("aa", 2))
        packages.installPackage(info("bb", 2))
        compose.setContent { Column { InstallStatusView(apk.path, SshArtifactRetriever.localSha256(apk)) } }
        compose.waitUntilAtLeastOneExists(hasText("signed with another key", substring = true), 90_000)
        compose.onNode(button).performClick()
        assertEquals("package:org.example.vacuum", Shadows.shadowOf(app).nextStartedActivity.dataString)
        onPhone("aa", 3)
        compose.waitUntilAtLeastOneExists(hasText("higher version number", substring = true), 90_000)
        onPhone("aa", 1)
        compose.waitUntilDoesNotExist(button, 90_000)

        // Only Android knows other reasons. They stay until the next attempt.
        fun answer(status: Int, message: String) = ApkInstallResultReceiver().onReceive(
            app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, status).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
                .putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, "org.example.vacuum"),
        )
        answer(PackageInstaller.STATUS_FAILURE_CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package signatures do not match newer version; ignoring!")
        compose.waitUntilAtLeastOneExists(button, 90_000)
        answer(PackageInstaller.STATUS_FAILURE_STORAGE, "")
        compose.waitUntilAtLeastOneExists(hasText("There is not enough free storage on this phone."), 90_000)
        answer(PackageInstaller.STATUS_SUCCESS, "")
        compose.waitUntilDoesNotExist(hasText("There is not enough free storage on this phone."), 90_000)
    }
}
