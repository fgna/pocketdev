package de.fgna.pocketdev

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.waitUntilAtLeastOneExists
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

/** Opens a project in the overview once it is listed. The middle of its card may be covered by a button. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeTestRule.openProject(name: String) {
    val card = hasText(name) and hasClickAction()
    waitUntil(90_000) {
        onAllNodes(card).fetchSemanticsNodes().isNotEmpty().also { shown ->
            // Projects that are up to date may be folded.
            if (!shown) onAllNodes(hasText("up to date", substring = true) and hasClickAction()).run { if (fetchSemanticsNodes().isNotEmpty()) onFirst().performSemanticsAction(SemanticsActions.OnClick) }
        }
    }
    onNode(card).performSemanticsAction(SemanticsActions.OnClick)
}

/** Opens or closes the details of the project in the workspace. */
internal fun ComposeTestRule.toggleDetails() {
    fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsActions.OnClick)?.label
    val header = SemanticsMatcher("header") { label(it) == "Show details" || label(it) == "Hide details" }
    val before = label(onNode(header).fetchSemanticsNode())
    onNode(header).performSemanticsAction(SemanticsActions.OnClick)
    waitUntil(90_000) { label(onNode(header).fetchSemanticsNode()) != before }
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeTestRule.waitForOverview() = waitUntilAtLeastOneExists(hasContentDescription("Sort projects"), 90_000)
