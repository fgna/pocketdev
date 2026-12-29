package de.fgna.pocketdev

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import de.fgna.pocketdev.transfer.FileTransferScreen
import de.fgna.pocketdev.transfer.FileTransferViewModel
import java.io.File
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.ui.LocalNightshiftShown
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.PocketDevTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** #448: large fonts and commands that have to reach the server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w360dp-h740dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReadablePagesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun allTabsAreReadableAndStayInPlace() {
        var font by mutableStateOf(1f)
        var nightshift by mutableStateOf(false)
        var selected by mutableStateOf("Overview")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font), LocalNightshiftShown provides nightshift) {
                PocketDevTheme { Box(Modifier.width(360.dp)) { PocketDevTabs(selected) { selected = it } } }
            }
        }
        for (withNightshift in listOf(false, true)) for (scale in listOf(1f, 1.3f, 2f)) {
            nightshift = withNightshift
            font = scale
            val pages = listOfNotNull("Overview", "Workspace", "Nightshift".takeIf { withNightshift }, "More")
            fun places() = pages.map { page -> compose.onNodeWithText(page).fetchSemanticsNode().boundsInRoot }
            val before = places()
            pages.forEachIndexed { index, page ->
                val node = compose.onNodeWithText(page, useUnmergedTree = true).assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val text = layouts.single()
                assertTrue("$page does not fit its tab at $scale", text.multiParagraph.maxIntrinsicWidth <= before[index].width)
                // A larger font never makes the names smaller than the normal one.
                assertTrue(text.layoutInput.style.fontSize.value * scale >= 14f)
                compose.onNodeWithText(page).performClick().assertIsSelected()
                assertEquals(before, places())
            }
        }
    }

    @Test fun theFilesPageNamesTheServerFolderOnce() {
        val vm = FileTransferViewModel(RuntimeEnvironment.getApplication())
        compose.setContent { PocketDevTheme { FileTransferScreen({}, vm) } }
        System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
            File(folder, "files-after.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val path = vm.state.value.serverPath
        compose.onAllNodesWithText(path, substring = true).assertCountEquals(1)
        compose.onNode(hasSetTextAction() and hasText("Change folder")).assertExists()
        compose.onNodeWithText("Existing files are kept", substring = true).assertExists()
        for (action in listOf("Choose files to upload", "Server → Phone", "Phone → Server", "Refresh")) compose.onNodeWithText(action).assertExists()
    }

    @Test fun theFingerprintCommandIsCopiedAndTrustStaysADecision() {
        var trusted = 0
        compose.setContent { PocketDevTheme { SshFingerprintDialog("SHA256:abc", "devbox", { trusted++ }, {}) } }
        compose.onNodeWithText("Copy command").performClick()
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("sh -c 'for f in /etc/ssh/ssh_host_*.pub; do ssh-keygen -lf \$f; done'", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertEquals(0, trusted)
        compose.onNodeWithText("Trust and connect").performClick()
        assertEquals(1, trusted)
    }
}
