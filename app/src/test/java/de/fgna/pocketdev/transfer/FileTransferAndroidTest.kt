package de.fgna.pocketdev.transfer

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.DragEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.ui.PocketDevTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.shadows.ShadowView

/** Capture the actual platform call; Robolectric has no system drag receiver. */
@Implements(View::class)
open class RecordingDragView : ShadowView() {
    @Implementation
    protected fun startDragAndDrop(data: ClipData, shadow: View.DragShadowBuilder, localState: Any?, flags: Int): Boolean {
        clip = data
        dragFlags = flags
        return true
    }
    companion object {
        var clip: ClipData? = null
        var dragFlags: Int = 0
    }
}

@Implements(android.view.ViewGroup::class)
class RecordingDragViewGroup : RecordingDragView()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FolderGrantApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class FileTransferAndroidTest {
    @get:Rule val compose = createComposeRule()
    private val first = Uri.parse("content://${FolderProvider.AUTHORITY}/document/root%2Fone.txt")
    private val second = Uri.parse("content://${FolderProvider.AUTHORITY}/document/root%2Ftwo.txt")

    @Test fun shareAndDragClipsContainEveryFileAndOnlyGrantReadAccess() {
        val app = RuntimeEnvironment.getApplication()
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
        val uris = listOf(first, second)
        val share = fileShareIntent(app, uris)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, share.action)
        assertEquals("*/*", share.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, share.flags)
        assertEquals(uris, share.sharedFileUris())
        assertEquals(uris, share.clipData.fileUris())
        val single = fileShareIntent(app, listOf(first))
        assertEquals(Intent.ACTION_SEND, single.action)
        assertEquals(listOf(first), single.sharedFileUris())
        assertTrue(Intent(Intent.ACTION_VIEW).setData(first).sharedFileUris().isEmpty())
        assertTrue(ClipData.newPlainText("text", "https://example.com/file").fileUris().isEmpty())
        assertTrue(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///private.txt")).sharedFileUris().isEmpty())
    }

