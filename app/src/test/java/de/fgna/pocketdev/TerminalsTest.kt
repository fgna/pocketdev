package de.fgna.pocketdev

import android.os.Looper
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ssh.ShellActivity
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun aLatePromptCannotReviveADisconnectedTerminal() {
        val active = PtyTerminalState(session = 7L, running = true)
        val stopped = active.copy(running = false)
        val reconnected = active.copy(session = 8L)
        assertTrue(active.acceptsOutput(7L))
        assertFalse(stopped.acceptsOutput(7L))
        assertFalse(reconnected.acceptsOutput(7L))
        assertTrue(reconnected.acceptsOutput(8L))
    }

    @Test fun aPreparedCommandDoesNotRunOrReplaceAnExistingDraft() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        val place = TerminalPlace("feature", "app", sshd.profile, folder(sshd, "project"))
        vm.show(place)
        val original = vm.state.value.selected!!
        original.controller.draft.value = "unsent"
        try {
            vm.add(place, "touch sent")
            val prepared = vm.state.value.selected!!
            assertEquals("The command is for this project", "app", prepared.title)
            assertTrue(prepared.preview.value)
            assertEquals("touch sent", prepared.controller.draft.value)
            assertEquals("unsent", original.controller.draft.value)
            prepared.type("pwd; echo ready")
            prepared.shows(sshd.home.path)
            prepared.shows("ready")
            assertFalse(File(place.directory, "sent").exists())
            assertFalse(File(sshd.home, "sent").exists())
            assertFalse("touch sent" in prepared.controller.state.value.output)
        } finally {
            vm.state.value.open.forEach { vm.close(it.id) }
        }
    }

    @Test fun terminalsRunSideBySide() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        val one = TerminalPlace("tab1", "app", sshd.profile, folder(sshd, "one"))
        vm.show(one)
        val first = vm.state.value.selected!!
        first.type("cd '${one.directory}'; x=first; pwd")
        first.shows(one.directory)
        // The same tab leads back to its terminal, another tab has its own.
        vm.show(one)
        assertEquals(listOf(first), vm.state.value.open)
        vm.show(TerminalPlace("tab2", "app", sshd.profile, folder(sshd, "two")))
        val second = vm.state.value.selected!!
        assertEquals(listOf("Terminal", "Terminal 2"), vm.state.value.open.map { it.title })
        vm.onScreen(second.id)
        second.type("echo \"[@x]\"; pwd".replace("@", "$"))
        second.shows("[]")
        second.shows("\n${sshd.home}\n")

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

    /** #321: a project path is never a terminal startup directory, on any server. */
    @Test fun newTerminalsStartAtHomeRegardlessOfProjectPath() = LocalSshd().use { first ->
        LocalSshd().use { second ->
            val other = second.profile.copy(id = "two")
            SshProfileRepository(app).save(first.profile, first.clientKey)
            SshProfileRepository(app).save(other, second.clientKey)
            val vm = TerminalsViewModel(app)
            fun atHome(terminal: OpenTerminal, home: File) {
                terminal.reports(ShellActivity.READY)
                terminal.type("pwd; echo cwd-\"\"done")
                terminal.shows("cwd-done")
                assertTrue(terminal.controller.state.value.output, "\n$home\n" in terminal.controller.state.value.output)
                assertEquals("~", terminal.place.directory)
                val output = terminal.controller.state.value.output
                for (internal in listOf("7203;", "PROMPT_COMMAND", "__pd", "sh -c", "cd ||")) {
                    assertFalse(output, internal in output)
                }
                assertEquals(null, terminal.controller.state.value.error)
            }
            try {
                val project = folder(first, "valid project")
                val place = TerminalPlace("project", "app", first.profile, project)
                vm.show(place)
                val original = vm.state.value.selected!!
                atHome(original, first.home)
                original.type("cd '$project'; pwd")
                original.shows("\n$project\n")
                original.reports(ShellActivity.READY)

                vm.add()
                atHome(vm.state.value.selected!!, first.home)
                vm.add(place.copy(directory = first.home.path + "/missing"))
                atHome(vm.state.value.selected!!, first.home)
                vm.add(place.copy(tabId = "other", profile = other, directory = project))
                atHome(vm.state.value.selected!!, second.home)
                vm.add(place.copy(directory = second.home.path))
                atHome(vm.state.value.selected!!, first.home)

                // Returning to a live terminal does not reset a directory chosen by the user.
                vm.select(original.id)
                vm.show(place.copy(directory = first.home.path + "/missing"))
                assertEquals(original.id, vm.state.value.selectedId)
                original.type("printf 'still:%s\\n' \"\$PWD\"")
                original.shows("still:$project")
            } finally {
                vm.state.value.open.forEach { vm.close(it.id) }
            }
        }
    }

    @Test fun terminalStartsInTheChosenShell() {
        assumeTrue("fish is not installed", File("/usr/bin/fish").canExecute())
        LocalSshd().use { sshd ->
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            fun open(fish: Boolean, directory: String) = vm.add(TerminalPlace("t", "app", sshd.profile.copy(fish = fish), directory)).let { vm.state.value.selected!! }
            val directory = folder(sshd, "it's one")
            open(true, directory).run { type("echo v(count @FISH_VERSION); pwd".replace("@", "$")); shows("v1"); shows("\n${sshd.home}\n") }
            open(false, directory).run { type("echo \"v@{FISH_VERSION:-none}\"; pwd".replace("@", "$")); shows("vnone"); shows("\n${sshd.home}\n") }
            for (fish in listOf(true, false)) open(fish, sshd.home.path + "/gone").run {
                reports(ShellActivity.READY)
                type("pwd")
                shows("\n${sshd.home}\n")
                assertTrue(controller.state.value.running)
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

    private fun OpenTerminal.reports(activity: ShellActivity) =
        await({ "waiting for $activity: ${controller.state.value}" }) { controller.state.value.activity == activity }

    /** #203: the state comes from the shell, so silence, output and input make no difference. */
    @Test fun shellReportsItsForegroundCommand() {
        val shells = listOf("bash", "zsh", "fish").filter { File("/usr/bin/$it").canExecute() }
        assumeTrue("no supported shell is installed", shells.isNotEmpty())
        for (shell in shells) LocalSshd(options = "ForceCommand $shell -l").use { sshd ->
            // Without it zsh asks new users how to set itself up.
            File(sshd.home, ".zshrc").writeText("")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            fun open(name: String) = vm.add(TerminalPlace(name, name, sshd.profile, sshd.home.path)).let { vm.state.value.selected!! }
            val terminal = open("one")
            val other = open("two")
            terminal.reports(ShellActivity.READY)
            other.reports(ShellActivity.READY)
            assertFalse("the setup stays hidden", "__pd" in terminal.controller.state.value.output || "PROMPT_COMMAND" in terminal.controller.state.value.output)

            // A silent command, ended by Ctrl-C.
            terminal.type("sleep 60")
            terminal.reports(ShellActivity.RUNNING)
            repeat(25) { Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(20) }
            assertEquals(shell, ShellActivity.RUNNING, terminal.controller.state.value.activity)
            assertEquals("another terminal is not affected", ShellActivity.READY, other.controller.state.value.activity)
            terminal.controller.interrupt()
            terminal.reports(ShellActivity.READY)

            // A multi-line command that completes.
            val n = "$" + "n"
            terminal.type(if (shell == "fish") "for n in 1 2\nsleep 0.3\necho m-$n\nend" else "for n in 1 2; do\nsleep 0.3\necho m-$n\ndone")
            terminal.reports(ShellActivity.RUNNING)
            terminal.reports(ShellActivity.READY)
            terminal.shows("m-2")

            // A masked question.
            terminal.type("sh -c 'stty -echo; printf \"Password: \"; read x; stty echo; echo; echo got-@{#x}'".replace("@", "$"))
            // Both at once: while the shell echoes the command, its text can look like the question for a moment.
            await({ terminal.controller.state.value }) { terminal.controller.state.value.let { it.secretPrompt && it.activity == ShellActivity.RUNNING } }
            terminal.type("hunter2")
            terminal.reports(ShellActivity.READY)
            terminal.shows("got-7")
            assertFalse("hunter2" in terminal.controller.state.value.output)

            // Neither running nor ready once the connection is gone; a new session starts over.
            terminal.type("sleep 60")
            terminal.reports(ShellActivity.RUNNING)
            sshd.dropConnections()
            for (lost in listOf(terminal, other)) {
                await({ lost.controller.state.value }) { !lost.controller.state.value.running }
                assertEquals(shell, ShellActivity.UNKNOWN, lost.controller.state.value.activity)
            }
            terminal.controller.reconnect()
            terminal.reports(ShellActivity.READY)
            vm.state.value.open.forEach { vm.close(it.id) }
            assertEquals(ShellActivity.UNKNOWN, terminal.controller.state.value.activity)
        }
    }

    /** #271: Android can miss a lost connection, so the first failed input ends the terminal and offers a new one. */
    @Test fun failedInputLeadsToANewConnection() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val vm = TerminalsViewModel(app)
        val directory = folder(sshd, "app")
        vm.add(TerminalPlace("t", "app", sshd.profile, directory))
        val terminal = vm.state.value.selected!!
        val controller = terminal.controller
        terminal.reports(ShellActivity.READY)
        terminal.type("cd '$directory'; echo earlier; x=old")
        terminal.shows("earlier")
        terminal.reports(ShellActivity.READY)
        val session = TerminalController::class.java.getDeclaredField("session").apply { isAccessible = true }.get(controller)!!
        session.javaClass.getDeclaredField("input").apply { isAccessible = true }.set(session, object : java.io.OutputStream() {
            override fun write(b: Int) = throw java.io.IOException("Broken pipe")
        })
        controller.draft.value = "touch sent"
        var sent = false
        controller.sendLine("touch sent") { sent = true }
        await({ controller.state.value }) { !controller.state.value.running }
        assertFalse(sent)
        assertTrue(controller.state.value.error!!, "Reconnect" in controller.state.value.error!!)
        assertEquals(ShellActivity.UNKNOWN, controller.state.value.activity)

        controller.reconnect()
        terminal.reports(ShellActivity.READY)
        assertEquals(null, controller.state.value.error)
        assertTrue(controller.state.value.output, "earlier" in controller.state.value.output)
        assertEquals("touch sent", controller.draft.value)
        terminal.type("echo \"[@x]\"; pwd; cd '$directory'; ls | wc -l".replace("@", "$"))
        terminal.shows("[]\n${sshd.home}\n0")
        vm.close(terminal.id)
    }

    /** #248: a tab typed into a shell asks for a completion, a pasted one is text. */
    @Test fun pastedTextArrivesUnchanged() {
        val shells = listOf("bash", "zsh", "fish").filter { File("/usr/bin/$it").canExecute() }
        assumeTrue("no supported shell is installed", shells.isNotEmpty())
        for (shell in shells) LocalSshd(options = "ForceCommand $shell -l").use { sshd ->
            File(sshd.home, ".zshrc").writeText("")
            // The shell reports its prompt a moment before it asks for marked pastes.
            File(sshd.home, ".bash_profile").writeText("PS1='@(sleep 0.3)# '\n".replace("@", "$"))
            // Like a Bash that is older than 5.1.
            File(sshd.home, ".inputrc").writeText("set enable-bracketed-paste off\n")
            // Every name starts with a dot, so completing nothing at all gives one.
            val folder = File(sshd.home, "server").apply { mkdirs() }
            for (name in listOf(".root", ".rules")) File(folder, name).writeText("")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            vm.add(TerminalPlace("t", "app", sshd.profile, folder.path))
            val terminal = vm.state.value.selected!!
            terminal.reports(ShellActivity.READY)
            terminal.type("cd '${folder.path}'")
            terminal.reports(ShellActivity.READY)
            val config = "example.org {\n\troot * /srv\n\t\tfile_server\n}\n"
            // fish has no heredocs.
            terminal.type(if (shell == "fish") "printf %s '$config' > ../Caddyfile; echo do\"\"ne" else "cat > ../Caddyfile <<'EOF'\n${config}EOF\necho do\"\"ne")
            terminal.shows("done")
            assertEquals(shell, config, File(sshd.home, "Caddyfile").readText())

            // The Tab key still completes, and one line is still submitted.
            terminal.controller.send("echo x > .ro\t")
            terminal.shows(".root")
            terminal.controller.sendLine("")
            await({ terminal.controller.state.value }) { File(folder, ".root").readText() == "x\n" }
            vm.close(terminal.id)
        }
    }

    /** #238: typing straight into the shell. */
    @Test fun liveTypingReachesTheShell() {
        val shells = listOf("bash", "zsh", "fish").filter { File("/usr/bin/$it").canExecute() }
        assumeTrue("no supported shell is installed", shells.isNotEmpty())
        for (shell in shells) LocalSshd(options = "ForceCommand $shell -l").use { sshd ->
            File(sshd.home, ".zshrc").writeText("")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            vm.add(TerminalPlace("t", "app", sshd.profile, sshd.home.path))
            val terminal = vm.state.value.selected!!
            val live = terminal.controller
            terminal.reports(ShellActivity.READY)
            // Text that only looks like a question for a secret.
            "echo 'fix token:".forEach { live.typeLive(it.toString()) }
            terminal.shows("fix token:")
            assertFalse(shell, live.state.value.secretPrompt)
            live.typeLive(" done' > typed")
            live.sendLive("\r")
            await({ live.state.value }) { File(sshd.home, "typed").takeIf(File::exists)?.readText() == "fix token: done\n" }
            // Two pasted commands stay two, and wait for Enter.
            live.typeLive("echo one > a\necho two > b")
            terminal.shows("two > b")
            live.sendLive("\r")
            await({ live.state.value }) { File(sshd.home, "b").takeIf(File::exists)?.readText() == "two\n" }
            assertEquals(shell, "one\n", File(sshd.home, "a").readText())

            // A real question gets nothing that was typed, unless it is none after all.
            live.sendLive(if (shell == "fish") "printf 'Token: '; cat\r" else "printf 'Token: '; cat; :\r")
            await({ live.state.value }) { live.state.value.secretPrompt }
            live.typeLive("lost")
            repeat(20) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
            live.continueTyping()
            live.typeLive("kept")
            terminal.shows("Token: kept")
            assertFalse(live.state.value.secretPrompt)
            assertFalse("lost" in live.state.value.output)
            live.sendLive("\u0003")
            terminal.reports(ShellActivity.READY)
            vm.close(terminal.id)
        }
    }

    @Test fun fishChosenForTheTerminalReportsToo() {
        assumeTrue("fish is not installed", File("/usr/bin/fish").canExecute())
        LocalSshd().use { sshd ->
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            vm.add(TerminalPlace("t", "app", sshd.profile.copy(fish = true), sshd.home.path))
            vm.state.value.selected!!.run {
                reports(ShellActivity.READY)
                type("sleep 60")
                reports(ShellActivity.RUNNING)
                controller.interrupt()
                reports(ShellActivity.READY)
                vm.close(id)
            }
        }
    }

    @Test fun aShellWithoutHooksIsNeverCalledReady() {
        assumeTrue("dash is not installed", File("/usr/bin/dash").canExecute())
        LocalSshd(options = "ForceCommand dash -i").use { sshd ->
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val vm = TerminalsViewModel(app)
            vm.add(TerminalPlace("t", "app", sshd.profile, sshd.home.path))
            vm.state.value.selected!!.run {
                type("echo \"it works @((6*7))\"".replace("@", "$"))
                shows("it works 42")
                assertEquals(ShellActivity.UNKNOWN, controller.state.value.activity)
                vm.close(id)
            }
        }
    }

    private fun folder(sshd: LocalSshd, name: String) = File(sshd.home, name).apply { mkdirs() }.path
}
