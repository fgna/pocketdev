package de.fgna.pocketdev.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ui.QuietButton

/** An app alone has no website to show. With a web page or a part on the server, the project may have one. */
internal fun ProjectConfig.offersWebPreview(hasApp: Boolean) = !hasApp || webPage.isNotBlank() || serverUpdate.isNotBlank()

@Composable
internal fun WebPreviewControls(
    state: WebPreviewState, projectId: String?, enabled: Boolean,
    onStart: (String) -> Unit, onStop: () -> Unit, offered: Boolean = true,
) {
    var selectRoot by remember(projectId) { mutableStateOf(false) }
    var directory by remember(projectId) { mutableStateOf("") }
    var browserError by remember(state.browserUrl) { mutableStateOf(false) }
    val browser = LocalUriHandler.current
    if (projectId != null && offered) QuietButton(onClick = { selectRoot = true }, enabled = enabled && !state.busy) { Text("Web Preview") }
    if (state.busy) {
        Text("Web Preview · ${state.projectName} · " + when (state.phase) {
            PreviewPhase.READY -> "ready"
            PreviewPhase.STOPPING -> "stopping…"
            else -> "starting…"
        }, style = MaterialTheme.typography.bodySmall)
        state.browserUrl?.let { url ->
            // Only a ready session carries a URL. Opening always requires an explicit tap.
            QuietButton(onClick = { browserError = runCatching { browser.openUri(url) }.isFailure }) { Text(url) }
        }
        QuietButton(onClick = onStop, enabled = state.phase != PreviewPhase.STOPPING) { Text("Stop preview") }
    }
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    if (browserError) Text("No browser could open the preview URL.", color = MaterialTheme.colorScheme.error)
    if (selectRoot) AlertDialog(
        onDismissRequest = { selectRoot = false },
        title = { Text("Web Preview") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Select the absolute server directory containing only files intended for the website. Nothing is selected by default.")
                OutlinedTextField(directory, { directory = it }, label = { Text("Website directory") }, singleLine = true)
                Text("Python 3 serves this directory on remote loopback for up to one hour. Dotfiles and common key files are blocked. Symlinks and directory listings are unavailable.")
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && !state.busy && runCatching { WebPreviewTarget.Static(directory) }.isSuccess,
                onClick = { selectRoot = false; onStart(directory) }) { Text("Start preview") }
        },
        dismissButton = { TextButton(onClick = { selectRoot = false }) { Text("Cancel") } },
    )
}
