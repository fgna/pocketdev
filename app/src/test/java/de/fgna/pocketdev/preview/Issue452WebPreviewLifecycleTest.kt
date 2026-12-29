package de.fgna.pocketdev.preview

import android.app.Application
import android.content.Intent
import android.os.Build
import android.content.pm.ServiceInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class Issue452WebPreviewLifecycleTest {
    private fun await(phase: PreviewPhase): WebPreviewState {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < deadline) {
            val state = WebPreviewService.state.value
            if (state.phase == phase) return state
            Thread.sleep(25)
        }
        error("Expected $phase, got ${WebPreviewService.state.value}")
    }

    @Test fun foregroundOwnershipSurvivesBrowserSwitchAndEndsWithService() = foregroundOwnership(35)

    @Test fun legacyForegroundStartStillSupportsLivePreview() = foregroundOwnership(26)

    private fun foregroundOwnership(sdk: Int) = LocalSshd().use { sshd ->
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(sshd.home, "site").apply { mkdirs() }
        File(root, "index.html").writeText("in the browser")
        WebPreviewService.start(app, "project-a", "Weather", sshd.profile.copy(id = "server-a"), sshd.clientKey, WebPreviewTarget.Static(root.path))
        val intent = shadowOf(app).nextStartedService
        assertNotNull(intent)
        assertNull("no credentials in Intent", intent.extras)
        val service = Robolectric.buildService(WebPreviewService::class.java, intent).create()
        try {
            // Exercise the version guard in the cached SDK 35 sandbox, then restore the
            // framework's version before Activity and HTTP work. No extra SDK download.
            val originalSdk = Build.VERSION.SDK_INT
            try {
                org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
                service.get().onStartCommand(intent, 0, 1)
            } finally {
                org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdk)
            }
            assertEquals(if (sdk >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0, service.get().foregroundServiceType)
            val ready = await(PreviewPhase.READY)
            assertEquals("project-a", ready.projectId)
            assertEquals("server-a", ready.serverId)
            assertNotNull(shadowOf(service.get()).lastForegroundNotification)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activity.pause().stop().destroy()
            assertEquals("in the browser", URL(ready.browserUrl!!).readText())
            // Another project's/profile's request cannot replace the active connection.
            WebPreviewService.start(app, "project-b", "Other", sshd.profile.copy(id = "server-b", hostKeySha256 = "SHA256:wrong"), "wrong", WebPreviewTarget.Static(root.path))
            assertEquals(ready, WebPreviewService.state.value)
            service.get().onTaskRemoved(Intent())
            await(PreviewPhase.STOPPED)
            assertTrue(runCatching { URL(ready.browserUrl!!).readText() }.isFailure)
        } finally {
            service.destroy()
            await(PreviewPhase.STOPPED)
        }
    }
    @Test fun serviceTerminationAndAndroidTimeoutReleaseThePreview() = LocalSshd().use { sshd ->
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(sshd.home, "site").apply { mkdirs() }
        File(root, "index.html").writeText("ok")
        for (timeout in listOf(false, true)) {
            WebPreviewService.start(app, "project", "Weather", sshd.profile, sshd.clientKey, WebPreviewTarget.Static(root.path))
            val intent = shadowOf(app).nextStartedService
            val service = Robolectric.buildService(WebPreviewService::class.java, intent).create()
            service.get().onStartCommand(intent, 0, 1)
            val ready = await(PreviewPhase.READY)
            if (timeout) {
                service.get().onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                assertNull(await(PreviewPhase.FAILED).browserUrl)
                service.destroy()
            } else {
                service.destroy()
                assertNull(await(PreviewPhase.STOPPED).browserUrl)
            }
            assertTrue(runCatching { URL(ready.browserUrl!!).readText() }.isFailure)
        }
    }

}
