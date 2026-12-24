package de.fgna.pocketdev

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.SavedStateHandle
import de.fgna.pocketdev.artifact.ArtifactDownloadState
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.CommandUiState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Issue155Application::class)
// Robolectric installs Conscrypt as a JVM-wide JCA provider by default; that breaks
// SSHJ's PKCS8 key parsing in tests that later run in the same JVM (Issue89LocalPortForwardTest).
@ConscryptMode(ConscryptMode.Mode.OFF)
class Issue155ProjectEditorTest {
    private lateinit var application: Issue155Application
    private lateinit var repository: ProjectConfigRepository
    private val project = ProjectConfig(
        id = "existing-project", name = "Scenes", remotePath = "/srv/scenes",
        testCommand = "./gradlew customTest", buildCommand = "./gradlew assembleRelease",
        githubRepository = "fgna/lightscenes", commandFavorites = listOf("pwd"),
        apkPath = "app/build/outputs/apk/debug/app-debug.apk", webPage = "8790",
    )
    private val other = project.copy(
        id = "other-project", name = "Other", remotePath = "/srv/other",
        testCommand = "./test-other.sh", buildCommand = "./build-other.sh",
    )

    @Before fun seedProjects() {
        application = RuntimeEnvironment.getApplication() as Issue155Application
        application.saveFailure = Issue155Application.SaveFailure.NONE
        listOf("pocketdev-projects", "pocketdev-project", "pocketdev-profile",
            "pocketdev-secrets", "pocketdev-action-profiles").forEach {
            check(application.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit())
        }
        repository = ProjectConfigRepository(application)
        repository.upsert(project)
        repository.upsert(other, makeActive = false)
    }

    private fun viewModel() = PocketDevViewModel(application, SavedStateHandle())

    @Test fun oneSaveUpdatesSameProjectDismissesAndSurvivesReopeningAndColdPreferences() {
        val vm = viewModel()
        vm.openProjectEditor()
        vm.updateProjectEditor { editor ->
            editor.copy(
                name = " Renamed scenes ",
                // The old dialog rejected this although the save path accepted it.
                apkPath = " ${project.apkPath} ",
                actions = editor.actions.map {
                    when (it.id) {
                        "test" -> it.copy(command = "./gradlew issue155Test\nprintf 'done'", enabled = false)
                        else -> it
                    }
                }.reversed(),
            )
        }
        assertNull(vm.state.value.projectEditor.validationError(vm.state.value.actionProfiles))
        vm.saveProjectEditor()

        val saved = vm.state.value
        assertFalse(saved.projectEditorOpen)
        assertNull(saved.projectEditorId)
        assertEquals(project.id, saved.project?.id)
        assertEquals(2, saved.projects.size)
        assertEquals(2, saved.projects.map { it.id }.distinct().size)
        assertEquals(other, saved.projects.single { it.id == other.id })
        val updated = saved.projects.single { it.id == project.id }
        assertEquals("Renamed scenes", updated.name)
        assertEquals("./gradlew issue155Test\nprintf 'done'", updated.testCommand)
        assertEquals(project.buildCommand, updated.buildCommand)
        assertEquals(project.apkPath, updated.apkPath)
        assertEquals(project.webPage, updated.webPage)
        assertEquals(project.commandFavorites, updated.commandFavorites)
        assertEquals(project.remotePath, updated.remotePath)
        assertEquals(saved.projects, ProjectConfigRepository(application).load().projects)

        vm.openProjectEditor()
        assertEquals(project.id, vm.state.value.projectEditorId)
        assertEquals(updated.name, vm.state.value.projectEditor.name)
        val expectedActions = ProjectCommandBuilder.configuredActions(updated)
        assertEquals(expectedActions, vm.state.value.projectEditor.actions)
        assertFalse(expectedActions.single { it.id == "test" }.enabled)
        assertEquals(listOf("build", "test", "git-status"), expectedActions.map { it.id })

        // Drop Android's process-wide preferences cache: a new VM must read the
        // committed XML, rather than passing only because of SharedPreferences memory.
        Class.forName("android.app.ContextImpl").getDeclaredField("sSharedPrefsCache").apply {
            isAccessible = true
            set(null, null)
        }
        val restarted = viewModel()
        repository = ProjectConfigRepository(application)
        assertEquals(saved.projects, restarted.state.value.projects)
        restarted.openProjectEditor()
        assertEquals(project.id, restarted.state.value.projectEditorId)
        assertEquals(updated.name, restarted.state.value.projectEditor.name)
        assertEquals(expectedActions, restarted.state.value.projectEditor.actions)

        // A second edit after recreation must still update, never insert a copy.
        restarted.updateProjectEditor { it.copy(name = "Second edit") }
        restarted.saveProjectEditor()
        assertFalse(restarted.state.value.projectEditorOpen)
        assertEquals(2, repository.load().projects.size)
        assertEquals("Second edit", repository.load().projects.single { it.id == project.id }.name)
        assertEquals(other, repository.load().projects.single { it.id == other.id })
    }

