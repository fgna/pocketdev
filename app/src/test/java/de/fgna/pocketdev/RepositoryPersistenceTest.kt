package de.fgna.pocketdev

import androidx.lifecycle.SavedStateHandle
import de.fgna.pocketdev.project.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RepositoryPersistenceTest {
    @Test fun mixedProvidersAndDefaultSurviveRestartAndRemoval() {
        fun restart() = PocketDevViewModel(RuntimeEnvironment.getApplication(), SavedStateHandle())
        val vm = restart()
        val settings = RepositorySettings(ForgejoConfig("http://forge:3000", 2222, true), GitProvider.Forgejo)
        vm.saveRepositories(settings)
        for (provider in listOf(GitProvider.Forgejo, GitProvider.GitHub)) {
            vm.openNewProjectEditor()
            assertEquals(GitProvider.Forgejo, vm.state.value.projectEditor.provider)
            vm.updateProjectEditor { it.copy(name = provider.name, remotePath = "/$provider", provider = provider, githubRepository = "me/app") }
            vm.saveProjectEditor()
            assertFalse(vm.state.value.projectEditorOpen)
        }
        val fresh = restart()
        assertEquals(settings, fresh.state.value.repositories)
        assertEquals(setOf(GitProvider.GitHub, GitProvider.Forgejo), fresh.state.value.projects.map { it.provider }.toSet())
        fresh.saveRepositories(RepositorySettings())
        val removed = restart()
        removed.selectProject(removed.state.value.projects.first { it.provider == GitProvider.Forgejo }.id)
        removed.openProjectEditor()
        assertEquals(GitProvider.Forgejo, removed.state.value.projectEditor.provider)
        removed.saveProjectEditor()
        assertEquals(RepositorySettings.MISSING, removed.state.value.projectEditor.error)
    }
}
