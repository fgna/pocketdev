package de.fgna.pocketdev

import androidx.lifecycle.SavedStateHandle
import android.Manifest
import android.os.Looper
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.diagnostics.DiagnosticDraftBuilder
import de.fgna.pocketdev.project.ActionDefinition
import de.fgna.pocketdev.project.ActionProfileTemplates
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.ScriptApp
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ssh.SshjCommandExecutor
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

/** Uses every workspace function once against a loopback SSH server and checks what it does on the server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class WorkspaceFunctionsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun PocketDevViewModel.await(what: String, condition: (PocketDevState) -> Boolean) {
        val deadline = System.nanoTime() + 90_000_000_000
        while (!condition(state.value)) {
            assertTrue("timed out waiting for $what: ${state.value}", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    private fun git(directory: File, vararg arguments: String): String {
        val process = ProcessBuilder("git", "-C", directory.path, "-c", "user.name=t", "-c", "user.email=t@example.org", *arguments)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
        return output.trim()
    }

    /** A repository below the server's home that Git finds in place of GitHub. */
    private fun publish(sshd: LocalSshd, repository: String): File {
        val origin = File(sshd.home, "remotes/$repository.git").apply { mkdirs() }
        git(origin, "init", "-q", "-b", "main")
        git(origin, "commit", "-q", "--allow-empty", "-m", "first")
        // Stands in for the SSH connection to GitHub: the last argument is the command for the Git server.
        val ssh = File(sshd.home, "git-ssh").apply {
            writeText("#!/bin/sh\ncd ${sshd.home}/remotes && shift && eval \"${'$'}1\"\n")
            setExecutable(true, false)
        }
        File(sshd.home, ".gitconfig").writeText("[core]\n\tsshCommand = ${ssh.path}\n[ssh]\n\tvariant = simple\n[safe]\n\tdirectory = *\n")
        return origin
    }

    private fun gitKey(sshd: LocalSshd, passphrase: String) {
        val key = File(sshd.home, ".ssh").apply { mkdirs() }.resolve("id_ed25519")
        check(ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", passphrase, "-f", key.path).start().waitFor() == 0)
    }

    private fun connect(sshd: LocalSshd, vararg projects: ProjectConfig): PocketDevViewModel {
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        projects.forEach { ProjectConfigRepository(app).upsert(it, makeActive = false) }
        val vm = PocketDevViewModel(app, openedTabs(app))
        vm.await("connection") { it.sshStatus.state == CheckState.OK && it.sessions[SERVER_SESSION_ID]?.workingDirectory != null }
        return vm
    }

    private fun PocketDevViewModel.run(command: String? = null) {
        command?.let(::setCommand)
        runCommand()
        finish()
    }

    private fun PocketDevViewModel.finish() =
        await("command") { !it.command.running && (it.command.exitCode != null || it.command.connectionError != null) }

    private fun folder(sshd: LocalSshd, name: String) = File(sshd.home, name).apply { mkdirs() }

    @Test fun parentDirectoryAndProjectActionsRunWhereTheyShould() = LocalSshd().use { sshd ->
        val project = folder(sshd, "app/sub").parentFile!!
        git(project, "init", "-q", "-b", "main")
        val vm = connect(sshd, ProjectConfig("app", project.path, "pwd; echo test", "pwd; echo build"))
        vm.run("cd sub")
        vm.run("cd. .")
        assertEquals("cd ..", vm.state.value.command.command)
        assertEquals(project.path, vm.state.value.currentWorkingDirectory)
        vm.run("cd..")
        assertEquals(sshd.home.path, vm.state.value.currentWorkingDirectory)
        for ((action, output) in listOf("test" to "${project.path}\ntest", "build" to "${project.path}\nbuild", "git-status" to "## No commits yet on main")) {
            vm.run("cd ${sshd.home.path}")
            assertTrue(vm.prepareProjectAction(action))
            vm.run()
            assertEquals(action, output, vm.state.value.command.stdout.trim())
        }
        assertFalse(vm.prepareProjectAction("missing"))
        assertNotNull(vm.state.value.command.connectionError)
    }

    @Test fun testAndBuildFindTheGradleFolder() = LocalSshd().use { sshd ->
        val test = "(cd android && ./gradlew test)"
        val build = "(cd android && ./gradlew assembleDebug)"
        fun gradle(folder: String) = folder(sshd, folder).resolve("gradlew").apply {
            writeText("#!/bin/sh\necho \"${'$'}PWD ${'$'}*\"\n")
            setExecutable(true, false)
        }
        val app = folder(sshd, "app").path
        val vm = connect(sshd, ProjectConfig("app", app, test, build))
        fun press(action: String): String {
            assertTrue(vm.prepareProjectAction(action))
            vm.run()
            return vm.state.value.command.command
        }
        // Nothing found: the command does not start and the reason is shown.
        assertEquals(test, press("test"))
        assertEquals(1, vm.state.value.command.exitCode)
        assertTrue(vm.state.value.command.combinedOutput.contains("no Gradle wrapper"))
        assertTrue(vm.state.value.gradleMissing)
        // A linked wrapper counts as well.
        val elsewhere = gradle("shared")
        java.nio.file.Files.createSymbolicLink(File(app, "gradlew").toPath(), elsewhere.toPath())
        assertEquals("./gradlew test", press("test"))
        assertEquals("$app test", vm.state.value.command.stdout.trim())
        assertFalse(vm.state.value.gradleMissing)
        assertTrue(File(app, "gradlew").delete())
        val root = gradle("app")
        assertEquals("./gradlew test", press("test"))
        assertEquals("$app test", vm.state.value.command.stdout.trim())
        assertEquals("./gradlew assembleDebug", press("build"))
        gradle("app/android")
        assertEquals(build, press("build"))
        assertEquals("$app/android assembleDebug", vm.state.value.command.stdout.trim())
        assertTrue(root.delete() && File(app, "android/gradlew").delete())
        gradle("app/apps/my phone")
        assertEquals("(cd './apps/my phone' && ./gradlew test)", press("test"))
        assertEquals("$app/apps/my phone test", vm.state.value.command.stdout.trim())
        // Typed commands run as entered, even with the text of a button, and the saved project keeps its own.
        for (typed in listOf("./gradlew test", test)) {
            assertTrue(vm.prepareProjectAction("test"))
            vm.run(typed)
            assertEquals(typed, vm.state.value.command.command)
            assertNotEquals(0, vm.state.value.command.exitCode)
        }
        assertEquals(test, ProjectConfigRepository(this.app).load().projects.single().testCommand)
    }

    @Test fun aWrapperThatIsNotExecutableRunsAndIsFixedWithOneTap() = LocalSshd().use { sshd ->
        val origin = publish(sshd, "me/app")
        git(origin, "config", "receive.denyCurrentBranch", "ignore")
        File(sshd.home, ".gitconfig").appendText("[user]\n\tname = t\n\temail = t@example.org\n")
        git(sshd.home, "clone", "-q", origin.path, "app")
        val project = File(sshd.home, "app")
        val wrapper = folder(sshd, "app/my android").resolve("gradlew").apply { writeText("#!/bin/sh\necho \"ran ${'$'}*\"\n") }
        project.resolve("notes").writeText("one")
        git(project, "add", "-A")
        git(project, "commit", "-q", "-m", "wrapper")
        git(project, "push", "-q", "origin", "main")
        val test = "(cd android && ./gradlew test)"
        val vm = connect(sshd, ProjectConfig("app", project.path, test, "(cd android && ./gradlew assembleDebug)"))
        fun files(branch: String) = git(origin, "show", "--format=", "--name-only", branch)
        val fallback = "(cd './my android' && sh ./gradlew test)"

        assertTrue(vm.prepareProjectAction("test"))
        vm.run()
        assertEquals(fallback, vm.state.value.command.command)
        assertEquals("ran test", vm.state.value.command.stdout.trim())
        assertEquals("my android/gradlew", vm.state.value.blockedWrapper)
        assertEquals("", git(project, "status", "--porcelain"))

        // A typed command is not changed, but the fix is offered as well.
        val typed = "(cd 'my android' && ./gradlew lint)"
        vm.run(typed)
        assertEquals(126, vm.state.value.command.exitCode)
        vm.await("the offer") { it.blockedWrapper == "my android/gradlew" }

        // Other commits must not be pushed along.
        fun fix() {
            vm.fixWrapper()
            vm.await("the fix") { !it.command.running && it.command.command == typed }
        }
        project.resolve("notes").writeText("two")
        git(project, "commit", "-q", "-a", "-m", "mine")
        fix()
        assertEquals(1, vm.state.value.command.exitCode)
        assertTrue(vm.state.value.command.combinedOutput, "not pushed yet" in vm.state.value.command.combinedOutput)
        assertEquals("my android/gradlew", vm.state.value.blockedWrapper)
        assertFalse(wrapper.canExecuteByMode())
        git(project, "push", "-q", "origin", "main")

        // A push that is refused leaves no commit behind.
        val hook = origin.resolve(".git/hooks/pre-receive").apply { parentFile!!.mkdirs(); writeText("#!/bin/sh\nexit 1\n"); setExecutable(true, false) }
        val head = git(project, "rev-parse", "HEAD")
        project.resolve("notes").writeText("local edit")
        fix()
        assertNotEquals(0, vm.state.value.command.exitCode)
        assertEquals(head, git(project, "rev-parse", "HEAD"))
        assertEquals("", git(project, "diff", "--cached", "--name-only"))
        assertTrue(wrapper.canExecuteByMode())
        assertTrue(hook.delete())

        fix()
        assertEquals(vm.state.value.command.combinedOutput, 0, vm.state.value.command.exitCode)
        assertNull(vm.state.value.blockedWrapper)
        assertEquals("my android/gradlew", files("main"))
        assertTrue(git(origin, "ls-tree", "main", "my android/gradlew").startsWith("100755"))
        assertEquals("local edit", project.resolve("notes").readText())
        assertTrue(vm.prepareProjectAction("test"))
        vm.run()
        assertEquals("(cd './my android' && ./gradlew test)", vm.state.value.command.command)
        assertNull(vm.state.value.blockedWrapper)

        // Lost only on the server: nothing has to be committed.
        assertTrue(wrapper.setExecutable(false, false))
        vm.run(typed)
        vm.await("the offer") { it.blockedWrapper != null }
        val fixed = git(project, "rev-parse", "HEAD")
        fix()
        assertEquals(vm.state.value.command.combinedOutput, 0, vm.state.value.command.exitCode)
        assertTrue(wrapper.canExecuteByMode())
        assertEquals(fixed, git(project, "rev-parse", "HEAD"))
    }

    /** Root can read everything, but nobody can start a file without this permission. */
    private fun File.canExecuteByMode() = java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE in java.nio.file.Files.getPosixFilePermissions(toPath())

    @Test fun projectsWithoutGradleLoseTheAndroidButtons() = LocalSshd().use { sshd ->
        val origin = publish(sshd, "me/tool")
        git(sshd.home, "clone", "-q", origin.path, "tool")
        val project = File(sshd.home, "tool").path
        val vm = connect(sshd, ProjectConfig("tool", project, "(cd android && ./gradlew test)", "(cd android && ./gradlew assembleDebug)",
            commandFavorites = listOf("ls")))
        assertEquals(listOf(StageStatus.FAILED, StageStatus.PENDING, StageStatus.PENDING, StageStatus.PENDING), vm.fetch())
        assertTrue(vm.state.value.workflow!!.stages[0].note.contains("no Gradle wrapper"))
        assertNull(vm.state.value.command.executedCommand)
        assertTrue(vm.state.value.gradleMissing)

        vm.useWithoutAndroid()
        assertNull(vm.state.value.workflow)
        assertFalse(vm.state.value.gradleMissing)
        val saved = ProjectConfigRepository(app).load().projects.single()
        assertEquals(ActionProfileTemplates.generic.id, saved.actionProfileId)
        assertEquals(listOf("ls"), saved.commandFavorites)
        assertEquals(listOf("git-status"), ProjectCommandBuilder.availableActions(saved).map { it.id })
        assertEquals(saved.actionProfileId, vm.state.value.project!!.actionProfileId)
        assertTrue(vm.prepareProjectAction("git-status"))
        vm.run()
        assertEquals(0, vm.state.value.command.exitCode)
    }

    @Test fun getApkFetchesTheApkThatAScriptHasBuilt() = LocalSshd().use { sshd ->
        val origin = publish(sshd, "me/game")
        git(sshd.home, "clone", "-q", origin.path, "game")
        // An embedded project in a hidden folder has built it, so there is no wrapper to find.
        val embedded = folder(sshd, "game/.local/square/apps/mobile/app/build/outputs/apk/debug")
        val apk = File(embedded, "app-debug.apk").apply { writeText("game"); setLastModified(1_766_000_000_000) }
        folder(sshd, "game/.local/square/apps/mobile").resolve("gradlew").writeText("")
        val project = File(sshd.home, "game")
        val vm = connect(sshd, ProjectConfig("game", project.path, "(cd android && ./gradlew test)", "(cd android && ./gradlew assembleDebug)"))
        assertEquals(vm.state.value.workflow.toString(), listOf(StageStatus.PASSED, StageStatus.SKIPPED, StageStatus.SKIPPED, StageStatus.PASSED), vm.fetch())
        assertEquals("game", File(vm.state.value.artifact.localPath!!).readText())
        assertTrue(vm.state.value.workflow!!.stages[2].note, vm.state.value.workflow!!.stages[2].note.contains("from 2025-12-1"))
        assertFalse(vm.state.value.gradleMissing)
        // Without an APK there is nothing to fetch, and the reason is shown.
        assertTrue(apk.delete())
        assertEquals(StageStatus.FAILED, vm.fetch().first())
        assertTrue(vm.state.value.gradleMissing)
    }

    @Test fun aGodotGameGetsItsAppWithItsOwnScripts() = LocalSshd().use { sshd ->
        val project = folder(sshd, "game/scripts").parentFile!!
        File(project, "scripts/test.sh").writeText("echo tested\n")
        // Not executable, and the APK is not in the usual folder.
        File(project, "scripts/android.sh").writeText("mkdir -p build; echo game > build/game.apk\n")
        val vm = connect(sshd, ProjectConfig("game", project.path, "", "", actionProfileId = ActionProfileTemplates.generic.id,
            customActions = listOf(ActionDefinition("photos", "Photos", "ls"))))
        val found = ScriptApp("scripts/android.sh", "scripts/test.sh", "build/game.apk")
        assertEquals(vm.state.value.project!!.id, vm.setUpScriptApp(found))
        assertFalse("nothing runs by itself", File(project, "build").exists())
        val saved = ProjectConfigRepository(app).load().projects.single()
        assertEquals(ActionProfileTemplates.android.id, saved.actionProfileId)
        assertEquals("build/game.apk", saved.apkPath)
        assertEquals(listOf("git-status", "test", "build", "photos"), ProjectCommandBuilder.availableActions(saved).map { it.id })
        assertEquals(vm.state.value.workflow.toString(), List(4) { StageStatus.PASSED }, vm.fetch())
        assertEquals("game\n", File(vm.state.value.artifact.localPath!!).readText())
        // From now on it has its own Build command, which is never replaced.
        assertNull(vm.setUpScriptApp(found.copy(buildScript = "other.sh")))
        assertEquals(saved, ProjectConfigRepository(app).load().projects.single())
    }

    @Test fun aGodotGameWithoutTestsAndInTheUsualFolder() {
        val project = ScriptApp("my scripts/build it.sh", "", "build/outputs/apk/release/game.apk").configure(ProjectConfig("game", "/game", "", ""))
        assertEquals("", project.apkPath)
        assertEquals("bash './my scripts/build it.sh'", ProjectCommandBuilder.command(project, "build"))
        assertEquals(listOf("git-status", "build"), ProjectCommandBuilder.availableActions(project).map { it.id })
    }

    @Test fun anAppThatCameLaterGetsTheUsualActions() {
        val photos = ActionDefinition("photos", "Photos", "ls")
        val project = ProjectConfig("stock", "/stock", "", "", actionProfileId = ActionProfileTemplates.generic.id, customActions = listOf(photos))
        assertTrue(ScriptApp.GRADLE.fits(project))
        val changed = ScriptApp.GRADLE.configure(project)
        assertEquals(listOf("git-status", "test", "build", "photos"), ProjectCommandBuilder.availableActions(changed).map { it.id })
        assertFalse("already set up", ScriptApp.GRADLE.fits(changed))
        assertFalse(ScriptApp.GRADLE.fits(project.copy(actionProfileId = ActionProfileTemplates.dockerCompose.id)))
        assertFalse("its own Build", ScriptApp.GRADLE.fits(project.copy(customActions = listOf(ActionDefinition("build", "Build", "make")))))
    }

    @Test fun testAndBuildReceiveTheAndroidSdk() = LocalSshd().use { sshd ->
        val project = folder(sshd, "app/android/app").parentFile!!
        File(project, "app/build.gradle").writeText("plugins { id 'com.android.application' }")
        File(project, "gradlew").apply { writeText("#!/bin/sh\necho \"sdk=${'$'}ANDROID_HOME\"\n"); setExecutable(true, false) }
        val sdk = folder(sshd, "Android/Sdk/platforms").parent!!
        val vm = connect(sshd, ProjectConfig("app", project.parent!!, "(cd android && ./gradlew test)", "(cd android && ./gradlew assembleDebug)"))
        for (action in listOf("test", "build")) {
            assertTrue(vm.prepareProjectAction(action))
            vm.run()
            assertEquals("sdk=$sdk", vm.state.value.command.stdout.trim())
        }
        assertEquals("(cd android && ./gradlew assembleDebug)", vm.state.value.command.command)
        // A typed command stays untouched, even with the same text.
        vm.run("(cd android && ./gradlew assembleDebug)")
        assertEquals("sdk=", vm.state.value.command.stdout.trim())

        File(project, "local.properties").writeText("sdk.dir=/gone\n")
        assertTrue(vm.prepareProjectAction("test"))
        vm.run()
        assertEquals(1, vm.state.value.command.exitCode)
        assertEquals("", vm.state.value.command.stdout.trim())
        assertTrue(vm.state.value.command.stderr, vm.state.value.command.stderr.contains("/gone"))
        assertEquals(project.parent, vm.state.value.currentWorkingDirectory)
    }

    private fun PocketDevViewModel.fetch(): List<StageStatus> {
        getApk()
        await("Get APK") { state -> !state.command.running && !state.artifact.downloading && state.workflow?.running == false }
        return state.value.workflow!!.stages.map { it.status }
    }

    @Test fun getApkTestsBuildsAndDownloadsWithTheFewestSteps() = LocalSshd().use { sshd ->
        val origin = publish(sshd, "me/app")
        git(sshd.home, "clone", "-q", origin.path, "app")
        val project = File(sshd.home, "app")
        val gradle = File(project, "gradlew").apply {
            writeText("#!/bin/sh\necho \"gradle ${'$'}*\"\nif [ -e wait ]; then read -r x; fi\n[ \"${'$'}1\" != assembleDebug ] || { mkdir -p app/build/outputs/apk/debug; cat src > app/build/outputs/apk/debug/app-debug.apk; }\n")
            setExecutable(true, false)
        }
        File(project, "src").writeText("one")
        File(project, "settings.gradle").writeText("")
        File(project, "app").mkdirs()
        File(project, "app/build.gradle").writeText("")
        File(project, ".gitignore").writeText("build/\n")
        git(project, "add", "-A")
        git(project, "commit", "-q", "-m", "app")
        val config = ProjectConfig("app", project.path, "(cd android && ./gradlew test)", "(cd android && ./gradlew assembleDebug)")
        val vm = connect(sshd, config)
        val passed = StageStatus.PASSED
        val reused = StageStatus.REUSED
        assertEquals(vm.state.value.workflow.toString(), listOf(passed, passed, passed, passed), vm.fetch())
        assertTrue(vm.state.value.workflow!!.stages[1].output.contains("gradle test"))
        assertEquals("one", File(vm.state.value.artifact.localPath!!).readText())
        assertEquals("./gradlew assembleDebug", vm.state.value.command.executedCommand)

        // A new process knows only what is stored.
        val restarted = PocketDevViewModel(app, openedTabs(app))
        restarted.await("connection") { it.sshStatus.state == CheckState.OK }
        assertEquals(restarted.state.value.workflow.toString(), listOf(passed, reused, reused, passed), restarted.fetch())
        assertEquals("one", File(restarted.state.value.artifact.localPath!!).readText())

        File(project, "src").writeText("two")
        File(project, "wait").writeText("")
        restarted.getApk()
        restarted.await("tests") { it.command.stdout.contains("gradle test") }
        // The other tab of this project must not interfere.
        val tab = restarted.state.value.activeTabId!!
        restarted.openTab(restarted.state.value.project!!.id)
        restarted.getApk()
        assertEquals("Tests, Get APK or Update server are already running in another tab of this project.", restarted.state.value.artifact.error)
        restarted.selectTab(tab)
        val stopped = java.util.concurrent.CompletableFuture.supplyAsync { kotlinx.coroutines.runBlocking { restarted.stopCommand(tab) } }
        restarted.await("stop") { !it.command.running }
        assertTrue(stopped.get(5, TimeUnit.SECONDS))
        assertEquals(StageStatus.CANCELLED, restarted.state.value.workflow!!.stages[1].status)
        assertTrue(File(project, "wait").delete())
        assertEquals(restarted.state.value.workflow.toString(), listOf(passed, passed, passed, passed), restarted.fetch())
        assertEquals("two", File(restarted.state.value.artifact.localPath!!).readText())

        gradle.writeText("#!/bin/sh\necho broken; exit 9\n")
        assertEquals(listOf(passed, StageStatus.FAILED, StageStatus.PENDING, StageStatus.PENDING), restarted.fetch())
        // The failure can be reported like that of any other command.
        assertEquals(9, restarted.state.value.command.exitCode)
        assertEquals("./gradlew test", restarted.state.value.command.executedCommand)
        assertNull(restarted.state.value.artifact.localPath)
    }

    @Test fun tabsStayUntilTheAppIsRestartedAndEditingOpensNone() {
        val projects = ProjectConfigRepository(app)
        for (name in listOf("one", "two")) projects.upsert(ProjectConfig(name, "/srv/$name", "", "", id = name))
        val saved = SavedStateHandle()
        val vm = PocketDevViewModel(app, saved)
        fun PocketDevViewModel.open() = state.value.tabSelection.tabs.map { it.projectId }
        assertEquals(emptyList<String>(), vm.open())
        vm.openProjectEditor("two")
        vm.updateProjectEditor { it.copy(name = "second") }
        vm.saveProjectEditor()
        assertEquals(listOf("one", "second"), vm.state.value.projects.map { it.name })
        assertEquals(emptyList<String>(), vm.open())
        assertNull(vm.state.value.project)
        vm.selectProject("two"); vm.selectProject("one"); vm.selectProject("two")
        assertEquals(listOf("two", "one"), vm.open())
        // Android ended the app in the background.
        val restored = PocketDevViewModel(app, saved)
        assertEquals(listOf("two", "one") to "two", restored.open() to restored.state.value.project?.id)
        assertEquals(emptyList<String>(), PocketDevViewModel(app, SavedStateHandle()).open())
        // The editor decides what is deleted, not the open tab.
        vm.openProjectEditor("one")
        vm.deleteEditedProject()
        assertEquals(listOf("two") to listOf("two"), vm.state.value.projects.map { it.id } to vm.open())
    }

    @Test fun severalApksAreOfferedAndTheWorkflowGoesOn() = LocalSshd().use { sshd ->
        val project = folder(sshd, "app")
        val outputs = "app/build/outputs/apk/debug"
        val vm = connect(sshd, ProjectConfig("app", project.path, "", "mkdir -p $outputs; echo a > $outputs/a.apk; echo b > $outputs/b.apk"))
        vm.getApk()
        vm.await("choice") { it.pendingApkChoices.size == 2 && !it.command.running }
        vm.chooseApk("$outputs/b.apk")
        vm.await("Get APK") { it.workflow?.ready == true && !it.artifact.downloading }
        assertEquals("b\n", File(vm.state.value.artifact.localPath!!).readText())
        assertEquals(StageStatus.SKIPPED, vm.state.value.workflow!!.stages[1].status)
        assertEquals("$outputs/b.apk", ProjectConfigRepository(app).load().projects.single().apkPath)
        // Without building, the menu entry fetches what is there.
        File(project, "$outputs/b.apk").writeText("by hand")
        vm.downloadLatestApk()
        vm.await("download") { !it.artifact.downloading && it.artifact.localPath != null }
        assertEquals("by hand", File(vm.state.value.artifact.localPath!!).readText())
    }

    @Test fun stopEndsItsOwnCommandAndNeverTheNextOne() = LocalSshd().use { sshd ->
        val vm = connect(sshd, ProjectConfig("app", folder(sshd, "app").path, "", ""))
        val tab = vm.state.value.activeTabId!!
        // Stop at different moments: while the folder is checked, between both connections and while the command runs.
        for (delayMs in listOf(0L, 60, 120, 180, 240, 300, 360, 450, 600)) {
            vm.setCommand("read -r x")
            vm.runCommand()
            val stopped = java.util.concurrent.CompletableFuture.supplyAsync {
                Thread.sleep(delayMs)
                kotlinx.coroutines.runBlocking { vm.stopCommand(tab) }
            }
            vm.finish()
            assertEquals("after $delayMs ms", 130, vm.state.value.command.exitCode)
            vm.run("echo next")
            assertEquals("after $delayMs ms", 0, vm.state.value.command.exitCode)
            assertTrue(stopped.get(5, TimeUnit.SECONDS))
        }
    }

    @Test fun issueDraftNamesTheCommandThatFailed() = LocalSshd().use { sshd ->
        val vm = connect(sshd, ProjectConfig("app", folder(sshd, "app").path, "", ""))
        vm.run("echo broken; exit 3")
        // The field is free for the next command while the failure is still shown.
        vm.setCommand("something else")
        val draft = DiagnosticDraftBuilder.build(vm.state.value.project!!, vm.state.value.command)
        assertTrue(draft.body, draft.body.contains("echo broken; exit 3"))
        assertFalse(draft.body, draft.body.contains("something else"))
    }

    @Test fun tabsKeepTheirOwnDirectoryNameAndCommand() = LocalSshd().use { sshd ->
        val one = folder(sshd, "one/sub").parentFile!!
        val two = folder(sshd, "two")
        val vm = connect(sshd, ProjectConfig("one", one.path, "", ""), ProjectConfig("two", two.path, "", ""))
        val first = vm.state.value.tabSelection.tabs.first { tab -> vm.state.value.projects.first { it.id == tab.projectId }.name == "one" }
        vm.selectTab(first.id)
        vm.openTab(first.projectId)
        val second = vm.state.value.activeTabId!!
        assertNotEquals(first.id, second)
        vm.run("cd sub")
        // Choosing the project that is already open must not leave its current tab.
        vm.selectProject(first.projectId)
        assertEquals(second, vm.state.value.activeTabId)
        vm.openProjectEditor()
        assertEquals(one.path, vm.state.value.projectEditor.remotePath)
        vm.updateProjectEditor { it.copy(name = "renamed") }
        vm.saveProjectEditor()
        assertFalse(vm.state.value.projectEditorOpen)
        assertEquals(second, vm.state.value.activeTabId)
        assertEquals("${one.path}/sub", vm.state.value.currentWorkingDirectory)

        vm.renameTab(second, "  Logs ")
        assertEquals("Logs", vm.state.value.tabSelection.activeTab!!.customTitle)
        vm.renameTab(second, "")
        assertNull(vm.state.value.tabSelection.activeTab!!.customTitle)
        vm.selectTab(first.id)
        assertEquals(one.path, vm.state.value.currentWorkingDirectory)
        assertEquals("", vm.state.value.command.command)

        vm.setCommand("sleep 30")
        vm.runCommand()
        vm.await("start") { it.command.startedAtMs != null && SshjCommandExecutor.captureInputFor(first.id) != null }
        vm.closeTab(first.id)
        assertTrue(vm.state.value.tabSelection.tabs.any { it.id == first.id })
        vm.selectTab(second)
        vm.closeTab(second)
        assertTrue(vm.state.value.tabSelection.tabs.none { it.id == second })
        vm.selectTab(first.id)
        Thread { SshjCommandExecutor.cancelMatching(first.id) }.start()
        vm.finish()
        assertEquals(130, vm.state.value.command.exitCode)
    }

    @Test fun favoritesAreSavedLoadedAndRemoved() = LocalSshd().use { sshd ->
        val vm = connect(sshd, ProjectConfig("app", folder(sshd, "app/sub").parentFile!!.path, "", ""))
        val id = vm.state.value.project!!.id
        vm.run("cd sub")
        vm.setCommandFavorite(id, "echo hi", true)
        vm.setCommand("")
        vm.loadCommandFavorite(id, "echo hi")
        assertEquals("echo hi", vm.state.value.command.command)
        val saved = ProjectConfigRepository(app).load().projects.single()
        assertEquals(listOf("echo hi"), saved.commandFavorites)
        assertEquals(File(sshd.home, "app").path, saved.remotePath)
        vm.setCommandFavorite(id, "echo hi", false)
        assertTrue(ProjectConfigRepository(app).load().projects.single().commandFavorites.isEmpty())
    }

    @Test fun actionProfilesAreSharedAndCopied() = LocalSshd().use { sshd ->
        val home = folder(sshd, "app").path
        val vm = connect(sshd, ProjectConfig("app", home, "echo t", "echo b"), ProjectConfig("other", home, "", ""))
        vm.openProjectEditor()
        val extra = ActionDefinition("custom-1", "Deploy", "echo deployed")
        vm.updateProjectEditor { it.copy(actions = listOf(extra) + it.actions) }
        vm.saveActionProfile("Mine", replace = true)
        assertNotNull("a built-in profile stays unchanged", vm.state.value.projectEditor.error)
        vm.saveActionProfile("Mine", replace = false)
        assertNull(vm.state.value.projectEditor.error)
        vm.saveProjectEditor()
        val mine = vm.state.value.actionProfiles.single { it.name == "Mine" }
        assertEquals(mine.id, vm.state.value.project!!.actionProfileId)
        assertTrue(mine.supportsApk)
        for ((action, output) in listOf("custom-1" to "deployed", "test" to "t", "build" to "b")) {
            assertTrue(action, vm.prepareProjectAction(action))
            vm.run()
            assertEquals(output, vm.state.value.command.stdout.trim())
        }
        vm.selectProject(vm.state.value.projects.first { it.name == "other" }.id)
        vm.openProjectEditor()
        vm.selectActionProfile(mine.id)
        vm.saveProjectEditor()
        assertTrue(vm.prepareProjectAction("custom-1"))
        vm.openProjectEditor()
        vm.updateProjectEditor { editor -> editor.copy(actions = editor.actions.map { if (it.id == "custom-1") it.copy(command = "echo again") else it }) }
        vm.saveActionProfile("Mine", replace = true)
        vm.closeProjectEditor()
        vm.selectProject(vm.state.value.projects.first { it.name == "app" }.id)
        assertTrue(vm.prepareProjectAction("custom-1"))
        vm.run()
        assertEquals("again", vm.state.value.command.stdout.trim())
        vm.openProjectEditor()
        vm.selectActionProfile(ActionProfileTemplates.generic.id)
        vm.saveProjectEditor()
        assertFalse(vm.prepareProjectAction("custom-1"))
    }

    @Test fun projectsAreCreatedEditedAndDeleted() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        vm.openProjectEditor()
        assertNull(vm.state.value.projectEditorId)
        vm.saveProjectEditor()
        assertNotNull(vm.state.value.projectEditor.error)
        val path = "${sshd.home}/new project"
        vm.updateProjectEditor { it.copy(name = "new", remotePath = path) }
        vm.saveProjectEditor()
        // A missing folder is offered for creation, and the command then continues.
        vm.setCommand("pwd")
        vm.runCommand()
        vm.await("offer") { it.pendingProjectCreate != null }
        assertFalse(vm.state.value.command.running)
        vm.dismissProjectCreate()
        assertFalse(File(path).exists())
        vm.runCommand()
        vm.await("offer") { it.pendingProjectCreate != null }
        vm.createPendingProject()
        vm.await("command") { it.command.exitCode != null && it.command.stdout.trim() == path }
        val moved = folder(sshd, "moved").path
        vm.openProjectEditor()
        vm.updateProjectEditor { it.copy(remotePath = moved) }
        vm.saveProjectEditor()
        vm.run("pwd")
        assertEquals(moved, vm.state.value.command.stdout.trim())
        vm.openProjectEditor()
        vm.deleteEditedProject()
        assertNull(vm.state.value.project)
        assertTrue(ProjectConfigRepository(app).load().projects.isEmpty())
        assertTrue(File(moved).isDirectory)
        // Without a project, commands run on the server alone.
        vm.run("echo server")
        assertEquals("server", vm.state.value.command.stdout.trim())
    }

    @Test fun quickImportClonesReusesAndRejects() = LocalSshd().use { sshd ->
        publish(sshd, "me/tool")
        val vm = connect(sshd)
        fun import(repository: String) {
            vm.openQuickImport()
            vm.importRepository(repository, GitProvider.GitHub)
            vm.await("import") { !it.quickImportBusy }
        }
        import("not a repository")
        assertNotNull(vm.state.value.quickImportError)
        vm.closeQuickImport()
        import("https://github.com/me/tool")
        assertNull(vm.state.value.quickImportError)
        assertFalse(vm.state.value.quickImportOpen)
        assertEquals("${sshd.home}/Projects/tool", vm.state.value.project!!.remotePath)
        vm.await("branch") { it.currentGitBranch == "main" }
        import("me/tool")
        assertFalse(vm.state.value.quickImportOpen)
        assertEquals(1, vm.state.value.projects.size)
        // Only a project with Gradle files gets the Android buttons.
        assertEquals(ActionProfileTemplates.generic.id, vm.state.value.project!!.actionProfileId)
        git(sshd.home, "clone", "-q", publish(sshd, "me/phone").path, "Projects/phone")
        git(File(sshd.home, "Projects/phone"), "remote", "set-url", "origin", "git@github.com:me/phone.git")
        folder(sshd, "Projects/phone/android").resolve("settings.gradle.kts").writeText("")
        import("me/phone")
        assertNull(vm.state.value.quickImportError)
        assertEquals(ActionProfileTemplates.android.id, vm.state.value.project!!.actionProfileId)
        folder(sshd, "Projects/taken")
        import("me/taken")
        assertTrue(vm.state.value.quickImportError!!.contains("different checkout"))
        import("me/absent")
        assertTrue(vm.state.value.quickImportError!!.contains("Git clone failed: "))
        assertEquals(2, vm.state.value.projects.size)
    }

    @Test fun lockedGitKeyIsUnlockedBeforeCloning() = LocalSshd().use { sshd ->
        publish(sshd, "me/tool")
        gitKey(sshd, "correct horse")
        val path = "${sshd.home}/work/tool"
        val vm = connect(sshd, ProjectConfig("tool", path, "", "", githubRepository = "me/tool"))
        vm.await("key") { it.gitKeyStatus == GitKeyStatus.LOCKED }
        vm.setCommand("git branch --show-current")
        vm.runCommand()
        vm.await("offer") { it.pendingProjectCreate != null }
        vm.createPendingProject()
        assertTrue(vm.state.value.gitKeyUnlockOpen)
        vm.closeGitKeyUnlock()
        vm.openGitKeyUnlock()
        vm.unlockGitKey("wrong")
        vm.await("refusal") { it.gitKeyStatus == GitKeyStatus.LOCKED && it.gitKeyMessage != null }
        vm.openGitKeyUnlock()
        vm.unlockGitKey("correct horse")
        vm.await("clone") { it.command.exitCode != null && !it.command.running && it.command.stdout.trim() == "main" }
        vm.refreshGitKeyStatus()
        vm.await("ready") { it.gitKeyStatus == GitKeyStatus.READY }
    }

    @Test fun aMissingFolderIsClonedOnRequestWithoutRunningAnything() = LocalSshd().use { sshd ->
        publish(sshd, "example/tool")
        gitKey(sshd, "")
        val path = "${sshd.home}/work/tool"
        val vm = connect(sshd, ProjectConfig("tool", path, "", "", id = "tool", githubRepository = "example/tool"))
        vm.await("key") { it.gitKeyStatus == GitKeyStatus.READY }
        vm.setCommand("echo typed")
        vm.offerProjectCreate("tool")
        assertEquals("", vm.state.value.pendingProjectCreate?.command)
        vm.dismissProjectCreate()
        assertFalse(File(path).exists())
        // What is already there is never overwritten.
        val own = folder(sshd, "work/tool").resolve("own").apply { writeText("mine") }
        vm.offerProjectCreate("tool")
        vm.createPendingProject()
        vm.await("refusal") { !it.command.running && it.command.exitCode != null }
        assertNotEquals(0, vm.state.value.command.exitCode)
        assertEquals("mine", own.readText())
        assertTrue(File(path).deleteRecursively())
        vm.offerProjectCreate("tool")
        vm.createPendingProject()
        vm.await("branch") { !it.command.running && it.currentGitBranch == "main" }
        assertEquals("echo typed", vm.state.value.command.command)
        assertFalse(vm.state.value.command.stdout.contains("typed"))
    }

    @Test fun gitKeyWithoutPassphraseNeedsNoUnlock() = LocalSshd().use { sshd ->
        publish(sshd, "me/tool")
        gitKey(sshd, "")
        val vm = connect(sshd, ProjectConfig("tool", "${sshd.home}/work/tool", "", "", githubRepository = "me/tool"))
        vm.await("key") { it.gitKeyStatus == GitKeyStatus.READY }
        vm.setCommand("git branch --show-current")
        vm.runCommand()
        vm.await("offer") { it.pendingProjectCreate != null }
        vm.createPendingProject()
        assertFalse(vm.state.value.gitKeyUnlockOpen)
        vm.await("clone") { it.command.exitCode != null && !it.command.running && it.command.stdout.trim() == "main" }
    }

    @Test fun apkIsChosenDownloadedAndVerified() = LocalSshd().use { sshd ->
        val project = folder(sshd, "app/sub").parentFile!!
        val vm = connect(sshd, ProjectConfig("app", project.path, "", ""))
        fun get() {
            vm.downloadLatestApk()
            vm.await("download") { !it.artifact.downloading }
        }
        vm.run("cd sub")
        get()
        assertTrue(vm.state.value.artifact.error!!.contains("No APK found"))
        val outputs = folder(sshd, "app/app/build/outputs/apk/debug")
        File(outputs, "a b.apk").writeText("first")
        get()
        assertNull(vm.state.value.artifact.error)
        assertEquals("first", File(vm.state.value.artifact.localPath!!).readText())
        File(outputs, "other.apk").writeText("second")
        get()
        assertEquals(2, vm.state.value.pendingApkChoices.size)
        vm.dismissApkChoices()
        assertTrue(vm.state.value.pendingApkChoices.isEmpty())
        get()
        vm.chooseApk("app/build/outputs/apk/debug/other.apk")
        vm.await("download") { !it.artifact.downloading }
        val local = File(vm.state.value.artifact.localPath!!)
        assertEquals("second", local.readText())
        assertEquals(SshArtifactRetriever.localSha256(local), File(local.path + SshArtifactRetriever.VERIFIED_SUFFIX).readText())
        // The choice is remembered, and the project keeps its folder although the tab is elsewhere.
        val saved = ProjectConfigRepository(app).load().projects.single()
        assertEquals("app/build/outputs/apk/debug/other.apk", saved.apkPath)
        assertEquals(project.path, saved.remotePath)
        assertEquals("${project.path}/sub", vm.state.value.currentWorkingDirectory)
        get()
        assertTrue(vm.state.value.pendingApkChoices.isEmpty())
    }

    @Test fun hostKeyMustBeConfirmedBeforeAProjectCommand() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile.copy(hostKeySha256 = ""), sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", folder(sshd, "app").path, "", ""))
        val vm = PocketDevViewModel(app, openedTabs(app))
        vm.setCommand("echo hi")
        vm.runCommand()
        vm.await("question") { it.pendingHostKeyFingerprint != null && !it.command.running }
        assertEquals(sshd.profile.hostKeySha256, vm.state.value.pendingHostKeyFingerprint)
        vm.rejectPendingHostKey()
        assertNull(vm.state.value.pendingHostKeyFingerprint)
        assertEquals("", SshProfileRepository(app).load().servers.single().hostKeySha256)
        vm.runCommand()
        vm.await("question") { it.pendingHostKeyFingerprint != null && !it.command.running }
        vm.trustPendingHostKey()
        vm.finish()
        assertEquals("hi", vm.state.value.command.stdout.trim())
        assertEquals(sshd.profile.hostKeySha256, SshProfileRepository(app).load().servers.single().hostKeySha256)
    }

    @Test fun commandInputReachesTheRunningCommand() = LocalSshd().use { sshd ->
        val vm = connect(sshd, ProjectConfig("app", folder(sshd, "app").path, "", ""))
        vm.setCommand("printf 'Enter name: '; read name; echo \"hello \$name\"")
        vm.runCommand()
        vm.await("prompt") { it.command.inputPrompt != null }
        val input = vm.captureCommandInput(vm.state.value.activeTabId!!)!!
        assertTrue(input.sendLine("Ada"))
        vm.finish()
        assertTrue(vm.state.value.command.stdout.contains("hello Ada"))
        assertFalse(input.sendLine("late"))
        assertNull(vm.captureCommandInput(vm.state.value.activeTabId!!))
    }

    @Test fun anotherServerStartsInItsOwnDirectories() = LocalSshd().use { first ->
        LocalSshd().use { second ->
            val vm = connect(first)
            vm.run("cd ~; mkdir old; cd old")
            assertEquals("${first.home}/old", vm.state.value.currentWorkingDirectory)
            vm.openEditor("default")
            vm.updateEditor { it.copy(port = second.profile.port.toString(), secret = second.clientKey) }
            assertTrue(vm.saveEditor())
            vm.await("question") { it.pendingHostKeyFingerprint != null }
            vm.trustPendingHostKey()
            vm.await("connection") { it.sshStatus.state == CheckState.OK && it.terminalAvailable }
            assertFalse(vm.state.value.currentWorkingDirectory!!.startsWith(first.home.path))
            vm.run("echo ~")
            assertEquals(second.home.path, vm.state.value.command.stdout.trim())
        }
    }

    @Test fun serverOnlyTabRecoversFromADeletedDirectory() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        vm.run("cd ~; mkdir gone; cd gone; rmdir ../gone")
        vm.run("echo works")
        assertEquals("never run elsewhere unnoticed", 1, vm.state.value.command.exitCode)
        vm.await("home") { it.terminalAvailable && it.currentWorkingDirectory != "${sshd.home}/gone" }
        vm.run("echo works")
        assertEquals(vm.state.value.command.stderr, "works", vm.state.value.command.stdout.trim())
        // Ordinary failures keep the directory, even if the command replaced the shell that reports it.
        vm.run("cd ~; mkdir kept; cd kept")
        vm.run("exec sh -c 'exit 1'")
        assertEquals(1, vm.state.value.command.exitCode)
        vm.await("check of the directory") { state ->
            repeat(50) { Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(20) }
            state.sshStatus.state == CheckState.OK
        }
        assertEquals("${sshd.home}/kept", vm.state.value.currentWorkingDirectory)
        vm.run("cd ~; false")
        assertEquals(1, vm.state.value.command.exitCode)
        assertEquals(sshd.home.path, vm.state.value.currentWorkingDirectory)
    }

    /** Every command reaches the account through fish, as if that was its login shell. */
    private fun fishAccount(): LocalSshd {
        val shell = File.createTempFile("fish-login", ".sh").apply {
            deleteOnExit()
            writeText("""
                export SHELL=/usr/bin/fish
                case "@SSH_ORIGINAL_COMMAND" in
                  "") exec fish -l ;;
                  internal-sftp*) exec /usr/lib/openssh/sftp-server ;;
                  *) exec fish -c "@SSH_ORIGINAL_COMMAND" ;;
                esac
            """.trimIndent().replace("@", "$"))
        }
        return LocalSshd(options = "ForceCommand sh ${shell.path}")
    }

    private fun assumeFish() = org.junit.Assume.assumeTrue("fish is not installed", File("/usr/bin/fish").canExecute())

    @Test fun typedCommandsRunInFishAndProjectActionsInBash() {
        assumeFish()
        for (server in listOf(LocalSshd(), fishAccount())) server.use { sshd ->
            val project = folder(sshd, "it's app/sub").parentFile!!
            git(project, "init", "-q", "-b", "main")
            val bin = folder(sshd, "bin")
            File(sshd.home, ".profile").writeText("PATH=\"${bin.path}:${'$'}PATH\"\n")
            File(bin, "sudo").apply {
                writeText("""
                    #!/bin/sh
                    if [ "@1" = -S ]; then printf %s "@3" >&2; IFS= read -r p; [ "@p" = 'pass word' ] && touch "@HOME/ok"; exit; fi
                    [ -e "@HOME/ok" ] && shift && "@@"
                """.trimIndent().replace("@@", "ALL").replace("@", "$").replace("ALL", "$@"))
                setExecutable(true, false)
            }
            SshProfileRepository(app).save(sshd.profile.copy(fish = true), sshd.clientKey)
            ProjectConfigRepository(app).upsert(ProjectConfig("app", project.path, "x=1; echo bash${'$'}{BASH_VERSION:+-}${'$'}x", "true", id = "fish"), makeActive = false)
            val vm = PocketDevViewModel(app, openedTabs(app))
            vm.await("connection") { it.sshStatus.state == CheckState.OK && it.sessions[SERVER_SESSION_ID]?.workingDirectory != null }

            vm.run("cd sub; set x 5\nif test ${'$'}x = 5\n  echo 'a\\\\b' v${'$'}x (count ${'$'}FISH_VERSION)\nend; exit 3")
            assertEquals(vm.state.value.command.toString(), "a\\b v5 1", vm.state.value.command.stdout.trim())
            assertEquals(3, vm.state.value.command.exitCode)
            assertEquals("${project.path}/sub", vm.state.value.currentWorkingDirectory)
            vm.run("pwd; echo ${'$'}SSH_AUTH_SOCK")
            assertTrue(vm.state.value.command.stdout, vm.state.value.command.stdout.startsWith("${project.path}/sub\n${sshd.home.path}/"))

            vm.setCommand("sudo echo as root; false")
            vm.runCommand()
            vm.await("sudo") { it.command.awaitingSudoPassword }
            assertTrue(de.fgna.pocketdev.ssh.SshjCommandExecutor.sendInputTo(vm.state.value.activeTabId!!, "pass word"))
            vm.finish()
            assertEquals("as root", vm.state.value.command.stdout.trim())
            assertEquals(1, vm.state.value.command.exitCode)

            vm.setCommand("echo started; sleep 30; echo late")
            vm.runCommand()
            vm.await("start") { "started" in it.command.stdout }
            val stopped = java.util.concurrent.CompletableFuture.supplyAsync { kotlinx.coroutines.runBlocking { vm.stopCommand(vm.state.value.activeTabId!!) } }
            vm.finish()
            assertTrue(stopped.get(5, TimeUnit.SECONDS))
            assertFalse("late" in vm.state.value.command.stdout)

            assertTrue(vm.prepareProjectAction("test"))
            vm.run()
            assertEquals(vm.state.value.command.toString(), "bash-1", vm.state.value.command.stdout.trim())
            assertEquals(project.path, vm.state.value.currentWorkingDirectory)
        }
    }

    @Test fun getApkWorksIfFishIsTheLoginShell() {
        assumeFish()
        fishAccount().use { sshd ->
            val project = folder(sshd, "it's app")
            val origin = publish(sshd, "me/app")
            git(sshd.home, "clone", "-q", origin.path, project.path)
            File(project, ".gitignore").writeText("build/\n")
            for (loginShell in listOf(true, false)) {
                SshProfileRepository(app).save(sshd.profile.copy(loginShell = loginShell, fish = !loginShell), sshd.clientKey)
                val build = "mkdir -p build/outputs/apk; printf $loginShell > build/outputs/apk/app.apk"
                ProjectConfigRepository(app).upsert(ProjectConfig("app", project.path, "echo test", build, id = "app", actionProfileId = "android-gradle"), makeActive = false)
                val vm = PocketDevViewModel(app, openedTabs(app))
                vm.await("connection") { it.sshStatus.state == CheckState.OK }
                val stages = vm.fetch()
                assertEquals(vm.state.value.workflow.toString() + vm.state.value.artifact, StageStatus.PASSED, stages.last())
                assertEquals("$loginShell", File(vm.state.value.artifact.localPath!!).readText())
            }
        }
    }
}