    @Test fun invalidSettingsStayOpenWithEditsAndActionableValidation() {
        val invalidEdits: List<(ProjectEditorState) -> ProjectEditorState> = listOf(
            { it.copy(name = " ") },
            { it.copy(remotePath = "relative/path") },
            { it.copy(remotePath = "/") },
            { it.copy(githubRepository = "owner/repo name") },
            { it.copy(apkPath = "../outside.apk") },
            { it.copy(actions = it.actions.map { action -> action.copy(command = " ") }) },
            { it.copy(actions = it.actions + it.actions.first()) },
            { it.copy(actionProfileId = "missing-profile") },
        )
        val vm = viewModel()
        invalidEdits.forEach { edit ->
            vm.openProjectEditor()
            vm.updateProjectEditor(edit)
            val draft = vm.state.value.projectEditor
            assertFalse(draft.validationError(vm.state.value.actionProfiles).isNullOrBlank())
            vm.saveProjectEditor()
            val rejected = vm.state.value
            assertTrue(rejected.projectEditorOpen)
            assertEquals(project.id, rejected.projectEditorId)
            assertFalse(rejected.projectEditor.error.isNullOrBlank())
            assertEquals(draft, rejected.projectEditor.copy(error = null))
            assertEquals(listOf(project, other), repository.load().projects)
        }
    }

    @Test fun failedOrThrowingWriteKeepsEditorOpenAndAllowsRetry() {
        for (failure in listOf(Issue155Application.SaveFailure.REJECT, Issue155Application.SaveFailure.THROW)) {
            val vm = viewModel()
            vm.openProjectEditor()
            val name = "Retry $failure"
            vm.updateProjectEditor { it.copy(name = name) }
            val before = vm.state.value.projects
            application.saveFailure = failure
            vm.saveProjectEditor()
            assertTrue(vm.state.value.projectEditorOpen)
            assertEquals(project.id, vm.state.value.projectEditorId)
            assertEquals(name, vm.state.value.projectEditor.name)
            assertTrue(vm.state.value.projectEditor.error.orEmpty().contains("try again", ignoreCase = true))
            assertEquals(before, vm.state.value.projects)
            assertEquals(before, repository.load().projects)

            application.saveFailure = Issue155Application.SaveFailure.NONE
            vm.saveProjectEditor()
            assertFalse(vm.state.value.projectEditorOpen)
            assertEquals(2, repository.load().projects.size)
            assertEquals(name, repository.load().projects.single { it.id == project.id }.name)
        }
    }

    @Test fun failedWritesOutsideTheEditorKeepStateAndShowARetryableError() {
        for (failure in listOf(Issue155Application.SaveFailure.REJECT, Issue155Application.SaveFailure.THROW)) {
            val vm = viewModel()
            val tabId = vm.state.value.activeTabId!!
            val apk = "app/build/outputs/apk/release/app-release.apk"
            setState(vm) { it.copy(pendingApkChoices = listOf(apk), pendingApkTabId = tabId) }
            val projects = vm.state.value.projects
            application.saveFailure = failure

            vm.setCommandFavorite(project.id, "./gradlew lint", saved = true)
            assertEquals(projects, vm.state.value.projects)
            assertTrue(vm.state.value.command.favoriteError.orEmpty().contains("try again", ignoreCase = true))

            vm.chooseApk(apk)
            assertEquals(projects, vm.state.value.projects)
            assertEquals(listOf(apk), vm.state.value.pendingApkChoices)
            assertTrue(vm.state.value.artifact.error.orEmpty().contains("try again", ignoreCase = true))

            vm.deleteCurrentProject()
            assertEquals(projects, vm.state.value.projects)
            assertEquals(project.id, vm.state.value.project?.id)
            assertTrue(vm.state.value.projectEditor.error.orEmpty().contains("try again", ignoreCase = true))
            assertEquals(projects, repository.load().projects)

            application.saveFailure = Issue155Application.SaveFailure.NONE
            vm.setCommandFavorite(project.id, "./gradlew lint", saved = true)
            assertNull(vm.state.value.command.favoriteError)
            assertTrue("./gradlew lint" in repository.load().projects.single { it.id == project.id }.commandFavorites)
            vm.deleteCurrentProject()
            assertEquals(listOf(other.id), repository.load().projects.map { it.id })
            repository.upsert(project)
        }
    }

    @Test fun aRejectedWriteNeverLeaksIntoTheNextSuccessfulOne() {
        val vm = viewModel()
        application.saveFailure = Issue155Application.SaveFailure.REJECT
        vm.deleteCurrentProject()
        assertEquals(listOf(project, other), repository.load().projects)
        application.saveFailure = Issue155Application.SaveFailure.NONE
        vm.setCommandFavorite(other.id, "./gradlew lint", saved = true)
        assertEquals(listOf(project.id, other.id), repository.load().projects.map { it.id })
        assertEquals(listOf(project.id, other.id), ProjectConfigRepository(application).load().projects.map { it.id })
    }

