package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.workflow.ApkCheckpoint
import de.fgna.pocketdev.workflow.ApkStage
import de.fgna.pocketdev.workflow.apkIdentity
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ApkRecoveryStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val profile = SshProfile("server.example.org", username = "developer", hostKeySha256 = "pinned")
    private val project = ProjectConfig("app", "/srv/app", "test", "build")

    @Test fun recreationRetainsOnlyIdentityAndNeverCommandsOutputOrInteractiveSecrets() {
        val store = ApkRecoveryStore(app)
        val job = ApkCheckpoint(UUID.randomUUID().toString(), ApkStage.BUILD, "", apkIdentity("build with a private argument"),
            "source hash", "tools hash", true, mapOf("app.apk" to "sha256"), answeredPrompts = 2, beforeWritten = mapOf("app.apk" to "1700000000.5"))
        val saved = ApkRecovery(ApkRecoveryStore.place(profile, project), apkIdentity("configuration"), job)
        store.save(project.id, saved)
        assertEquals(saved, ApkRecoveryStore(app).load()[project.id])
        val disk = app.getSharedPreferences("pocketdev-apk-recovery", Context.MODE_PRIVATE).all.toString()
        for (text in listOf("private argument", "password", "stdout", "stderr", "secret")) assertFalse(disk.contains(text))
        store.save(project.id, null)
        assertTrue(ApkRecoveryStore(app).load().isEmpty())
    }

    @Test fun accountServerPinProjectAndDirectoryEachHaveTheirOwnIdentity() {
        val original = ApkRecoveryStore.place(profile, project)
        for (other in listOf(profile.copy(host = "other.example.org"), profile.copy(username = "other"), profile.copy(port = 2222),
            profile.copy(hostKeySha256 = "other pin"), profile.copy(id = "other"))) {
            assertNotEquals(original, ApkRecoveryStore.place(other, project))
        }
        assertNotEquals(original, ApkRecoveryStore.place(profile, project.copy(id = "other")))
        assertNotEquals(original, ApkRecoveryStore.place(profile, project.copy(remotePath = "/srv/other")))
    }

    @Test fun absentMetadataDoesNotOfferRecoveryAndCorruptMetadataIsClearlyUnavailable() {
        val store = ApkRecoveryStore(app)
        assertTrue(store.load().isEmpty())
        app.getSharedPreferences("pocketdev-apk-recovery", Context.MODE_PRIVATE).edit().putString(project.id, "broken").commit()
        val broken = ApkRecoveryStore(app).load().getValue(project.id)
        assertNull(broken.checkpoint)
        assertTrue(broken.message.contains("unavailable"))
        assertEquals("Dismiss recovery", broken.action)
    }
}
