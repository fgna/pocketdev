package de.fgna.pocketdev.transfer

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.unit.dp

internal fun fileClip(context: Context, uris: List<Uri>): ClipData {
    require(uris.isNotEmpty() && uris.all { it.scheme == "content" })
    return ClipData.newUri(context.contentResolver, "Files", uris.first()).apply {
        uris.drop(1).forEach { addItem(context.contentResolver, ClipData.Item(it)) }
    }
}

internal fun fileShareIntent(context: Context, uris: List<Uri>): Intent =
    Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = if (uris.size == 1) context.contentResolver.getType(uris.single()) ?: "application/octet-stream" else "*/*"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single())
        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = fileClip(context, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

@Composable
@OptIn(ExperimentalFoundationApi::class)
@Suppress("DEPRECATION") // The callback overload only offers the default, competing tap detector.
internal fun Modifier.phoneFileDrag(uris: List<Uri>, enabled: Boolean): Modifier {
    val context = LocalContext.current
    val currentUris by rememberUpdatedState(uris)
    return if (!enabled || uris.isEmpty()) this else dragAndDropSource(block = {
        awaitEachGesture {
            // Toggleable owns taps and consumes down. Observe that press without stealing it.
            val down = awaitFirstDown(requireUnconsumed = false)
            if (awaitLongPressOrCancellation(down.id) != null) {
                startTransfer(DragAndDropTransferData(fileClip(context, currentUris),
                    flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ))
                // A long press must not also toggle the row when the finger is released.
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    })
}

@Composable
internal fun UploadDropTarget(
    enabled: Boolean,
    destination: String,
    onFiles: (List<Uri>, () -> Unit) -> Unit,
) {
    val activity = LocalActivity.current
    val receive by rememberUpdatedState(onFiles)
    val canReceive by rememberUpdatedState(enabled)
    var hovering by remember { mutableStateOf(false) }
    val target = remember(activity) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { hovering = true }
            override fun onExited(event: DragAndDropEvent) { hovering = false }
            override fun onEnded(event: DragAndDropEvent) { hovering = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                hovering = false
                if (!canReceive) return false
                val androidEvent = event.toAndroidDragEvent()
                val uris = androidEvent.clipData.fileUris()
                if (uris.isEmpty()) return false
                val permission = activity?.requestDragAndDropPermissions(androidEvent)
                receive(uris) { permission?.release() }
                return true
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().dragAndDropTarget(shouldStartDragAndDrop = { canReceive }, target = target),
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(if (hovering) 2.dp else 1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(if (hovering) "Release to prepare upload" else "Drop files here to upload", style = MaterialTheme.typography.titleSmall)
            Text("From another app → Server: $destination", style = MaterialTheme.typography.bodySmall)
            Text(if (enabled) "Review files before uploading. Choose files or Android Share also work." else "Available when the current operation finishes.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
