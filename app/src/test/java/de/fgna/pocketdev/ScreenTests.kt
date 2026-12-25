package de.fgna.pocketdev

import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider

/** AndroidX keeps the first application of the process, so later tests would see the settings of earlier ones. */
internal fun forgetEarlierApplication() =
    ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)

/** The state after every stored project was opened, with the active one on top. */
internal fun openedTabs(app: android.app.Application): androidx.lifecycle.SavedStateHandle {
    val stored = de.fgna.pocketdev.data.ProjectConfigRepository(app).load()
    val ids = ArrayList(stored.projects.map { it.id })
    return androidx.lifecycle.SavedStateHandle(mapOf("tabs.ids" to ids, "tabs.projects" to ids, "tabs.active" to stored.activeProject?.id))
}

/** Opens a project in the overview. The middle of its card may be covered by a button. */
internal fun androidx.compose.ui.test.SemanticsNodeInteractionsProvider.openProject(name: String) {
    onNode(androidx.compose.ui.test.hasText(name).and(androidx.compose.ui.test.hasClickAction())).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
}
