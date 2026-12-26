package de.fgna.pocketdev

import android.Manifest
import android.content.Context
import android.os.Looper
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SecureSecretStore
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.transfer.FileTransferViewModel
import de.fgna.pocketdev.workflow.StageStatus
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Two real SSH servers: work, credentials and files must never end up on the wrong one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ServersTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 90_000_000_000
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    private fun PocketDevViewModel.finish(tab: String) = await("command in $tab: ${state.value.sessions[tab]}") {
        state.value.sessions.getValue(tab).command.let { !it.running && (it.exitCode != null || it.connectionError != null) }
    }

    private fun withTwoServers(block: (LocalSshd, LocalSshd, PocketDevViewModel) -> Unit) = LocalSshd().use { first ->
        LocalSshd().use { second ->
            SshProfileRepository(app).save(first.profile.copy(name = "first"), first.clientKey)
            SshProfileRepository(app).save(second.profile.copy(id = "two", name = "second"), second.clientKey)
            for ((sshd, id) in listOf(first to "default", second to "two")) {
                val folder = File(sshd.home, "app").apply { mkdirs() }
                File(sshd.home, "who").writeText(id)
                ProjectConfigRepository(app).upsert(
                    ProjectConfig("app-$id", folder.path, "", "mkdir -p build/outputs/apk; cp ~/who build/outputs/apk/app.apk", id = "p-$id", serverId = id),
                )
            }
            val vm = PocketDevViewModel(app, openedTabs(app))
            vm.selectTab("p-default")
            await("connection") { vm.state.value.sshStatus.state == CheckState.OK }
            block(first, second, vm)
        }
    }

    @Test fun theOnlyServerOfOlderVersionsKeepsWorking() {
        app.getSharedPreferences("pocketdev-profile", Context.MODE_PRIVATE).edit()
            .putString("host", "dev").putInt("port", 2222).putString("username", "me").putString("hostKeySha256", "SHA256:x")
            .putString("authMode", "PRIVATE_KEY").putBoolean("loginShell", false).commit()
        SecureSecretStore(app).put("ssh-auth-secret", "key")
        val row = listOf("one", "app", "/srv/app", "t", "b", "", "android-gradle", "", "", "", "", "GitHub", "")
        app.getSharedPreferences("pocketdev-projects", Context.MODE_PRIVATE).edit().putBoolean("legacyMigrated", true)
            .putString("projects.v1", row.joinToString("|") { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) }).commit()
        val old = SshProfile("dev", 2222, "me", "SHA256:x", AuthMode.PRIVATE_KEY, false)
        val repository = SshProfileRepository(app)
        assertEquals(listOf(old), repository.load().servers)
        assertEquals("default", repository.load().selectedId)
        assertEquals("default", ProjectConfigRepository(app).load().projects.single().serverId)
        // The first change stores the list; nothing may get lost with it.
        repository.save(SshProfile("other", username = "you", id = "two"), "secret")
        assertEquals(old, SshProfileRepository(app).find("default"))
        assertEquals("default", repository.load().selectedId)
        assertEquals("key", repository.loadSecret("default"))
        assertEquals("secret", repository.loadSecret("two"))
        repository.remove("default")
        assertNull(repository.loadSecret("default"))
        assertEquals("two", repository.load().selectedId)
        repository.remove("two")
        assertEquals(emptyList<SshProfile>(), SshProfileRepository(app).load().servers)
    }

    /** #296 */
    @Test fun aNewKeyReplacesTheStoredSignInOnlyIfItWorks() = LocalSshd().use { sshd ->
        val repository = SshProfileRepository(app)
        repository.save(sshd.profile, sshd.clientKey)
        val vm = PocketDevViewModel(app, openedTabs(app))
        fun create(): ServiceStatus {
            vm.createKey("default")
            await("the key") { vm.state.value.newKeys.getValue("default").state != CheckState.CHECKING }
            return vm.state.value.newKeys.getValue("default")
        }
        // This server does not read the usual file.
        assertEquals(CheckState.FAILED, create().state)
        assertEquals(sshd.clientKey, repository.loadSecret("default"))
        File(sshd.home, ".ssh/authorized_keys").apply { delete(); java.nio.file.Files.createSymbolicLink(toPath(), File(sshd.home.parentFile, "authorized").toPath()) }
        assertEquals(CheckState.OK, create().state)
        val stored = repository.loadSecret("default")!!
        assertNotEquals(sshd.clientKey, stored)
        assertEquals(sshd.profile, repository.find("default"))
        await("connection") { vm.state.value.sshStatus.state == CheckState.OK }
        assertFalse(stored.lines()[1] in app.getSharedPreferences("pocketdev-profile", Context.MODE_PRIVATE).all.toString())
        // Without a stored secret nothing is attempted.
        SecureSecretStore(app).remove("ssh-auth-secret")
        assertTrue(create().detail!!.contains("could not load"))
    }

    @Test fun testConnectionVerifiesDraftAndSaveKeepsThePrivateKey() = LocalSshd().use { sshd ->
        val repository = SshProfileRepository(app)
        val vm = PocketDevViewModel(app, openedTabs(app))
        val pastedKey = sshd.clientKey.trimEnd().replace("\n", "\r\n")
        vm.openEditor(null)
        vm.updateEditor {
            it.copy(
                host = sshd.profile.host, port = sshd.profile.port.toString(), username = sshd.profile.username,
                authMode = AuthMode.PRIVATE_KEY, secret = "not a key",
            )
        }
        vm.testEditor()
        await("draft fingerprint") { vm.state.value.editorPendingFingerprint != null }
        assertEquals(sshd.profile.hostKeySha256, vm.state.value.editorPendingFingerprint)
        assertTrue(repository.load().servers.isEmpty())

        vm.trustEditorFingerprint()
        await("draft failure") { vm.state.value.editorTestStatus?.state == CheckState.FAILED }
        assertTrue(vm.state.value.editorTestStatus?.detail.orEmpty().contains("private key could not be read"))
        assertTrue(repository.load().servers.isEmpty())
        assertNull(repository.loadSecret(sshd.profile.id))

        vm.updateEditor { it.copy(secret = pastedKey) }
        assertNull(vm.state.value.editorTestStatus)
        vm.testEditor()
        await("draft success") { vm.state.value.editorTestStatus?.state == CheckState.OK }
        assertEquals(sshd.clientFingerprint(), vm.state.value.editorTestStatus?.publicKeyFingerprint)
        assertTrue(vm.state.value.editorTestStatus?.detail.orEmpty().contains("entered here"))
        assertTrue(repository.load().servers.isEmpty())
        assertTrue(vm.saveEditor())
        assertEquals(sshd.profile.hostKeySha256, repository.find(sshd.profile.id)?.hostKeySha256)
        assertEquals(pastedKey, repository.loadSecret(sshd.profile.id))
        assertFalse(app.getSharedPreferences("pocketdev-secrets", Context.MODE_PRIVATE).all.toString().contains("BEGIN OPENSSH"))

        val reopened = PocketDevViewModel(app, openedTabs(app))
        reopened.openEditor(sshd.profile.id)
        assertTrue(reopened.state.value.keepsStoredSecret)
        assertTrue(reopened.state.value.editor.secret.isEmpty())
        reopened.testEditor()
        await("saved key authentication") { reopened.state.value.editorTestStatus?.state == CheckState.OK }
        assertEquals(sshd.clientFingerprint(), reopened.state.value.editorTestStatus?.publicKeyFingerprint)
        assertTrue(reopened.state.value.editorTestStatus?.detail.orEmpty().contains("saved private key"))

        // A regular check must load the key belonging to the persisted profile, too.
        reopened.updateEditor { it.copy(username = "nonexistent-user") }
        assertTrue(reopened.saveEditor())
        await("saved key rejection") { reopened.state.value.connection(sshd.profile.id).sshStatus.state == CheckState.FAILED }
        val failed = reopened.state.value.connection(sshd.profile.id).sshStatus
        assertEquals(sshd.clientFingerprint(), failed.publicKeyFingerprint)
        assertTrue(failed.detail.orEmpty().contains("saved private key"))
    }

    @Test fun everyTabUsesTheServerOfItsProject() = withTwoServers { first, second, vm ->
        vm.setCommand("sleep 1; cat ~/who")
        vm.runCommand()
        // Changing the tab and the selected server must not redirect the command between its two connections.
        vm.selectTab("p-two")
        vm.selectServer("two")
        vm.setCommand("cat ~/who; cd ..")
        vm.runCommand()
        vm.finish("p-two")
        vm.finish("p-default")
        assertEquals("two", vm.state.value.sessions.getValue("p-two").command.stdout.trim())
        assertEquals("default", vm.state.value.sessions.getValue("p-default").command.stdout.trim())
        assertEquals(second.home.path, vm.state.value.currentWorkingDirectory)
        assertEquals("second", vm.state.value.profile?.name)
        await("status") { vm.state.value.connection("two").sshStatus.state == CheckState.OK }

        vm.getApk()
        vm.selectTab("p-default")
        await("APK") { vm.state.value.sessions.getValue("p-two").let { it.workflow?.ready == true && !it.artifact.downloading } }
        assertEquals("two", File(vm.state.value.sessions.getValue("p-two").artifact.localPath!!).readText())
        assertFalse(File(first.home, "app/build").exists())

        // A project that moves to the other server brings neither folder, branch nor APK along.
        vm.selectTab("p-two")
        vm.openProjectEditor()
        vm.updateProjectEditor { it.copy(serverId = "default", remotePath = "${first.home}/app") }
        vm.saveProjectEditor()
        val moved = vm.state.value.sessions.getValue("p-two")
        assertEquals("${first.home}/app", moved.workingDirectory)
        assertNull(moved.artifact.localPath)
        assertNull(moved.workflow)
        assertEquals("first", vm.state.value.profile?.name)
        vm.getApk()
        await("APK") { vm.state.value.workflow?.running == false && !vm.state.value.command.running && !vm.state.value.artifact.downloading }
        assertEquals(StageStatus.PASSED, vm.state.value.workflow!!.stages[2].status)
        assertEquals("default", File(vm.state.value.artifact.localPath!!).readText())
    }

    @Test fun serversAreAddedAndRemovedSafely() = withTwoServers { first, second, vm ->
        assertTrue(vm.removeServer("two")!!.contains("app-two"))
        assertEquals(2, SshProfileRepository(app).load().servers.size)
        // A failing sign-in on the new server says nothing about the others.
        vm.openEditor(null)
        assertFalse(vm.state.value.keepsStoredSecret)
        vm.updateEditor { it.copy(name = "third", host = "127.0.0.1", port = second.profile.port.toString(), username = second.profile.username) }
        assertFalse(vm.saveEditor())
        vm.updateEditor { it.copy(secret = "wrong") }
        assertTrue(vm.saveEditor())
        val third = vm.state.value.servers.last()
        assertEquals("third", third.name)
        assertEquals("a known host is confirmed again for a new entry", "", third.hostKeySha256)
        await("question") { vm.state.value.pendingHostKeyServer?.id == third.id }
        vm.trustPendingHostKey()
        await("refusal") { vm.state.value.connection(third.id).sshStatus.state == CheckState.FAILED }
        assertEquals(CheckState.OK, vm.state.value.connection("default").sshStatus.state)
        assertEquals(first.clientKey, SshProfileRepository(app).loadSecret("default"))
        assertEquals("default", vm.state.value.selectedServerId)
        vm.selectServer(third.id)
        assertNull(vm.removeServer(third.id))
        assertNull(SshProfileRepository(app).loadSecret(third.id))
        assertEquals("default", vm.state.value.selectedServerId)

        // Another account must not take over running work.
        vm.setCommand("sleep 30")
        vm.runCommand()
        vm.openEditor("default")
        vm.updateEditor { it.copy(username = "somebody") }
        assertFalse(vm.saveEditor())
        assertEquals(first.profile.username, vm.state.value.servers.first().username)
        await("start") { vm.state.value.command.startedAtMs != null }
        val stopped = java.util.concurrent.CompletableFuture.supplyAsync { kotlinx.coroutines.runBlocking { vm.stopCommand("p-default") } }
        vm.finish("p-default")
        assertTrue(stopped.get(5, TimeUnit.SECONDS))
        assertTrue(vm.saveEditor())
        assertNotNull(vm.state.value.servers.first { it.id == "two" })
    }

    @Test fun terminalsStayOnTheirServer() = withTwoServers { first, second, vm ->
        val terminals = listOf(SshProfileRepository(app).find("default")!! to first, SshProfileRepository(app).find("two")!! to second)
            .map { (server, sshd) -> TerminalController(app, kotlinx.coroutines.MainScope()).apply { start(server, sshd.home.path) } }
        fun text(terminal: TerminalController) = terminal.state.value.output.replace("\n", "")
        terminals.forEachIndexed { index, terminal ->
            await("terminal $index: ${terminal.state.value}") { text(terminal).isNotBlank() }
            terminal.sendLine("echo on-${'$'}(cat ~/who)-in-${'$'}(pwd)")
        }
        await("answers") { text(terminals[0]).contains("on-default-in-${first.home}") && text(terminals[1]).contains("on-two-in-${second.home}") }
        terminals.forEach { it.close() }
        assertTrue(vm.removeServer("two")!!.contains("app-two"))
    }

    @Test fun leftoversOfRemovedFeaturesDisappear() {
        app.getSharedPreferences("pocketdev-agents", android.content.Context.MODE_PRIVATE).edit().putString("agents.v1", "{}").commit()
        val resolver = app.contentResolver
        val read = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        val model = android.net.Uri.parse("content://files/document/model.gguf")
        val folder = android.net.Uri.parse("content://files/tree/transfer")
        for (uri in listOf(model, folder)) resolver.takePersistableUriPermission(uri, read)
        PocketDevViewModel(app, openedTabs(app))
        assertTrue(app.getSharedPreferences("pocketdev-agents", android.content.Context.MODE_PRIVATE).all.isEmpty())
        assertEquals(listOf(folder), resolver.persistedUriPermissions.map { it.uri })
    }

    @Test fun filesShowOneServerAtATime() = withTwoServers { first, second, _ ->
        for (sshd in listOf(first, second)) File(sshd.home, "share").apply { mkdirs() }.resolve("same.txt").writeText("x")
        val vm = FileTransferViewModel(app)
        fun finish() = await("transfer ${vm.state.value}") { !vm.state.value.busy }
        vm.setServerPath("${first.home}/share")
        vm.saveServerPath()
        finish()
        vm.toggleServerFile("same.txt")
        vm.selectServer("two")
        assertTrue(vm.state.value.serverFiles.isEmpty() && vm.state.value.selectedServerFiles.isEmpty())
        finish()
        vm.setServerPath("${second.home}/share")
        vm.saveServerPath()
        finish()
        vm.deleteServerFile("same.txt")
        finish()
        assertFalse(File(second.home, "share/same.txt").exists())
        assertTrue(File(first.home, "share/same.txt").exists())
        // Both the choice and the folder of each server are remembered.
        val restarted = FileTransferViewModel(app)
        assertEquals("two" to "${second.home}/share", restarted.state.value.let { it.serverId to it.serverPath })
        restarted.selectServer("default")
        assertEquals("${first.home}/share", restarted.state.value.serverPath)
        await("list") { !restarted.state.value.busy }
        // An edited server is a different place; its old list must not be used for deleting.
        SshProfileRepository(app).save(second.profile.copy(name = "first"), second.clientKey)
        restarted.deleteServerFile("same.txt")
        await("refusal") { !restarted.state.value.busy }
        assertEquals("The server was changed. Refresh first.", restarted.state.value.error)
        assertTrue(File(first.home, "share/same.txt").exists())
    }
}
