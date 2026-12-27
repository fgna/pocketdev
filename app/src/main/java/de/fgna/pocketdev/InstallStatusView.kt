package de.fgna.pocketdev

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.fgna.pocketdev.artifact.InstallFailures
import de.fgna.pocketdev.artifact.InstallProblem
import de.fgna.pocketdev.overview.InstalledApp
import de.fgna.pocketdev.overview.InstalledPackage
import de.fgna.pocketdev.overview.text
import de.fgna.pocketdev.workflow.StageStatus
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Whether the downloaded APK is the app on this phone. Checked again after returning from Android's installer.
 * [onInstalled] gets the answer, or null if it cannot be told.
 */
@Composable
internal fun InstallStatusView(localPath: String, sha256: String?, onInstalled: (Boolean?) -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    var checks by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { checks++ }
    val finished by InstallFailures.finished.collectAsState()
    val installed by produceState<InstalledApp?>(null, localPath, sha256, checks, finished) {
        value = withContext(Dispatchers.IO) { InstalledPackage.read(context, InstalledPackage.nameOf(context, File(localPath))) }
    }
    val packageName by produceState<String?>(null, localPath) { value = withContext(Dispatchers.IO) { InstalledPackage.nameOf(context, File(localPath)) } }
    val expected by produceState<InstallProblem?>(null, localPath, sha256, checks, finished) {
        value = withContext(Dispatchers.IO) { InstallProblem.before(context, File(localPath)) }
    }
    val answer = when (val app = installed) {
        null, InstalledApp.NoPackage -> null
        InstalledApp.Missing -> false
        is InstalledApp.Found -> if (app.sha256 == null || sha256 == null) null else app.sha256.equals(sha256, ignoreCase = true)
    }
    val report by rememberUpdatedState(onInstalled)
    LaunchedEffect(localPath, sha256, answer) { report(answer) }
    val failures by InstallFailures.byPackage.collectAsState()
    val (text, current) = when (val app = installed) {
        // The name of the package could not be read, so nothing can be said.
        null, InstalledApp.NoPackage -> return
        InstalledApp.Missing -> "Not installed yet" to false
        is InstalledApp.Found -> when {
            app.sha256 == null || sha256 == null -> "Installed, but the build cannot be compared" to false
            app.sha256.equals(sha256, ignoreCase = true) -> ("This APK is installed" + (app.by?.let { " · by ${it.text()}" } ?: "")) to true
            else -> "Not installed yet, tap Open APK" to false
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) { StageSymbol(if (current) StageStatus.PASSED else StageStatus.PENDING) }
        Text("Install — $text", style = MaterialTheme.typography.bodyMedium)
    }
    val problem = (expected ?: failures[packageName]).takeUnless { current } ?: return
    Text(problem.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    // Removing an app deletes its data, so the owner does that on Android's own page.
    if (problem.removeFirst) OutlinedButton(onClick = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }) { Text("Show the app in Android's settings") }
}
