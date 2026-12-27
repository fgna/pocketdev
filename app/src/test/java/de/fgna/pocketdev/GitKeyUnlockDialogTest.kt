package de.fgna.pocketdev

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GitKeyUnlockDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun passphraseCanBeRevealedAndHiddenWithoutChangingIt() {
        var open by mutableStateOf(true)
        val submitted = mutableListOf<String>()
        val secret = "sample123"
        val field = compose.onNode(hasSetTextAction())
        compose.setContent {
            if (open) GitKeyUnlockDialog(
                onDismiss = { open = false },
                onUnlock = { submitted += it; open = false },
            )
        }

        fun assertDisplayedText(expected: String) {
            field.assert(hasText(expected, substring = false)
                .or(hasTextExactly(expected, includeEditableText = true))
                .or(SemanticsMatcher("editable text is '$expected'") {
                    it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text == expected
                }))
        }

        compose.onNodeWithContentDescription("Show passphrase").assertIsDisplayed()
        field.performTextInput(secret)
        assertDisplayedText("•".repeat(secret.length))
        compose.onNodeWithContentDescription("Show passphrase").performClick()
        assertDisplayedText(secret)
        compose.onNodeWithContentDescription("Hide passphrase").performClick()
        assertDisplayedText("•".repeat(secret.length))
        compose.onNodeWithText("Unlock").performClick()
        compose.runOnIdle { assertEquals(listOf(secret), submitted); open = true }

        compose.onNodeWithContentDescription("Show passphrase").assertIsDisplayed()
        compose.onNodeWithText("Unlock").assertIsNotEnabled()
        field.performTextInput("new")
        compose.onNodeWithContentDescription("Show passphrase").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { open = true }
        compose.onNodeWithContentDescription("Show passphrase").assertIsDisplayed()
        compose.onNodeWithText("Unlock").assertIsNotEnabled()
    }
}
