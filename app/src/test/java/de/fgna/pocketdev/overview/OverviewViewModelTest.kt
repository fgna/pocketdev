package de.fgna.pocketdev.overview

import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import de.fgna.pocketdev.openedTabs
import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.PocketDevViewModel
import de.fgna.pocketdev.data.ApkEvidenceStore
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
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

/** Real SSH, Git and Get APK; only the installed package is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class OverviewViewModelTest {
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

    private fun OverviewViewModel.refreshed(): Map<String, ProjectOverview> {
        refresh()
        await("refresh") { !state.value.refreshing }
        return state.value.projects.associateBy { it.projectId }
    }

    private fun LocalSshd.shell(script: String) {
        val process = ProcessBuilder("bash", "-c", script).directory(home).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
    }

    private fun checkout(sshd: LocalSshd, name: String) = sshd.shell(
        """
        git init -q --bare -b main $name.git; git clone -q $name.git $name 2>/dev/null; cd $name
        git config user.name t; git config user.email t@example.org
        echo build/ > .gitignore; echo one > source; git add .; git commit -q -m one; git push -q -u origin HEAD
        """.trimIndent(),
    )

    private fun publish(sshd: LocalSshd, name: String) = sshd.shell(
        "git clone -q $name.git other; cd other; echo two > source; git -c user.name=t -c user.email=t@example.org commit -q -am two; git push -q; cd ..; rm -r other",
    )

    private fun project(sshd: LocalSshd, name: String, profile: String, server: String = "default") = ProjectConfig(
        name, File(sshd.home, name).path, "true", "mkdir -p build/outputs/apk; cp source build/outputs/apk/app.apk",
        id = name, serverId = server, actionProfileId = profile,
    )

    @Test fun failedTestsSuppressTheSuggestionAfterReloadAndChangesOrPassingTestsRestoreIt() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        checkout(sshd, "weather")
        File(sshd.home, "weather/.git/info/exclude").appendText("\nlocal.properties\n")
        val config = project(sshd, "weather", "android-gradle").copy(testCommand = "test -e ../passing || { echo broken test; exit 7; }")
        ProjectConfigRepository(app).upsert(config)
        val workspace = PocketDevViewModel(app, openedTabs(app))
        val overview = OverviewViewModel(app)
        fun suggestion() = overview.refreshed().getValue("weather").suggestion()
        fun tests(getApk: Boolean) {
            if (getApk) workspace.getApk() else workspace.runTests()
            await("tests") { workspace.state.value.workflow != null && !workspace.state.value.command.running }
        }
        assertEquals(Suggestion.GET_APK, suggestion())
        tests(getApk = false)
        assertEquals(Suggestion.NONE, suggestion())
        // A fresh view model reads the persisted failure, rather than relying on a tab's last command.
        assertEquals(Suggestion.NONE, OverviewViewModel(app).refreshed().getValue("weather").suggestion())
        File(sshd.home, "weather/source").writeText("edit")
        assertEquals(Suggestion.GET_APK, suggestion())
        tests(getApk = true)
        assertEquals(Suggestion.NONE, suggestion())
        File(sshd.home, "passing").writeText("")
        tests(getApk = false)
        assertEquals(Suggestion.GET_APK, suggestion())
        File(sshd.home, "passing").delete()
        File(sshd.home, "weather/local.properties").writeText("changed=true")
        tests(getApk = false)
        assertEquals(Suggestion.NONE, suggestion())
        File(sshd.home, "weather/source").writeText("one\n")
        tests(getApk = false)
        assertEquals(Suggestion.NONE, suggestion())
        publish(sshd, "weather")
        assertEquals(Suggestion.GET_APK, suggestion())
    }

    /** #447 */
    @Test fun aMissingFolderIsOfferedForCloningUntilItExists() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        val projects = ProjectConfigRepository(app)
        projects.upsert(project(sshd, "weather", "android-gradle").copy(githubRepository = "example/weather-app"))
        projects.upsert(project(sshd, "notes", "docker-compose"))
        val overview = OverviewViewModel(app)
        val missing = overview.refreshed()
        assertEquals("example/weather-app", missing.getValue("weather").repository)
        assertEquals(Suggestion.CLONE, missing.getValue("weather").suggestion())
        assertEquals(Suggestion.CLONE, missing.getValue("weather").suggestionAfterGetApk(true))
        assertEquals(Suggestion.SET_FOLDER, missing.getValue("notes").suggestion())
        checkout(sshd, "weather")
        checkout(sshd, "notes")
        val there = overview.refreshed()
        assertEquals(Suggestion.GET_APK, there.getValue("weather").suggestion())
        assertEquals(Suggestion.NONE, there.getValue("notes").suggestion())
        assertFalse(there.values.any { it.folderMissing })
    }

    @Test fun incomingPullRequestsRefreshWithTheStatusAndSurviveReadingTheCachedReport() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        checkout(sshd, "weather")
        publish(sshd, "weather")
        val projects = ProjectConfigRepository(app)
        val config = project(sshd, "weather", "docker-compose").copy(githubRepository = "example/weather-app")
        projects.upsert(config)
        val tools = File(sshd.home, "tools").apply { mkdirs() }
        val metadata = File(sshd.home, "incoming")
        File(tools, "gh").apply {
            writeText("""
                #!/bin/bash
                case "${'$'}*" in
                  *associatedPullRequests*) test -f '$metadata' || exit 1; cat '$metadata' ;;
                  *) echo 'counts:2 0' ;;
                esac
            """.trimIndent() + "\n")
            setExecutable(true)
        }
        for (profile in listOf(".profile", ".zshenv")) File(sshd.home, profile).writeText("export PATH='$tools':\"${'$'}PATH\"\n")
        fun title(value: String) = metadata.writeText("incoming:{\"number\":12,\"title\":\"$value\"}\n")
        val overview = OverviewViewModel(app)
        fun refreshed() = overview.refreshed().getValue("weather")
        fun shown() = overview.state.value.projects.single()
        title("Rain forecasts")
        val first = refreshed()
        assertEquals(listOf(IncomingPullRequest(12, "Rain forecasts")), first.incomingPullRequests)
        assertEquals("https://github.com/example/weather-app/pulls", first.pullRequestsUrl)
        title("Updated forecasts")
        projects.upsert(config.copy(name = "Weather"))
        overview.rereadInstalled("weather")
        await("cached report") { shown().name == "Weather" }
        assertEquals(first.incomingPullRequests, shown().incomingPullRequests)
        assertEquals(listOf(IncomingPullRequest(12, "Updated forecasts")), refreshed().incomingPullRequests)
        metadata.delete()
        val unavailable = refreshed()
        assertEquals(emptyList<IncomingPullRequest>(), unavailable.incomingPullRequests)
        assertEquals("1 new commit on main", unavailable.headline)
        assertNull(unavailable.error)
        title("Rain forecasts")
        assertEquals(1, refreshed().incomingPullRequests.size)
        sshd.shell("cd weather && git pull -q")
        val current = refreshed()
        assertEquals(OverviewStatus.CURRENT, current.status)
        assertEquals(emptyList<IncomingPullRequest>(), current.incomingPullRequests)
    }

    /** #399 */
    @Test fun aConnectionThatIsLostDuringTheCheckIsReplacedWithoutShowingAnError() = LocalSshd().use { sshd ->
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        checkout(sshd, "service")
        ProjectConfigRepository(app).upsert(project(sshd, "service", "docker-compose"))
        val slow = File(sshd.home, "slow"); val waiting = File(sshd.home, "waiting")
        for (profile in listOf(".profile", ".zshenv")) File(sshd.home, profile).writeText("if [ -f '$slow' ]; then echo >> '$waiting'; sleep 30; fi\n")
        val overview = OverviewViewModel(app)
        fun checked(losses: Int): List<String?> {
            waiting.delete(); slow.createNewFile()
            val errors = mutableListOf<String?>()
            val watching = CoroutineScope(Dispatchers.Unconfined).launch { overview.state.collect { state -> errors += state.projects.filter { !it.checking }.map { it.error } } }
            overview.refresh()
            for (loss in 1..losses) {
                await("check $loss") { waiting.isFile && waiting.length() >= loss }
                if (loss == losses) slow.delete()
                sshd.dropConnections()
            }
            await("refresh") { !overview.state.value.refreshing }
            watching.cancel()
            return errors.distinct()
        }
        assertEquals(listOf<String?>(null), checked(losses = 1))
        assertEquals(OverviewStatus.CURRENT, overview.state.value.projects.single().status)
        checked(losses = 2)
        assertNotNull("a connection that is lost again is an error", overview.state.value.projects.single().error)
    }

    @Test fun everyStageIsProvenAndAFailedRefreshIsNotGreen() = LocalSshd().use { sshd ->
        LocalSshd().use { second ->
            SshProfileRepository(app).save(sshd.profile.copy(name = "first"), sshd.clientKey)
            SshProfileRepository(app).save(second.profile.copy(id = "two", name = "second"), second.clientKey)
            checkout(sshd, "phone"); checkout(second, "service")
            val projects = ProjectConfigRepository(app)
            projects.upsert(project(second, "service", "docker-compose", "two"))
            projects.upsert(project(sshd, "phone", "android-gradle"))
            val overview = OverviewViewModel(app)
            fun phone() = overview.refreshed().getValue("phone")

            val rows = overview.refreshed()
            assertEquals(OverviewStatus.CURRENT, rows.getValue("service").status)
            assertEquals("second", rows.getValue("service").server)
            assertFalse(rows.getValue("service").android)
            assertNull("no provider access means unknown", rows.getValue("service").issues)
            assertEquals(rows.toString(), OverviewStatus.BUILD, rows.getValue("phone").status)

            val vm = PocketDevViewModel(app, openedTabs(app))
            fun getApk() {
                vm.getApkFor("phone")
                val tab = vm.state.value.tabSelection.activeTab!!
                assertEquals("phone", tab.projectId)
                await("Get APK ${vm.state.value.sessions[tab.id]}") {
                    vm.state.value.sessions[tab.id]?.workflow?.stages?.last()?.status == StageStatus.PASSED
                }
            }
            getApk()
            assertEquals("not an actual APK, so its package is unknown", OverviewStatus.UNKNOWN, phone().status)

            val store = ApkEvidenceStore(app)
            val server = SshProfileRepository(app).find("default")!!
            val config = projects.load().projects.first { it.id == "phone" }
            store.save(server, config, store.load(server, config).withPackage("build/outputs/apk/app.apk", "org.example.phone"))
            assertEquals(OverviewStatus.INSTALL, phone().status)
            val installed = File(app.filesDir, "base.apk").apply { writeText("one\n") }
            Shadows.shadowOf(app.packageManager).installPackage(PackageInfo().apply {
                packageName = "org.example.phone"
                applicationInfo = ApplicationInfo().apply { packageName = "org.example.phone"; sourceDir = installed.path }
            })
            assertEquals("Latest APK is installed", phone().headline)

            publish(sshd, "phone")
            assertEquals("1 new commit on main", phone().headline)
            vm.closeTab(vm.state.value.activeTabId!!)
            getApk()
            assertEquals("Latest APK is not installed yet", phone().headline)
            installed.writeText("two\n")
            assertEquals(OverviewStatus.CURRENT, phone().status)
            installed.writeText("someone else's build")
            assertEquals(OverviewStatus.UNKNOWN, phone().status)
            fun shown() = overview.state.value.projects.first { it.projectId == "phone" }
            // Returning from the installer needs no server.
            val checkedAt = shown().checkedAtMs
            installed.writeText("two\n")
            overview.rereadInstalled("phone")
            await("installed app") { shown().status == OverviewStatus.CURRENT }
            assertEquals(checkedAt, shown().checkedAtMs)
            // Another app replaces the installed one while PocketDev is open.
            val packages = Shadows.shadowOf(app.packageManager)
            packages.installPackage(PackageInfo().apply {
                packageName = "org.example.store"
                applicationInfo = ApplicationInfo().apply { packageName = "org.example.store"; nonLocalizedLabel = "Example Store" }
            })
            fun replaced(content: String, installer: String) {
                installed.writeText(content)
                packages.setInstallSourceInfo("org.example.phone", installer, installer)
                app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REPLACED, Uri.parse("package:org.example.phone")))
            }
            replaced("one\n", "org.example.store")
            await("other installer") { shown().status == OverviewStatus.INSTALL }
            assertEquals("Example Store", shown().steps!!.install.by?.name)
            replaced("two\n", "org.example.store")
            await("update by the other installer") { shown().status == OverviewStatus.CURRENT }
            assertEquals("Example Store", shown().steps!!.install.by?.name)
            replaced("two\n", app.packageName)
            await("own installation") { shown().steps!!.install.by == null }
            assertEquals(checkedAt, shown().checkedAtMs)
            // A single project can be checked alone.
            val service = overview.state.value.projects.first { it.projectId == "service" }
            sshd.shell("echo edit > phone/source")
            overview.refresh("phone")
            await("one project") { shown().let { !it.checking && "local edits" in it.steps!!.sync.text } }
            assertSame(service, overview.state.value.projects.first { it.projectId == "service" })
            sshd.shell("cd phone && git checkout -q source")

            sshd.shell("mv phone.git gone")
            val offline = phone()
            assertEquals(OverviewStatus.UNKNOWN, offline.status)
            assertNotNull(offline.error)
            assertEquals("the older values stay visible", StepState.CURRENT, offline.steps!!.sync.state)
            assertEquals(OverviewStatus.CURRENT, overview.state.value.projects.first { it.projectId == "service" }.status)

            overview.sortBy(OverviewSort.NAME)
            assertEquals(listOf("phone", "service"), overview.state.value.projects.map { it.name })
            overview.sortBy(OverviewSort.NAME)
            // After a restart the order is kept and older values wait for confirmation.
            val restarted = OverviewViewModel(app)
            assertEquals(OverviewSort.NAME to true, restarted.state.value.let { it.sort to it.descending })
            restarted.refresh()
            await("rows") { restarted.state.value.projects.isNotEmpty() }
            assertEquals(listOf("service", "phone"), restarted.state.value.projects.map { it.name })
            await("refresh") { !restarted.state.value.refreshing }

            // Opening the app again checks only after a while, or soon if something failed.
            fun reopened(minutes: Long): Boolean {
                android.os.SystemClock.setCurrentTimeMillis(android.os.SystemClock.elapsedRealtime() + minutes * 60_000)
                restarted.refreshIfOlder()
                return restarted.state.value.refreshing.also { await("reopened") { !restarted.state.value.refreshing } }
            }
            // #399: an old error does not look like the result of the check that still runs.
            val during = mutableListOf<OverviewState>()
            val watching = CoroutineScope(Dispatchers.Unconfined).launch { restarted.state.collect { during += it } }
            assertTrue("phone is offline", reopened(1))
            watching.cancel()
            fun shownDuring(id: String) = during.filter { it.refreshing }.drop(1).map { state -> state.projects.first { it.projectId == id }.checking }
            assertTrue(shownDuring("phone").first())
            assertFalse("what is known stays visible", true in shownDuring("service"))
            assertNotNull(restarted.state.value.projects.first { it.projectId == "phone" }.error)
            sshd.shell("mv gone phone.git")
            assertTrue(reopened(1))
            assertEquals(listOf(null, null), restarted.state.value.projects.map { it.error })
            assertFalse(reopened(1))
            assertTrue(reopened(5))

            // The Android buttons alone do not make a project an app.
            projects.upsert(config.copy(id = "tool", name = "tool", buildCommand = "(cd android && ./gradlew assembleDebug)", remotePath = File(sshd.home, "tool").path))
            checkout(sshd, "tool")
            fun tool() = overview.refreshed().getValue("tool")
            assertEquals(StepState.NOT_APPLICABLE to OverviewStatus.CURRENT, tool().let { it.steps!!.build.state to it.status })
            assertFalse(tool().android)
            File(sshd.home, "tool/build.gradle").writeText("plugins { id 'com.android.application' }")
            assertEquals(true to "No APK built yet", tool().let { it.android to it.steps!!.build.text })

            // Another folder is another checkout, so nothing known about the old one may be shown.
            projects.upsert(config.copy(remotePath = "/nowhere"))
            assertEquals("The project folder does not exist on the server", overview.refreshed().getValue("phone").steps!!.sync.text)
        }
    }
}