    @Test fun aRefusedLegacyMigrationStartsTheAppAndIsRetried() {
        check(application.getSharedPreferences("pocketdev-projects", Context.MODE_PRIVATE).edit().clear().commit())
        check(application.getSharedPreferences("pocketdev-project", Context.MODE_PRIVATE).edit()
            .putString("name", "Legacy").putString("remotePath", "/srv/legacy").commit())
        application.saveFailure = Issue155Application.SaveFailure.REJECT
        val vm = viewModel()
        assertEquals(listOf("Legacy"), vm.state.value.projects.map { it.name })
        val shownId = vm.state.value.projects.single().id
        val stored = application.getSharedPreferences("pocketdev-projects", Context.MODE_PRIVATE)
        assertFalse("a refused migration stays pending", stored.getBoolean("legacyMigrated", false))
        assertEquals(listOf(shownId), ProjectConfigRepository(application).load().projects.map { it.id })
        // Once storage recovers, an edit of the shown project updates it instead of adding a second one.
        application.saveFailure = Issue155Application.SaveFailure.NONE
        vm.setCommandFavorite(shownId, "./gradlew lint", saved = true)
        assertEquals(listOf(shownId), repository.load().projects.map { it.id })
        assertTrue("./gradlew lint" in repository.load().projects.single().commandFavorites)
        vm.selectTab(vm.state.value.activeTabId!!)
        assertEquals(listOf("Legacy"), viewModel().state.value.projects.map { it.name })
        assertTrue(stored.getBoolean("legacyMigrated", false))
        assertEquals(listOf("/srv/legacy"), ProjectConfigRepository(application).load().projects.map { it.remotePath })
    }

    @Test fun busyDuplicateTabRejectsSaveWithoutTouchingCommandOrDownload() {
        for (downloading in listOf(false, true)) {
            val vm = viewModel()
            vm.openTab(project.id)
            val duplicateId = vm.state.value.activeTabId!!
            vm.selectTab(project.id)
            setSession(vm, duplicateId, ProjectSessionState(
                command = CommandUiState(command = "./build.sh", running = !downloading),
                artifact = ArtifactDownloadState(downloading = downloading),
                workingDirectory = "/srv/scenes/android",
            ))
            vm.openProjectEditor()
            vm.updateProjectEditor { it.copy(name = "Must wait") }
            val sessions = vm.state.value.sessions
            vm.saveProjectEditor()
            assertTrue(vm.state.value.projectEditorOpen)
            assertEquals("Must wait", vm.state.value.projectEditor.name)
            assertTrue(vm.state.value.projectEditor.error.orEmpty().contains("finish"))
            assertEquals(sessions, vm.state.value.sessions)
            assertEquals(listOf(project, other), repository.load().projects)
        }
    }

    @Test fun anotherProjectsWorkDoesNotBlockSaveOrGetModified() {
        val vm = viewModel()
        val busy = ProjectSessionState(
            command = CommandUiState(command = "./other-build.sh", running = true),
            artifact = ArtifactDownloadState(downloading = true),
            workingDirectory = "/srv/other/subdir",
        )
        setSession(vm, other.id, busy)
        setSession(vm, project.id, ProjectSessionState(workingDirectory = "/srv/scenes/android"))
        vm.openProjectEditor()
        assertEquals(project.remotePath, vm.state.value.projectEditor.remotePath)
        vm.updateProjectEditor { it.copy(name = "Safe edit") }
        vm.saveProjectEditor()
        assertFalse(vm.state.value.projectEditorOpen)
        assertEquals(busy, vm.state.value.sessions[other.id])
        assertEquals("/srv/scenes/android", vm.state.value.currentWorkingDirectory)
        assertEquals(project.remotePath, repository.load().projects.single { it.id == project.id }.remotePath)
        assertEquals(other, repository.load().projects.single { it.id == other.id })
    }

    @Suppress("UNCHECKED_CAST")
    private fun setState(vm: PocketDevViewModel, transform: (PocketDevState) -> PocketDevState) {
        val field = PocketDevViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        val flow = field.get(vm) as MutableStateFlow<PocketDevState>
        flow.value = transform(flow.value)
    }

    // Seed live execution state without making an SSH connection. Production state
    // stays read-only; only these tests access its backing flow.
    @Suppress("UNCHECKED_CAST")
    private fun setSession(vm: PocketDevViewModel, tabId: String, session: ProjectSessionState) {
        val field = PocketDevViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        val flow = field.get(vm) as MutableStateFlow<PocketDevState>
        flow.value = flow.value.copy(sessions = flow.value.sessions + (tabId to session))
    }
}

class Issue155Application : Application() {
    enum class SaveFailure { NONE, REJECT, THROW }
    var saveFailure = SaveFailure.NONE

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val prefs = super.getSharedPreferences(name, mode)
        if (name != "pocketdev-projects") return prefs
        return object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                val editor = prefs.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                        editor.putString(key, value)
                        return this
                    }

                    override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                        editor.putBoolean(key, value)
                        return this
                    }

                    override fun commit(): Boolean = when (saveFailure) {
                        SaveFailure.NONE -> editor.commit()
                        // Like Android's SharedPreferencesImpl: memory changes first, then the disk write fails.
                        SaveFailure.REJECT -> { editor.commit(); false }
                        SaveFailure.THROW -> throw IllegalStateException()
                    }
                }
            }
        }
    }
}