    @Test fun pickerImportsABatchAndPhoneSelectionKeepsTransferActionsVisible() {
        val app = RuntimeEnvironment.getApplication()
        de.fgna.pocketdev.FakeAndroidKeyStore.install()
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
        java.io.File(FolderProvider.folder(app), "one.txt").writeText("one")
        java.io.File(FolderProvider.folder(app), "two.txt").writeText("two")
        val vm = FileTransferViewModel(app)
        vm.setPhoneTree(android.provider.DocumentsContract.buildTreeDocumentUri(FolderProvider.AUTHORITY, "root"))
        lateinit var activity: android.app.Activity
        compose.setContent {
            activity = androidx.activity.compose.LocalActivity.current!!
            PocketDevTheme { FileTransferScreen({}, vm) }
        }
        compose.waitUntil(10_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            !vm.state.value.busy && vm.state.value.phoneFiles.size == 2
        }
        compose.onNodeWithText("one.txt · 3 B").performScrollTo().performClick()
        compose.onNodeWithText("one.txt · 3 B").assertIsToggleable().assertIsOn()
        compose.onNodeWithText("Phone → Server").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Share selected").performScrollTo().performClick()
        val chooser = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION") val shared = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(listOf(Uri.parse(vm.state.value.phoneFiles.first { it.name == "one.txt" }.uri)), shared.sharedFileUris())
        compose.onNodeWithText("Choose files to upload").performScrollTo().performClick()
        val picker = org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        assertTrue(picker.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        val result = Intent().apply { clipData = fileClip(app, listOf(first, second)); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        compose.runOnIdle {
            (activity as androidx.activity.ComponentActivity).activityResultRegistry.dispatchResult(picker.requestCode, android.app.Activity.RESULT_OK, result)
        }
        try {
            compose.waitUntil(10_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.state.value.busy && vm.state.value.pendingUploads.size == 2
            }
        } catch (error: Exception) { throw AssertionError(vm.state.value.toString(), error) }
        compose.onNodeWithText("Upload prepared files").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Discard prepared files").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(vm.state.value.pendingUploads.isEmpty()) }
    }

    /** Send real View drag events through Compose, as Android does for a compatible source app. */
    @Test fun dropTargetReceivesMultipleUrisAndRejectsBusyAndTextDrops() {
        lateinit var view: View
        var enabled by mutableStateOf(true)
        val received = mutableListOf<List<Uri>>()
        compose.setContent {
            view = LocalView.current
            PocketDevTheme {
                UploadDropTarget(enabled, "/srv/files") { uris, consumed -> received += uris; consumed() }
            }
        }
        val clip = ClipData("files", arrayOf("application/octet-stream"), ClipData.Item(first)).apply { addItem(ClipData.Item(second)) }
        fun drop(data: ClipData) {
            val center = compose.onNodeWithText("Drop files here to upload").fetchSemanticsNode().boundsInRoot.center
            compose.runOnIdle {
                fun dispatch(action: Int) {
                    val event = ReflectionHelpers.callStaticMethod<DragEvent>(DragEvent::class.java, "obtain")
                    ReflectionHelpers.setField(event, "mAction", action)
                    ReflectionHelpers.setField(event, "mX", center.x)
                    ReflectionHelpers.setField(event, "mY", center.y)
                    ReflectionHelpers.setField(event, "mClipDescription", data.description)
                    ReflectionHelpers.setField(event, "mClipData", data)
                    view.dispatchDragEvent(event)
                    ReflectionHelpers.callInstanceMethod<Unit>(event, "recycle")
                }
                dispatch(DragEvent.ACTION_DRAG_STARTED)
                dispatch(DragEvent.ACTION_DRAG_LOCATION)
                dispatch(DragEvent.ACTION_DROP)
                dispatch(DragEvent.ACTION_DRAG_ENDED)
            }
        }
        drop(clip)
        assertEquals(listOf(listOf(first, second)), received)
        drop(ClipData.newPlainText("text", "plain text"))
        assertEquals(1, received.size)
        enabled = false
        drop(clip)
        assertEquals(1, received.size)
    }

    @Test
    @Config(shadows = [RecordingDragView::class, RecordingDragViewGroup::class])
    fun phoneFileRowTapsToggleAndLongPressDragsTheSelectedBatch() {
        val app = RuntimeEnvironment.getApplication()
        de.fgna.pocketdev.FakeAndroidKeyStore.install()
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
        java.io.File(FolderProvider.folder(app), "one.txt").writeText("one")
        java.io.File(FolderProvider.folder(app), "two.txt").writeText("two")
        val vm = FileTransferViewModel(app)
        vm.setPhoneTree(android.provider.DocumentsContract.buildTreeDocumentUri(FolderProvider.AUTHORITY, "root"))
        compose.setContent { PocketDevTheme { FileTransferScreen({}, vm) } }
        compose.waitUntil(10_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            !vm.state.value.busy && vm.state.value.phoneFiles.size == 2
        }
        val one = compose.onNodeWithText("one.txt · 3 B")
        val two = compose.onNodeWithText("two.txt · 3 B")
        // Inject real touches: a semantics click would bypass the competing gesture detectors.
        one.performScrollTo().performTouchInput { click() }
        one.assertIsOn()
        one.performScrollTo().performTouchInput { click() }
        one.assertIsOff()
        one.performScrollTo().performTouchInput { click() }
        two.performScrollTo().performTouchInput { click() }
        two.assertIsOn()
        val selected = vm.state.value.selectedPhoneFiles.toSet()
        assertEquals(2, selected.size)
        RecordingDragView.clip = null
        RecordingDragView.dragFlags = 0
        one.performScrollTo().performTouchInput { longClick() }
        assertEquals(selected, RecordingDragView.clip.fileUris().map { it.toString() }.toSet())
        assertEquals(View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ, RecordingDragView.dragFlags)
        assertEquals(selected, vm.state.value.selectedPhoneFiles)
        one.assertIsOn()
        RecordingDragView.clip = null
        one.performScrollTo().performTouchInput { click() }
        one.assertIsOff()
        two.assertIsOn()
        assertNull(RecordingDragView.clip)
    }

    @Test
    @Config(shadows = [RecordingDragView::class, RecordingDragViewGroup::class])
    fun longPressStartsAnOutgoingBatchDragWithReadGrant() {
        RecordingDragView.clip = null
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
        compose.setContent {
            Box(Modifier.size(80.dp).phoneFileDrag(listOf(first, second), true).testTag("drag files"))
        }
        compose.onNodeWithTag("drag files").performTouchInput { longClick() }
        assertEquals(listOf(first, second), RecordingDragView.clip.fileUris())
        assertEquals(View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ, RecordingDragView.dragFlags)
    }
}
