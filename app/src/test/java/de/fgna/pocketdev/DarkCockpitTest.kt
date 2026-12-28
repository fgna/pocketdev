package de.fgna.pocketdev

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.fgna.pocketdev.checks.CheckRun
import de.fgna.pocketdev.checks.ChecksScreen
import de.fgna.pocketdev.checks.MergeRecord
import de.fgna.pocketdev.checks.MergeRevision
import de.fgna.pocketdev.checks.ProjectChecks
import de.fgna.pocketdev.transfer.FileTransferState
import de.fgna.pocketdev.transfer.TransferButtons
import de.fgna.pocketdev.transfer.PhoneTransferFile
import de.fgna.pocketdev.ui.SuggestedKey
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Only what makes sense now stands out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DarkCockpitTest {
    @get:Rule val compose = createComposeRule()

    private fun assertSuggested(vararg texts: String) {
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(texts.size)
        texts.forEach { compose.onNode(hasText(it) and SemanticsMatcher.expectValue(SuggestedKey, true)).assertIsEnabled() }
    }

    @Test fun filesSuggestOnlyAClearDirection() {
        var state by mutableStateOf(FileTransferState(phoneTreeUri = "content://folder"))
        compose.setContent { TransferButtons(state, {}, {}) }
        assertSuggested()
        state = state.copy(selectedServerFiles = setOf("a"))
        assertSuggested("Server → Phone")
        state = state.copy(selectedPhoneFiles = setOf("b"))
        assertSuggested()
        compose.onNodeWithText("Phone → Server").assertIsEnabled()
        state = state.copy(selectedServerFiles = emptySet())
        assertSuggested("Phone → Server")
        state = state.copy(pendingUploads = listOf(PhoneTransferFile("external.txt", 1, false, "content://external")))
        assertSuggested()
        state = state.copy(pendingUploads = emptyList(), canRetry = true)
        assertSuggested()
        state = state.copy(canRetry = false, busy = true)
        assertSuggested()
    }

    @Test fun theTerminalSuggestsSendingOnlyATypedReply() {
        compose.setContent { Column { TerminalInput(true, false, { _, _ -> }, {}, { _, _ -> }, {}) } }
        assertSuggested()
        compose.onNode(hasSetTextAction()).performTextInput("ls")
        assertSuggested("Send ↵")
    }

    @Test fun checksSuggestGetApkOnlyWhileTheAppLacksTheMerge() {
        var needed by mutableStateOf(true)
        val run = CheckRun(MergeRevision("feature", "a".repeat(40), "main", "b".repeat(40)), "", emptyList(), 1, 2, merged = MergeRecord("c".repeat(40), 3, true))
        compose.setContent {
            ChecksScreen("app", ProjectChecks(runs = listOf(run)), {}, "Workspace", {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, needsApk = needed)
        }
        assertSuggested("Get APK")
        needed = false
        assertSuggested()
        compose.onNodeWithText("Get APK").assertIsEnabled()
    }
}
