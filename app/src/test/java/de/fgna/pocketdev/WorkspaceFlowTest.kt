package de.fgna.pocketdev

import androidx.compose.ui.semantics.SemanticsActions
import android.Manifest
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import org.robolectric.shadows.ShadowNetworkCapabilities
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.fgna.pocketdev.ui.SuggestedKey
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.ssh.SshFailureKind
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ForgejoConfig
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.RepositorySettings
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Drives the real screens against a loopback SSH server: #164 setup and status, #169 terminal input. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class WorkspaceFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        FakeAndroidKeyStore.install()
        forgetEarlierApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun waitFor(text: String) = try {
        compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
    } catch (timeout: ComposeTimeoutException) {
        throw AssertionError("\"$text\" did not appear. Screen:\n${screen()}", timeout)
    }

    private fun screen() = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
        .joinToString("\n") { it.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString() }

    /** View model coroutines need the main looper, which no screen drives in these tests. */
    private fun await(state: () -> Any = { "" }, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 90_000_000_000
        while (!condition()) {
            assertTrue("timed out: ${state()}", System.nanoTime() < deadline)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(20)
        }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun click(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()

    @Test fun firstLaunchGuidesToAVerifiedConnection() = LocalSshd().use { sshd ->
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            waitFor("Step 1 of 2")
            click("Save and test")
            waitFor("Enter the host name")
            field("Host").performTextInput("127.0.0.1")
            field("Port").performTextReplacement(sshd.profile.port.toString())
            field("Username").performTextInput(sshd.profile.username)
            click("Private key")
            field("Private key").performScrollTo().performTextInput(sshd.clientKey)
            click("Save and test")
            waitFor("Trust this server?")
            compose.onNodeWithText(sshd.profile.hostKeySha256, substring = true).assertExists()
            click("Trust and connect")
            waitFor("SSH server · Connected")
            click("Next")
            waitFor("Step 2 of 2")
            compose.onNodeWithText("Add or import project").assertIsEnabled()
            click("Finish")
            // Working connections and an unused Forgejo take no space in the workspace.
            waitFor("Add a project")
            assertTrue(compose.onAllNodesWithText("Forgejo", substring = true).fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithText("SSH · Connected", substring = true).fetchSemanticsNodes().isEmpty())
            // It opens once the home directory of the server is known.
            compose.waitUntilAtLeastOneExists(hasText("Terminal") and hasClickAction() and isEnabled(), 90_000)
            click("Terminal")
            try {
                waitFor("Use text field")
            } catch (failure: AssertionError) {
                throw AssertionError("${failure.message}\nServer:\n${sshd.log()}", failure)
            }
            try {
                compose.waitUntil(90_000) { compose.onAllNodes(hasText("Enter ↵") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            } catch (timeout: ComposeTimeoutException) {
                // The screen and the server log say why the terminal ended.
                val shown = screen()
                val stored = SshProfileRepository(app).loadSecret("default")
                val secret = "Stored key intact: ${stored == sshd.clientKey}, ${stored?.length} of ${sshd.clientKey.length} characters"
                throw AssertionError("Terminal is not ready. $secret. Screen:\n$shown\nServer:\n${sshd.log()}", timeout)
            }
        }
        // The wizard is offered once, not on every start.
        assertFalse(PocketDevViewModel(app, openedTabs(app)).state.value.setupOpen)
    }

    @Config(sdk = [35], qualifiers = "w320dp-h891dp-xhdpi") // Robolectric's dialog text fields need a narrow viewport.
    @Test fun setupImportsGithubAndChecksReadinessOnTheChosenServer() = LocalSshd().use { sshd ->
        val origin = File(sshd.home, "source.git")
        val init = ProcessBuilder("git", "init", "--bare", origin.path).redirectErrorStream(true).start()
        val output = init.inputStream.bufferedReader().readText()
        assertEquals(output, 0, init.waitFor())
        File(sshd.home, ".gitconfig").writeText("[url \"${origin.toPath().toUri().toASCIIString()}\"]\n\tinsteadOf = git@github.com:example/app.git\n")
        val gh = File(sshd.home, "gh").apply {
            writeText("#!/bin/sh\n[ \"${'$'}*\" = 'auth status --hostname github.com' ] || exit 99\nexit 0\n")
            setExecutable(true)
        }
        // The SSH fixture keeps all tools and configuration below its own home.
        val config = File(sshd.home, ".gitconfig")
        config.appendText("[safe]\n\tdirectory = *\n")
        val profile = sshd.profile.copy(loginShell = true)
        File(sshd.home, ".profile").writeText("export PATH=\"${sshd.home}:\${PATH}\"\n")
        SshProfileRepository(app).save(profile, sshd.clientKey)
        val vm = PocketDevViewModel(app, openedTabs(app))
        await { vm.state.value.sshStatus.state == CheckState.OK }
        vm.openSetup()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { PocketDevApp(vm) } }
            click("Next")
            click("Add or import project")
            field("GitHub repository").performTextInput("example/app")
            click("Add project")
            await({ vm.state.value.quickImportProblem ?: "Import still running" }) { !vm.state.value.quickImportBusy }
            assertNull(vm.state.value.quickImportError)
            waitFor("GitHub CLI · Authenticated")
            compose.onNodeWithText("Git checkout · Ready").assertExists()
            compose.onNodeWithText("GitHub Git access · Ready").assertExists()
            assertFalse(vm.state.value.quickImportOpen)
            assertTrue(vm.state.value.setupOpen)
            assertEquals(1, vm.state.value.projects.size)
            assertEquals("${sshd.home}/Projects/app", vm.state.value.project!!.remotePath)
            gh.writeText("#!/bin/sh\nexit 1\n")
            compose.onNodeWithText("Check readiness").performScrollTo().performClick()
            waitFor("GitHub CLI · Not authenticated")
            compose.onNodeWithText("Copy login command").assertExists()
            click("Finish")
            assertFalse(vm.state.value.setupOpen)
        }
    }

    /** #447: the new folder is checked at once, so the old problem does not stay on the screen. */
    @Test fun aMissingFolderIsChangedFromTheOverview(): Unit = LocalSshd().use { sshd ->
        val project = File(sshd.home, "app").apply { mkdirs() }
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", project.path + "-old", "", "", id = "app", actionProfileId = "docker-compose"))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            waitFor("The project folder does not exist on the server")
            click("Change folder")
            waitFor("Remote path")
            field("Remote path").performScrollTo().performTextReplacement(project.path)
            click("Save project")
            waitFor("Not a Git checkout")
            compose.onNodeWithText("Change folder").assertDoesNotExist()
            compose.onNodeWithText("Pull main").assertExists()
        }
    }

    @Test fun projectCommandsUpdateDirectoryBranchAndStatus() = LocalSshd().use { sshd ->
        val project = File(sshd.home, "app").apply { mkdirs() }
        check(ProcessBuilder("git", "init", "-q", "-b", "main", project.path).start().waitFor() == 0)
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", project.path, "", ""))
        val vm = PocketDevViewModel(app, openedTabs(app))
        await { vm.state.value.sshStatus.state == CheckState.OK }
        vm.setCommand("mkdir -p sub; cd sub; echo done")
        vm.runCommand()
        await({ vm.state.value }) { vm.state.value.command.exitCode != null && vm.state.value.currentGitBranch != null }
        assertEquals(0, vm.state.value.command.exitCode)
        assertEquals("done", vm.state.value.command.stdout.trim())
        assertEquals("${project.path}/sub", vm.state.value.currentWorkingDirectory)
        assertEquals("main", vm.state.value.currentGitBranch)
    }

    @Test fun pullMainSwitchesBranchAndUpdatesFromTheProjectHome() = LocalSshd().use { sshd ->
        val origin = File(sshd.home, "origin").apply { mkdirs() }
        val project = File(sshd.home, "app")
        fun git(directory: File, vararg arguments: String) {
            val process = ProcessBuilder("git", "-C", directory.path, "-c", "user.name=t", "-c", "user.email=t@example.org", *arguments)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }
        git(origin, "init", "-q", "-b", "main")
        git(origin, "commit", "-q", "--allow-empty", "-m", "first")
        git(sshd.home, "clone", "-q", origin.path, project.path)
        git(project, "switch", "-q", "-c", "feature")
        File(origin, "new.txt").writeText("new")
        git(origin, "add", "new.txt")
        git(origin, "commit", "-q", "-m", "second")
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", project.path, "", ""))
        val vm = PocketDevViewModel(app, openedTabs(app))
        await { vm.state.value.sshStatus.state == CheckState.OK }
        vm.setCommand("cd .git")
        vm.runCommand()
        await({ vm.state.value }) { vm.state.value.currentWorkingDirectory == "${project.path}/.git" && !vm.state.value.command.running }

        assertTrue(vm.prepareProjectHome())
        vm.runCommand()
        await({ vm.state.value }) { vm.state.value.command.exitCode != null }
        assertEquals(project.path, vm.state.value.command.stdout.trim())

        vm.setCommand("cd .git")
        vm.runCommand()
        await({ vm.state.value }) { vm.state.value.currentWorkingDirectory == "${project.path}/.git" && !vm.state.value.command.running }
        assertTrue(vm.preparePullMain())
        vm.runCommand()
        await({ vm.state.value }) { vm.state.value.command.exitCode != null && vm.state.value.currentGitBranch == "main" }
        assertEquals(vm.state.value.command.stderr, 0, vm.state.value.command.exitCode)
        assertEquals(project.path, vm.state.value.currentWorkingDirectory)
        assertTrue(File(project, "new.txt").isFile)
    }

    @Test fun theProjectShowsItsStatusAndUpdatesItAfterACommand(): Unit = LocalSshd().use { sshd ->
        fun shell(script: String) {
            val process = ProcessBuilder("bash", "-c", script).directory(sshd.home).redirectErrorStream(true)
                .apply { environment()["HOME"] = sshd.home.path }.start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }
        shell("""
            git config --global user.name t; git config --global user.email t@example.org
            git init -q --bare -b main app.git; git clone -q app.git app 2>/dev/null; cd app
            echo one > source; git add .; git commit -q -m one; git push -q -u origin HEAD
            cd ..; git clone -q app.git other; cd other; echo two > source; git commit -q -am two; git push -q
        """.trimIndent())
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("app", File(sshd.home, "app").path, "", "", actionProfileId = "docker-compose"))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            // The app starts with all projects and without open tabs.
            compose.waitForOverview()
            compose.openProject("app")
            waitFor("1 new commit on main")
            compose.onNodeWithText("Sync ·", substring = true).assertDoesNotExist()
            compose.toggleDetails()
            waitFor("Sync · 1 commit of origin/main missing")
            waitFor("Checked just now")
            val pull = hasText("Pull main") and hasClickAction() and isEnabled()
            compose.waitUntilAtLeastOneExists(pull, 90_000)
            fun pullStandsOut(expected: Boolean) = compose.waitUntilAtLeastOneExists(hasText("Pull main") and SemanticsMatcher.expectValue(SuggestedKey, expected), 90_000)
            pullStandsOut(true)
            compose.onNode(pull).performScrollTo().performClick()
            waitFor("No new commits on main")
            // Without anything to do, one sentence is enough.
            compose.onNodeWithText("Sync ·", substring = true).assertDoesNotExist()
            pullStandsOut(false)
            // Changes made elsewhere are found with Refresh.
            shell("cd other; echo three > source; git commit -q -am three; echo four > source; git commit -q -am four; git push -q")
            compose.onNode(hasText("Refresh") and hasClickAction()).performScrollTo().performClick()
            waitFor("2 new commits on main")
        }
    }

    @Test fun getApkIsOfferedForAGodotGame(): Unit = LocalSshd().use { sshd ->
        val project = File(sshd.home, "game/scripts").apply { mkdirs() }.parentFile!!
        File(project, "project.godot").writeText("config_version=5\n")
        File(project, "export_presets.cfg").writeText("[preset.0]\nplatform=\"Android\"\nexport_path=\"build/outputs/apk/release/game.apk\"\n")
        File(project, "scripts/android.sh").writeText("godot --export-release Android build/outputs/apk/release/game.apk\n")
        val git = ProcessBuilder("sh", "-c", "git init -q && git add .").directory(project).redirectErrorStream(true).start()
        assertEquals(0, git.waitFor())
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("game", project.path, "", "", actionProfileId = "generic"))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            compose.waitForOverview()
            compose.openProject("game")
            val offer = hasText("Set up Get APK") and isEnabled()
            compose.waitUntilAtLeastOneExists(offer, 90_000)
            compose.onNodeWithText("Get APK").assertDoesNotExist()
            compose.onNode(hasText("scripts/android.sh builds it", substring = true)).assertExists()
            compose.onNode(offer).performScrollTo().performClick()
            compose.waitUntilAtLeastOneExists(hasText("Get APK") and hasClickAction(), 90_000)
            compose.waitUntilDoesNotExist(offer, 90_000)
        }
    }

    @Test fun getApkCanBeRemovedFromAProjectWithoutGradle(): Unit = LocalSshd().use { sshd ->
        val project = File(sshd.home, "tool").apply { mkdirs() }
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        ProjectConfigRepository(app).upsert(ProjectConfig("tool", project.path, "(cd android && ./gradlew test)", "(cd android && ./gradlew assembleDebug)"))
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            compose.waitForOverview()
            compose.openProject("tool")
            val test = hasText("Test") and hasClickAction()
            // The check at the start finds no app, so the button disappears by itself and stays in the menu.
            compose.waitUntilDoesNotExist(hasText("Get APK"), 90_000)
            compose.onNode(hasContentDescription("Project options")).performClick()
            compose.waitUntilAtLeastOneExists(test and isEnabled(), 90_000)
            compose.onNodeWithText("Get APK").assertExists()
            compose.onAllNodes(test).onLast().performClick()
            val remove = hasText("Not an Android app? Remove Get APK") and isEnabled()
            compose.waitUntilAtLeastOneExists(remove, 90_000)
            compose.onNode(remove).performScrollTo().performClick()
            compose.waitUntilDoesNotExist(hasText("Get APK"), 90_000)
            compose.onNode(remove).assertDoesNotExist()
            compose.onNode(hasText("Git status") and hasClickAction()).assertExists()
        }
    }

    @Test fun workspaceButtonsDoWhatTheySay() = LocalSshd().use { sshd ->
        val project = File(sshd.home, "app").apply { mkdirs() }
        File(project, "build.gradle").writeText("plugins { id 'com.android.application' }")
        File(project, "local.properties").writeText("sdk.dir=${File(sshd.home, "sdk/platforms").apply { mkdirs() }.parent}")
        val gradle = File(project, "gradlew").apply { writeText("#!/bin/sh\necho gradle \"${'$'}@\"\n"); setExecutable(true, false) }
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        SshProfileRepository(app).save(sshd.profile.copy(id = "two", name = "backup"), sshd.clientKey)
        val repository = ProjectConfigRepository(app)
        repository.upsert(ProjectConfig("other", sshd.home.path, "", "", id = "other"))
        repository.upsert(ProjectConfig("app", project.path, "(cd android && ./gradlew test)", "(cd android && ./gradlew assembleDebug)", id = "app", githubRepository = "me/app"))
        val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
        fun press(text: String) {
            // Buttons are disabled while a command runs.
            val button = hasText(text) and hasClickAction() and isEnabled()
            compose.waitUntilAtLeastOneExists(button, 90_000)
            compose.onAllNodes(button).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        }
        fun menu(description: String, entry: String) {
            compose.onNode(hasContentDescription(description)).performClick()
            waitFor(entry)
            compose.onAllNodes(hasText(entry) and hasClickAction()).onFirst().performClick()
        }
        fun gone(text: String) = compose.waitUntilDoesNotExist(hasText(text), 90_000)
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            compose.waitForOverview()
            click("Workspace")
            waitFor("All projects")
            click("All projects")
            compose.openProject("other")
            waitFor(sshd.home.path)
            click("Overview")
            compose.openProject("app")
            waitFor("Pull main")
            compose.onNode(hasText("Project home")).assertDoesNotExist()
            fun bounds(text: String) = compose.onNode(hasText(text) and hasClickAction()).getUnclippedBoundsInRoot()
            // The buttons move up while the Git key row disappears, so two readings can belong to different layouts.
            fun sideBySide(left: String, right: String) = compose.waitUntil(90_000) {
                bounds(left).top == bounds(right).top && bounds(left).right < bounds(right).left
            }
            sideBySide("Get APK", "Pull main")
            sideBySide("Pull main", "Git status")
            fun clear() {
                compose.waitUntilAtLeastOneExists(hasContentDescription("Clear command"), 90_000)
                compose.onNode(hasContentDescription("Clear command")).performClick()
            }
            fun step(name: String) {
                // Entries are disabled while a command runs.
                compose.onNode(hasContentDescription("Project options")).performClick()
                compose.waitUntilAtLeastOneExists(hasText(name) and hasClickAction() and isEnabled(), 90_000)
                compose.onAllNodes(hasText(name) and hasClickAction()).onLast().performClick()
            }
            compose.onNode(hasSetTextAction()).performTextReplacement("cd. .")
            press("Run")
            waitFor("Project home")
            press("Project home")
            gone("Project home")
            step("Test")
            waitFor("gradle test")
            compose.waitUntilAtLeastOneExists(hasSetTextAction() and hasText("./gradlew test"), 90_000)
            step("Build")
            waitFor("gradle assembleDebug")
            step("Copy command")
            assertEquals("./gradlew assembleDebug", clipboard.primaryClip!!.getItemAt(0).text)
            compose.onNode(hasText("Copy") and hasClickAction()).performScrollTo().performClick()
            assertEquals("gradle assembleDebug", clipboard.primaryClip!!.getItemAt(0).text.trim())
            compose.onNodeWithText("Favorites", substring = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("Save command to favorites").performClick()
            waitFor("Favorites (1)")
            clear()
            compose.onNode(hasText("Run") and hasClickAction()).assertIsNotEnabled()
            compose.onNodeWithContentDescription("Save command to favorites").assertDoesNotExist()
            press("Favorites (1)")
            press("./gradlew assembleDebug")
            compose.onNodeWithContentDescription("Remove command from favorites").performClick()
            compose.waitUntilDoesNotExist(hasText("Favorites", substring = true), 90_000)
            clear()
            // A waiting command offers Stop only; recognized prompts open their dialog by themselves.
            compose.onNode(hasSetTextAction()).performTextReplacement("read -r x")
            press("Run")
            waitFor("Stop · Ctrl-C")
            compose.onAllNodes(hasText("Input")).assertCountEquals(0)
            compose.waitUntil(90_000) { SshjCommandExecutor.activeUserCommandCount() == 1 }
            compose.onNode(hasText("Stop · Ctrl-C")).performClick()
            gone("Stop · Ctrl-C")
            press("Pull main")
            waitFor("Failed · exit 128")
            waitFor("Git Issue")
            step("Open on GitHub")
            compose.waitForIdle()
            val opened = generateSequence { Shadows.shadowOf(app).nextStartedActivity }.last { it.action == android.content.Intent.ACTION_VIEW }
            assertEquals("https://github.com/me/app", opened.dataString)
            step("Download existing APK")
            waitFor("No APK found")
            press("Get APK")
            waitFor("Check changes — Passed")
            waitFor("Tests — Passed")
            waitFor("Build — Passed")
            waitFor("Retrieve APK — Failed")
            press("Output")
            waitFor("gradle test")

            // Something that ends in another tab is marked until it is looked at.
            clear()
            compose.onNode(hasSetTextAction()).performTextReplacement("sleep 3; exit 4")
            press("Run")
            waitFor("● app")
            press("other")
            compose.waitUntilAtLeastOneExists(hasText("! app") and hasStateDescription("New result"), 90_000)
            press("! app")
            waitFor("Failed · exit 4")
            press("other")
            waitFor(sshd.home.path)
            compose.onNode(hasText("! app") and !hasStateDescription("New result")).performClick()
            waitFor("Failed · exit 4")
            press("+ Tab")
            waitFor("app 2")
            menu("Project options", "Close tab")
            gone("app 2")
            press("Projects")
            waitFor("✓ app")
            // Back leads to where the page was opened.
            fun back() = it.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            back()
            press("other")
            waitFor(sshd.home.path)
            compose.onNode(hasText("Pull main")).assertExists()

            click("More"); click("Files")
            waitFor("Project-independent transfer")
            back()
            waitFor("2 projects")
            waitFor("2 servers")
            click("Projects")
            waitFor("✓ other")
            compose.onNode(hasText("app · 127.0.0.1") and hasClickAction()).performClick()
            // The field still holds the last command, so the folder is under the name.
            compose.toggleDetails()
            waitFor(project.path)
            compose.toggleDetails()
            waitFor("Pull main")
            click("Overview")
            waitFor("Checked just now")
            compose.waitForOverview()
            compose.waitUntilDoesNotExist(hasText("Not checked yet"), 90_000)
            compose.openProject("other")
            waitFor(sshd.home.path)
            back()
            compose.waitForOverview()
            compose.openProject("app")
            // The field still holds the last command, so the folder is under the name.
            compose.toggleDetails()
            waitFor(project.path)
            compose.toggleDetails()
            click("More")
            click("Servers")
            waitFor("2 projects")
            waitFor("backup · Not checked yet")
            compose.onAllNodes(hasText("Edit") and hasClickAction()).onLast().performScrollTo().performClick()
            waitFor("Edit server")
            compose.onNode(hasText("backup") and hasSetTextAction()).performTextReplacement("spare")
            // Without the main pages, a stray tap cannot discard the input.
            compose.onNode(hasText("Overview")).assertDoesNotExist()
            click("Save")
            waitFor("spare · ")
            compose.onNodeWithContentDescription("Back").performClick()
            click("Git hosting")
            waitFor("Your servers sign in to GitHub")
            compose.onNode(hasText("Save") and hasClickAction()).assertDoesNotExist()
            click("Set up")
            waitFor("Base URL")
            click("Cancel")
            click("About PocketDev")
            waitFor("Build ID")
            if (BuildConfig.COMMIT.isNotEmpty()) waitFor("Built from ${BuildConfig.COMMIT}")
            click("Help and workflows")
            assertEquals("https://github.com/fgna/pocketdev/blob/main/docs/README.md", generateSequence { Shadows.shadowOf(app).nextStartedActivity }.last().dataString)
            back()
            waitFor("Setup wizard")
            back()
            press("Projects")
            compose.onAllNodes(hasText("Edit") and hasClickAction()).onLast().performScrollTo().performClick()
            waitFor("Edit project")
            click("Cancel")
            waitFor("✓ app")
            click("Workspace")
            click("More"); click("Terminal")
            waitFor("Use text field")
            // The dot depends on whether the other terminal has already said something.
            fun terminal(name: String) = compose.onNode((hasText(name) or hasText("● $name")) and hasClickAction())
            fun input() = compose.onNode(hasSetTextAction() and hasText("Command or reply"))
            // Typing goes straight into the terminal unless the text field is chosen.
            waitFor("Use text field")
            input().assertDoesNotExist()
            click("Use text field")
            input().performTextInput("draft")
            compose.onNodeWithContentDescription("New terminal").performClick()
            // There are two servers, so it asks. Another terminal on this server starts at home.
            compose.onNode(hasText(sshd.profile.label) and hasText("~") and hasClickAction()).performClick()
            waitFor("Terminal 2")
            // A draft stays with its terminal.
            assertTrue(compose.onAllNodesWithText("draft").fetchSemanticsNodes().isEmpty())
            terminal("Terminal").performClick()
            waitFor("draft")
            // A hidden reply does not wait.
            compose.onNodeWithContentDescription("Hide reply").performClick()
            terminal("Terminal 2").performClick()
            terminal("Terminal").performClick()
            waitFor("Command or reply")
            assertTrue(compose.onAllNodes(hasText("draft") or hasText("•••••")).fetchSemanticsNodes().isEmpty())
            // Leaving asks nothing and ends nothing.
            back()
            waitFor("Pull main")
            click("More")
            waitFor("2 open")
            click("Terminal")
            waitFor("Terminal 2")
            click("Close")
            waitFor("End terminal session?")
            click("End session")
            compose.waitUntil(90_000) { compose.onAllNodes((hasText("Terminal") or hasText("● Terminal")) and hasClickAction()).fetchSemanticsNodes().isEmpty() }
            terminal("Terminal 2").assertExists()
            click("Close")
            waitFor("End terminal session?")
            click("End session")
            waitFor("Pull main")
        }
        assertTrue(gradle.exists())
    }

    @Test fun projectReadinessReportsAnUnavailableServer() {
        val project = ProjectConfig("app", "/srv/app", "", "", "example/app", id = "app")
        ProjectConfigRepository(app).upsert(project)
        val vm = PocketDevViewModel(app, openedTabs(app))
        vm.checkProjectReadiness(project.id)
        assertEquals(de.fgna.pocketdev.project.ProjectReadiness(), vm.state.value.projectReadiness[project.id])
    }

    @Test fun serverEntriesAreValidatedBeforeSaving() {
        val vm = PocketDevViewModel(app, openedTabs(app))
        vm.openSetup()
        fun problem(change: (ProfileEditorState) -> ProfileEditorState): String {
            vm.updateEditor(change)
            assertFalse(vm.saveEditor())
            assertNull(vm.state.value.profile)
            return vm.state.value.editor.error!!
        }
        assertTrue(problem { it }.contains("host"))
        assertTrue(problem { it.copy(host = "my server") }.contains("host"))
        assertTrue(problem { it.copy(host = "server") }.contains("username"))
        assertTrue(problem { it.copy(username = "me", port = "70000") }.contains("port"))
        assertTrue(problem { it.copy(port = "22") }.contains("password"))
    }

    private fun setTransport(transport: Int) {
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        Shadows.shadowOf(capabilities).addTransportType(transport)
        Shadows.shadowOf(connectivity).setNetworkCapabilities(connectivity.allNetworks.first(), capabilities)
    }

    @Test fun unreachableServerAsksForTheVpnOnlyWhenNoneIsActive() {
        val unusedPort = java.net.ServerSocket(0).use { it.localPort }
        SshProfileRepository(app).save(SshProfile("127.0.0.1", unusedPort, "me", "SHA256:x"), "secret")
        setTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val question = "Is your VPN turned on?"
        ActivityScenario.launch(InteractiveMainActivity::class.java).use {
            waitFor(question)
            click("VPN settings")
            assertEquals(Settings.ACTION_VPN_SETTINGS, Shadows.shadowOf(app).nextStartedActivity.action)
            // A failed command shows the reason and the same help next to its output.
            compose.onNode(hasSetTextAction()).performTextInput("uptime")
            compose.onNode(hasText("Run") and hasClickAction()).performClick()
            waitFor("Could not connect to 127.0.0.1")
            assertEquals(2, compose.onAllNodesWithText("VPN settings").fetchSemanticsNodes().size)

            setTransport(NetworkCapabilities.TRANSPORT_VPN)
            compose.onAllNodesWithText("Check").onFirst().performScrollTo().performClick()
            compose.waitUntil(90_000) {
                compose.onAllNodesWithText(question, substring = true).fetchSemanticsNodes().isEmpty()
            }
            waitFor("Server not reachable. Check the host")
            assertTrue(compose.onAllNodesWithText("VPN settings").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test fun onlyUnreachableServersHintAtTheVpn() {
        for (kind in SshFailureKind.entries) {
            assertEquals(kind == SshFailureKind.UNREACHABLE, shouldHintAtVpn(kind, vpnActive = false))
            assertFalse(shouldHintAtVpn(kind, vpnActive = true))
        }
    }

    @Test fun onlyConnectionsThatNeedAttentionAreShown() {
        val ok = ServiceStatus(CheckState.OK)
        val failed = ServiceStatus(CheckState.FAILED, "Reason")
        val project = ProjectConfig("app", "/srv/app", "", "", provider = GitProvider.Forgejo)
        fun ssh(status: ServiceStatus) = mapOf("default" to ServerConnection(sshStatus = status))
        var state by mutableStateOf(PocketDevState(servers = listOf(SshProfile("dev", username = "me")), selectedServerId = "default", connections = ssh(ok), forgejoStatus = failed, hasForgejoToken = true))
        fun shown(text: String): Boolean {
            compose.waitForIdle()
            return compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { ConnectionAttentionCard(state, {}, {}, {}, {}) } }
            assertFalse(shown("Forgejo") || shown("SSH"))
            state = state.copy(project = project)
            assertTrue(shown("Forgejo · Needs attention"))
            state = state.copy(forgejoStatus = ok, connections = ssh(ServiceStatus(CheckState.CHECKING)))
            assertFalse(shown("Forgejo") || shown("SSH"))
            state = state.copy(connections = ssh(failed))
            assertTrue(shown("SSH · Needs attention"))
            // Repeating the check keeps the row in place until it succeeds.
            state = state.copy(connections = ssh(ServiceStatus(CheckState.CHECKING)))
            assertTrue(shown("SSH · Checking"))
            state = state.copy(connections = ssh(ok))
            assertFalse(shown("SSH"))
        }
    }

    @Test fun storedPasswordIsNotSentToAnotherServer() {
        fun edit(mode: AuthMode, change: (ProfileEditorState) -> ProfileEditorState): Pair<Boolean, String?> {
            SshProfileRepository(app).save(SshProfile("127.0.0.1", 1, "me", "SHA256:x", mode), "stored")
            val vm = PocketDevViewModel(app, openedTabs(app))
            vm.openSetup()
            vm.updateEditor(change)
            return vm.saveEditor() to vm.state.value.editor.error
        }
        assertEquals(false to "Enter the password.", edit(AuthMode.PASSWORD) { it.copy(host = "127.0.0.2") })
        assertEquals(false to "Enter the password.", edit(AuthMode.PASSWORD) { it.copy(port = "2") })
        assertEquals("127.0.0.1", SshProfileRepository(app).load().servers.single().host)
        assertTrue(edit(AuthMode.PASSWORD) { it.copy(username = "other") }.first)
        assertTrue(edit(AuthMode.PASSWORD) { it.copy(host = "127.0.0.2", secret = "new") }.first)
        // A private key only signs; it never leaves the device.
        assertTrue(edit(AuthMode.PRIVATE_KEY) { it.copy(host = "127.0.0.2") }.first)
    }

    @Test fun forgejoTokenStaysWithItsInstance() {
        val vm = PocketDevViewModel(app, openedTabs(app))
        val first = RepositorySettings(ForgejoConfig("http://127.0.0.1:1", allowHttp = true))
        vm.saveRepositories(first, "token-1")
        assertTrue(vm.state.value.hasForgejoToken)
        assertFalse(app.getSharedPreferences("pocketdev-secrets", Context.MODE_PRIVATE).all.toString().contains("token-1"))
        await { vm.state.value.forgejoStatus.state == CheckState.FAILED }
        assertTrue(PocketDevViewModel(app, openedTabs(app)).state.value.hasForgejoToken)
        vm.saveRepositories(RepositorySettings(ForgejoConfig("http://127.0.0.1:2", allowHttp = true)))
        assertFalse(vm.state.value.hasForgejoToken)
        vm.saveRepositories(first)
        assertFalse(vm.state.value.hasForgejoToken)
    }
}
