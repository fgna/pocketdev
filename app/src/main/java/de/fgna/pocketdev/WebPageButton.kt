package de.fgna.pocketdev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import de.fgna.pocketdev.project.ProjectWebPage

/** Opens the project's page in the browser. It needs no SSH command, so it also works while one is running. */
@Composable
internal fun WebPageButton(webPage: String, sshHost: String) {
    val url = runCatching { ProjectWebPage.resolve(webPage, sshHost) }.getOrNull() ?: return
    val context = LocalContext.current
    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { openWebPage(context, url) }) {
        Text("Open web page")
    }
}

private fun openWebPage(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { Toast.makeText(context, "Could not open browser.", Toast.LENGTH_LONG).show() }
}
