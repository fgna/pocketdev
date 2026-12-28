package de.fgna.pocketdev.transfer

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import de.fgna.pocketdev.ServerPicker
import de.fgna.pocketdev.ui.HEADER_HEIGHT
import de.fgna.pocketdev.ui.MORE_PAGE
import de.fgna.pocketdev.ui.PocketDevTabs
import de.fgna.pocketdev.ui.QuietButton
import de.fgna.pocketdev.ui.SuggestedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun FileTransferScreen(
    onNavigate: (String) -> Unit,
    vm: FileTransferViewModel = viewModel(),
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    var confirmDeleteSelected by remember { mutableStateOf<DeleteSelectionTarget?>(null) }
    var serverDeleteQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    var phoneDeleteQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    val chooseFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.receiveFiles(uris)
    }
    val sharePhoneFiles = {
        val uris = state.phoneFiles.filter { !it.directory && it.uri in state.selectedPhoneFiles }.map { Uri.parse(it.uri) }
        runCatching { context.startActivity(Intent.createChooser(fileShareIntent(context, uris), "Share files")) }
            .onFailure { vm.reportPhoneFolderError("No app could receive these files. Try Choose files in the receiving app.") }
        Unit
    }
    val choosePhoneFolder = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data
        val uri = data?.data ?: return@rememberLauncherForActivityResult
        val grantedFlags = data.flags and (
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        val requiredFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if ((grantedFlags and requiredFlags) != requiredFlags) {
            vm.reportPhoneFolderError("Android did not grant read/write access to this folder. Please choose another folder.")
            return@rememberLauncherForActivityResult
        }
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, requiredFlags)
        }.onSuccess {
            vm.setPhoneTree(uri)
        }.onFailure { error ->
            vm.reportPhoneFolderError(
                "Could not keep access to this folder: ${error.message ?: error::class.java.simpleName}",
            )
        }
    }

    LaunchedEffect(Unit) {
        vm.refreshPhoneFiles()
        vm.refresh()
    }
    LaunchedEffect(state.phoneTreeUri) {
        if (state.phoneTreeUri != null) vm.refreshPhoneFiles()
    }
    LaunchedEffect(state.busy, state.error, serverDeleteQueue) {
        if (!state.busy && serverDeleteQueue.isNotEmpty()) {
            if (state.error != null) {
                serverDeleteQueue = emptyList()
            } else {
                val next = serverDeleteQueue.first()
                serverDeleteQueue = serverDeleteQueue.drop(1)
                vm.deleteServerFile(next)
            }
        }
    }
    LaunchedEffect(state.busy, state.error, phoneDeleteQueue) {
        if (!state.busy && phoneDeleteQueue.isNotEmpty()) {
            if (state.error != null) {
                phoneDeleteQueue = emptyList()
            } else {
                val next = phoneDeleteQueue.first()
                phoneDeleteQueue = phoneDeleteQueue.drop(1)
                vm.deletePhoneFile(next)
            }
        }
    }

    Scaffold(
        topBar = {
            Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Files", style = MaterialTheme.typography.titleLarge)
                            Text("Project-independent transfer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        QuietButton(
                            onClick = {
                                vm.refreshPhoneFiles()
                                vm.refresh()
                            },
                            enabled = !state.busy,
                        ) { Text("Refresh") }
                    }
                    PocketDevTabs(MORE_PAGE, onNavigate)
                }
            }
        },
        bottomBar = {
            Surface(tonalElevation = 1.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state.busy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        state.progress?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        if (state.canCancel) QuietButton(onClick = vm::cancelTransfer) { Text("Cancel transfer") }
                    }
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    state.message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    if (state.canRetry && !state.busy) SuggestedButton(true, onClick = vm::retryTransfer) { Text("Retry remaining files") }

                    Text("Server: ${state.resolvedServerPath ?: state.serverPath}", style = MaterialTheme.typography.bodySmall)
                    Text("Phone: ${state.phonePath}", style = MaterialTheme.typography.bodySmall)
                    TransferButtons(state, vm::downloadSelected, vm::uploadSelected)
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Existing files are kept. Copies receive a numbered name.", style = MaterialTheme.typography.bodySmall)
            if (state.selectedPhoneFiles.isNotEmpty() || state.selectedServerFiles.isNotEmpty()) {
                QuietButton(onClick = vm::clearSelection, enabled = !state.busy) { Text("Clear selection") }
            }
            UploadDropTarget(!state.busy, state.resolvedServerPath ?: state.serverPath, vm::receiveFiles)
            QuietButton(onClick = { chooseFiles.launch(arrayOf("*/*")) }, enabled = !state.busy) { Text("Choose files to upload") }
            if (state.pendingUploads.isNotEmpty()) {
                TransferSection("Ready to upload · ${state.pendingUploads.size} files") {
                    state.pendingUploads.forEach { Text("${it.name} · ${formatBytes(it.sizeBytes)}", style = MaterialTheme.typography.bodySmall) }
                    Text("Destination: ${state.resolvedServerPath ?: state.serverPath}", style = MaterialTheme.typography.bodySmall)
                    SuggestedButton(!state.busy && state.selectedPhoneFiles.isEmpty() && state.selectedServerFiles.isEmpty() && !state.canRetry, onClick = vm::uploadPending, enabled = !state.busy) { Text("Upload prepared files") }
                    QuietButton(onClick = vm::discardPending, enabled = !state.busy) { Text("Discard prepared files") }
                }
            }

            TransferSection(title = "Server") {
                ServerPicker(state.servers, state.serverId, !state.busy, vm::selectServer)
                state.servers.firstOrNull { it.id == state.serverId }?.let {
                    Text(it.account, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(
                    value = state.serverPath,
                    onValueChange = vm::setServerPath,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Transfer directory") },
                    supportingText = {
                        Text(state.resolvedServerPath ?: "Default: ${SshFileTransferClient.DEFAULT_SERVER_PATH}")
                    },
                    enabled = !state.busy,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietButton(onClick = vm::saveServerPath, enabled = !state.busy) { Text("Open path") }
                    Text(
                        "${state.selectedServerFiles.size} selected",
                        modifier = Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Current folder: ${state.resolvedServerPath ?: "Open a path to list files"}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietButton(onClick = vm::serverUp, enabled = !state.busy && state.resolvedServerPath != null && state.resolvedServerPath != "/") { Text("Up") }
                    QuietButton(onClick = vm::selectAllServer, enabled = !state.busy && state.serverFiles.any { !it.directory }) { Text("Select all") }
                }
                if (state.selectedServerFiles.isNotEmpty()) {
                    QuietButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { confirmDeleteSelected = DeleteSelectionTarget.SERVER },
                        enabled = !state.busy && serverDeleteQueue.isEmpty(),
                    ) {
                        Text("Delete selected (${state.selectedServerFiles.size})")
                    }
                }
                FileList(
                    entries = state.serverFiles.map { Triple(it.name, it.sizeBytes, it.directory) },
                    selected = state.selectedServerFiles,
                    enabled = !state.busy,
                    onToggle = vm::toggleServerFile,
                    onDelete = vm::deleteServerFile,
                    onOpen = vm::openServerFolder,
                )
            }

            TransferSection(title = "Phone") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    tonalElevation = 0.dp,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            "Transfer directory",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            state.phonePath,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                Text(
                    if (state.phoneTreeUri == null) "Choose a dedicated Android transfer folder." else "Saved Android transfer folder",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SuggestedButton(
                        state.phoneTreeUri == null && state.pendingUploads.isEmpty() && !state.canRetry && !state.busy,
                        onClick = {
                            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                                addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                            }
                            choosePhoneFolder.launch(intent)
                        },
                        enabled = !state.busy,
                    ) {
                        Text(if (state.phoneTreeUri == null) "Choose folder" else "Change folder")
                    }
                    Text(
                        "${state.selectedPhoneFiles.size} selected",
                        modifier = Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietButton(onClick = vm::phoneUp, enabled = !state.busy && state.phoneParents.isNotEmpty()) { Text("Up") }
                    QuietButton(onClick = vm::selectAllPhone, enabled = !state.busy && state.phoneFiles.any { !it.directory }) { Text("Select all") }
                    QuietButton(onClick = sharePhoneFiles, enabled = !state.busy && state.selectedPhoneFiles.isNotEmpty()) { Text("Share selected") }
                }
                Text("Tap a folder to open it. Long-press a phone file to drag it to another app; selected files travel together. Download server files here first to share or drag them out.", style = MaterialTheme.typography.bodySmall)
                if (state.selectedPhoneFiles.isNotEmpty()) {
                    QuietButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { confirmDeleteSelected = DeleteSelectionTarget.PHONE },
                        enabled = !state.busy && phoneDeleteQueue.isEmpty(),
                    ) {
                        Text("Delete selected (${state.selectedPhoneFiles.size})")
                    }
                }
                FileList(
                    entries = state.phoneFiles.map { Triple(it.name, it.sizeBytes, it.directory) },
                    selected = state.selectedPhoneFiles,
                    keys = state.phoneFiles.map { it.uri },
                    enabled = !state.busy,
                    onToggle = vm::togglePhoneFile,
                    onDelete = vm::deletePhoneFile,
                    onOpen = vm::openPhoneFolder,
                    dragUris = state.phoneFiles.filter { !it.directory && it.uri in state.selectedPhoneFiles }.map { it.uri },
                    phone = true,
                )
            }
        }
    }

    confirmDeleteSelected?.let { target ->
        val selected = when (target) {
            DeleteSelectionTarget.SERVER -> state.selectedServerFiles.toList()
            DeleteSelectionTarget.PHONE -> state.selectedPhoneFiles.toList()
        }
        val location = if (target == DeleteSelectionTarget.SERVER) "server" else "phone"
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = null },
            title = { Text("Delete selected files?") },
            text = {
                Text(
                    "Delete ${selected.size} selected ${if (selected.size == 1) "file" else "files"} from the $location transfer directory?",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteSelected = null
                        when (target) {
                            DeleteSelectionTarget.SERVER -> {
                                serverDeleteQueue = selected.drop(1)
                                selected.firstOrNull()?.let(vm::deleteServerFile)
                            }
                            DeleteSelectionTarget.PHONE -> {
                                phoneDeleteQueue = selected.drop(1)
                                selected.firstOrNull()?.let(vm::deletePhoneFile)
                            }
                        }
                    },
                    enabled = selected.isNotEmpty() && !state.busy,
                ) { Text("Delete ${selected.size}") }
            },
            dismissButton = { QuietButton(onClick = { confirmDeleteSelected = null }) { Text("Cancel") } },
        )
    }
}

