package de.fgna.pocketdev

import android.os.Looper
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Several terminals at once against a loopback SSH server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class TerminalsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() = FakeAndroidKeyStore.install()

    private fun await(what: () -> Any?, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 90_000_000_000
        while (!condition()) {
            assertTrue("timed out: ${what()}", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    private fun OpenTerminal.shows(text: String) = await({ controller.state.value }) { text in controller.state.value.output }
    private fun OpenTerminal.type(line: String) {
        await({ controller.state.value }) { controller.state.value.running && controller.state.value.output.isNotBlank() }
        var sent = false
        controller.sendLine(line) { sent = true }
        await({ controller.state.value }) { sent }
    }

    @Test fun terminalsRunSideBySide() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        val one = TerminalPlace("tab1", "app", sshd.profile, folder(sshd, "one"))
        vm.show(one)
        val first = vm.state.value.selected!!
        first.type("x=first; pwd")
        first.shows(one.directory)
        // The same tab leads back to its terminal, another tab has its own.
        vm.show(one)
        assertEquals(listOf(first), vm.state.value.open)
        vm.show(TerminalPlace("tab2", "app", sshd.profile, folder(sshd, "two")))
        val second = vm.state.value.selected!!
        assertEquals(listOf("app", "app 2"), vm.state.value.open.map { it.title })
        vm.onScreen(second.id)
        second.type("echo \"[@x]\"; pwd".replace("@", "$"))
        second.shows("[]")
        second.shows("/two")

        // Work goes on out of sight and is announced there only.
        await({ vm.state.value.news }) { first.controller.state.value.running }
        first.type("echo \"still @x\"".replace("@", "$"))
        first.shows("still first")
        await({ vm.state.value.news }) { vm.state.value.news == setOf(first.id) }
        vm.select(first.id)
        vm.onScreen(first.id)
        assertEquals(emptySet<Int>(), vm.state.value.news)

        // An ended terminal stays readable, and closing one leaves the other alone.
        vm.onScreen(null)
        first.type("exit")
        await({ first.controller.state.value }) { !first.controller.state.value.running }
        assertTrue("still first" in first.controller.state.value.output)
        assertTrue(second.controller.state.value.running)
        vm.close(first.id)
        assertEquals(second.id, vm.state.value.selectedId)
        assertEquals(emptySet<Int>(), vm.state.value.news)
        second.type("echo alive")
        second.shows("alive")

        repeat(TerminalsState.MAXIMUM) { vm.add() }
        assertEquals(TerminalsState.MAXIMUM, vm.state.value.open.size)
        assertEquals(TerminalsState.MAXIMUM, vm.state.value.open.map { it.title }.toSet().size)
        vm.state.value.open.forEach { vm.close(it.id) }
        assertEquals(TerminalsState(), vm.state.value)
    }

    @Test fun terminalStartsInTheChosenShell() {
        assumeTrue("fish is not installed", File("/usr/bin/fish").canExecute())
        LocalSshd().use { sshd ->
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            fun open(fish: Boolean, directory: String) = vm.add(TerminalPlace("t", "app", sshd.profile.copy(fish = fish), directory)).let { vm.state.value.selected!! }
            val directory = folder(sshd, "it's one")
            open(true, directory).run { type("echo v(count @FISH_VERSION); pwd".replace("@", "$")); shows("v1"); shows("it's one") }
            open(false, directory).run { type("echo \"v@{FISH_VERSION:-none}\"; pwd".replace("@", "$")); shows("vnone"); shows("it's one") }
            for (fish in listOf(true, false)) open(fish, sshd.home.path + "/gone").run {
                await({ controller.state.value }) { "unavailable" in controller.state.value.output && !controller.state.value.running }
            }
            vm.state.value.open.forEach { vm.close(it.id) }
        }
    }

    @Test fun aTerminalWorksNextToARunningCommand() = LocalSshd().use { sshd ->
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.POST_NOTIFICATIONS)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val workspace = PocketDevViewModel(app, androidx.lifecycle.SavedStateHandle())
        await({ workspace.state.value }) { workspace.state.value.terminalAvailable }
        workspace.setCommand("echo started; sleep 60; echo late")
        workspace.runCommand()
        await({ workspace.state.value }) { "started" in workspace.state.value.command.stdout }
        assertTrue(workspace.state.value.terminalAvailable)
        val terminals = TerminalsViewModel(app)
        terminals.show(TerminalPlace(SERVER_SESSION_ID, "server", sshd.profile, workspace.state.value.currentWorkingDirectory!!))
        val terminal = terminals.state.value.selected!!
        terminal.type("echo next to it")
        terminal.shows("next to it")
        assertTrue(workspace.state.value.command.running)
        val stopped = java.util.concurrent.CompletableFuture.supplyAsync { kotlinx.coroutines.runBlocking { workspace.stopCommand(SERVER_SESSION_ID) } }
        await({ workspace.state.value }) { !workspace.state.value.command.running }
        assertTrue(stopped.get(5, TimeUnit.SECONDS))
        terminal.type("echo still here")
        terminal.shows("still here")
        terminals.close(terminal.id)
    }

    private fun folder(sshd: LocalSshd, name: String) = File(sshd.home, name).apply { mkdirs() }.path
}
