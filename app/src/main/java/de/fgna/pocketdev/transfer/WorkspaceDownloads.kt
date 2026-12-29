package de.fgna.pocketdev.transfer

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton

@Composable
internal fun WorkspaceDownloads(
    listing: WorkspaceListing?,
    listingError: String?,
    transfer: FileTransferState,
    onDownload: (WorkspaceListing, Set<String>) -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    if (transfer.workspaceTransfer) {
        transfer.progress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        transfer.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        transfer.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (transfer.canCancel) QuietButton(onClick = onCancel) { Text("Cancel transfer") }
        if (transfer.canRetry) QuietButton(onClick = onRetry, enabled = !transfer.busy) { Text("Retry download") }
    }
    listingError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (listing == null) return
    var selected by remember(listing) { mutableStateOf(emptySet<String>()) }
    val selectable = listing.selectableNames
    Text(listing.directory.absolutePath, style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        QuietButton(onClick = { selected = if (selected == selectable) emptySet() else selectable },
            enabled = selectable.isNotEmpty() && !transfer.busy) {
            Text(if (selected == selectable && selectable.isNotEmpty()) "Clear selection" else "Select all")
        }
        SuggestedButton(selected.isNotEmpty(), onClick = { onDownload(listing, selected) },
            enabled = selected.isNotEmpty() && !transfer.busy) {
            Text("Download selected (${selected.size})")
        }
    }
    listing.directory.files.forEach { file ->
        val enabled = file.name in selectable && !transfer.busy
        Row(
            Modifier.fillMaxWidth().then(if (file.name in selectable)
                Modifier.toggleable(file.name in selected, enabled = enabled, role = Role.Checkbox,
                    onValueChange = { checked -> selected = if (checked) selected + file.name else selected - file.name })
                else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (file.name in selectable) Checkbox(checked = file.name in selected, onCheckedChange = null, enabled = enabled)
            Text(if (file.directory) "${file.name}/" else if (file.name !in selectable) "${file.name} (not downloadable)" else file.name)
        }
    }
}