/** With files selected on both sides, nobody but the user knows which direction is next. */
@Composable
internal fun TransferButtons(state: FileTransferState, onDownload: () -> Unit, onUpload: () -> Unit) {
    val download = !state.busy && state.selectedServerFiles.isNotEmpty() && state.phoneTreeUri != null
    val upload = !state.busy && state.selectedPhoneFiles.isNotEmpty()
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SuggestedButton(download && !upload && state.pendingUploads.isEmpty() && !state.canRetry, modifier = Modifier.weight(1f), onClick = onDownload, enabled = download) { Text("Server → Phone") }
        SuggestedButton(upload && state.selectedServerFiles.isEmpty() && state.pendingUploads.isEmpty() && !state.canRetry, modifier = Modifier.weight(1f), onClick = onUpload, enabled = upload) { Text("Phone → Server") }
    }
}

private enum class DeleteSelectionTarget {
    SERVER,
    PHONE,
}

@Composable
private fun TransferSection(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun FileList(
    entries: List<Triple<String, Long, Boolean>>,
    selected: Set<String>,
    enabled: Boolean,
    keys: List<String> = entries.map { it.first },
    onToggle: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpen: (String) -> Unit,
    dragUris: List<String> = emptyList(),
    phone: Boolean = false,
) {
    if (entries.isEmpty()) {
        Text("No files.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    entries.forEachIndexed { index, (name, size, directory) ->
        FileRow(
            name = name,
            size = size,
            directory = directory,
            key = keys[index],
            selected = keys[index] in selected,
            enabled = enabled,
            onToggle = onToggle,
            onDelete = onDelete,
            onOpen = onOpen,
            dragUris = if (phone && !directory) (if (keys[index] in selected) dragUris else listOf(keys[index])).map(Uri::parse) else emptyList(),
        )
    }
}

@Composable
private fun FileRow(
    name: String,
    size: Long,
    directory: Boolean,
    key: String,
    selected: Boolean,
    enabled: Boolean,
    onToggle: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpen: (String) -> Unit,
    dragUris: List<Uri>,
) {
    var confirmDelete by remember(key) { mutableStateOf(false) }

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (directory) {
            QuietButton(modifier = Modifier.weight(1f), onClick = { onOpen(key) }, enabled = enabled) {
                Text("Folder · $name →", modifier = Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .phoneFileDrag(dragUris, enabled)
                    .toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle(key) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = selected, onCheckedChange = null, enabled = enabled,
                    colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.onSurfaceVariant, checkmarkColor = MaterialTheme.colorScheme.surface))
                Text("$name · ${formatBytes(size)}", modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            }
            QuietButton(onClick = { confirmDelete = true }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Delete $name" }) { Text("Delete") }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete file?") },
            text = { Text("Delete $name from this transfer directory?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete(key)
                    },
                ) { Text("Delete") }
            },
            dismissButton = { QuietButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
