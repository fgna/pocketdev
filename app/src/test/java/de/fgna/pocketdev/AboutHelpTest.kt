package de.fgna.pocketdev

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import de.fgna.pocketdev.ui.PocketDevTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AboutHelpTest {
    @get:Rule val compose = createComposeRule()

    @Test fun helpOpensTheSharedDocumentationIndex() {
        compose.setContent { PocketDevTheme { AboutPage(emptyList(), {}, {}) } }
        compose.onNodeWithText("Help and workflows").performScrollTo().performClick()
        val intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://github.com/fgna/pocketdev/blob/main/docs/README.md", intent.dataString)
    }
}
