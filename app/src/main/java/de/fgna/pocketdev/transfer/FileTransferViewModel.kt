package de.fgna.pocketdev.transfer

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.DEFAULT_SERVER_ID
import de.fgna.pocketdev.ssh.SshProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class PhoneTransferFile(
    val name: String,
    val sizeBytes: Long,
    val directory: Boolean,
    val uri: String,
)

data class FileTransferState(
    val servers: List<SshProfile> = emptyList(),
    /** The server on screen. Independent of the open project. */
    val serverId: String? = null,
    val serverPath: String = SshFileTransferClient.DEFAULT_SERVER_PATH,
    val resolvedServerPath: String? = null,
    val phoneTreeUri: String? = null,
    val phoneDirectoryUri: String? = null,
    val phonePath: String = "No folder selected",
    val phoneParents: List<String> = emptyList(),
    val pendingUploads: List<PhoneTransferFile> = emptyList(),
    val canCancel: Boolean = false,
    val canRetry: Boolean = false,
    val serverFiles: List<RemoteTransferFile> = emptyList(),
    val phoneFiles: List<PhoneTransferFile> = emptyList(),
    val selectedServerFiles: Set<String> = emptySet(),
    val selectedPhoneFiles: Set<String> = emptySet(),
    val busy: Boolean = false,
    val progress: String? = null,
    val message: String? = null,
    val error: String? = null,
    val workspaceTransfer: Boolean = false,
    /** A Workspace download waits for the folder picker of Android. */
    val choosePhoneFolder: Boolean = false,
)

class FileTransferViewModel(application: Application) : AndroidViewModel(application) {
    private val profileRepository = SshProfileRepository(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val client = SshFileTransferClient()
    private val cancelled = AtomicBoolean(false)
    private var retry: (() -> Unit)? = null
    private val incoming = File(application.cacheDir, "incoming")
    /** Prepared files are listed only in memory, so nothing can use the copies of an earlier session anymore. */
    private val clearLeftovers = viewModelScope.launch(Dispatchers.IO) { incoming.deleteRecursively() }

    private val _state = MutableStateFlow(
        withServer(FileTransferState(phoneTreeUri = prefs.getString(KEY_PHONE_TREE, null), phonePath = prefs.getString(KEY_PHONE_LABEL, null) ?: "No folder selected"), prefs.getString(KEY_SERVER, null)),
    )
    val state: StateFlow<FileTransferState> = _state.asStateFlow()

    /** Shows this server, or the selected one if it no longer exists. Files of another server never stay on screen. */
    private fun withServer(state: FileTransferState, requested: String?): FileTransferState {
        val saved = profileRepository.load()
        val server = saved.servers.firstOrNull { it.id == requested } ?: saved.servers.firstOrNull { it.id == saved.selectedId }
        val shown = state.servers.firstOrNull { it.id == state.serverId }
        if (server != null && shown != null && server.id == shown.id && server.sameAccount(shown)) return state.copy(servers = saved.servers)
        return state.copy(
            servers = saved.servers, serverId = server?.id,
            serverPath = prefs.getString(pathKey(server?.id), null) ?: SshFileTransferClient.DEFAULT_SERVER_PATH,
            resolvedServerPath = null, serverFiles = emptyList(), selectedServerFiles = emptySet(),
        )
    }

    private fun pathKey(serverId: String?) =
        if (serverId == null || serverId == DEFAULT_SERVER_ID) KEY_SERVER_PATH else "$KEY_SERVER_PATH.$serverId"

    fun selectServer(id: String) {
        if (_state.value.busy || _state.value.serverId == id) return
        retry = null
        prefs.edit().putString(KEY_SERVER, id).apply()
        _state.update { withServer(it, id).copy(message = null, error = null, canRetry = false) }
        refresh()
    }

    fun setServerPath(value: String) {
        if (_state.value.busy) return
        _state.update { it.copy(serverPath = value, message = null, error = null) }
    }

    fun saveServerPath() {
        if (_state.value.busy) return
        retry = null
        val value = _state.value.serverPath.trim().ifBlank { SshFileTransferClient.DEFAULT_SERVER_PATH }
        prefs.edit().putString(pathKey(_state.value.serverId), value).apply()
        _state.update {
            // Files of the previous directory must not stay selectable if the new one cannot be opened.
            it.copy(
                serverPath = value, resolvedServerPath = null, serverFiles = emptyList(), selectedServerFiles = emptySet(),
                message = "Server transfer directory opened.", error = null, canRetry = false,
            )
        }
        refresh()
    }

    fun setPhoneTree(uri: Uri) {
        if (_state.value.busy) return
        retry = null
        val root = usablePhoneRoot(uri)
        if (root == null) {
            reportPhoneFolderError("PocketDev cannot read and write this folder. Please choose another folder and confirm 'Use this folder'.")
            return
        }
        prefs.edit().putString(KEY_PHONE_TREE, uri.toString()).putString(KEY_PHONE_LABEL, root.name ?: "Selected folder").apply()
        _state.update {
            it.copy(
                phoneTreeUri = uri.toString(), phoneDirectoryUri = uri.toString(),
                phonePath = root.name ?: "Selected folder", phoneParents = emptyList(),
                phoneFiles = emptyList(), selectedPhoneFiles = emptySet(),
                message = "Phone transfer directory selected.", canRetry = false,
                error = null,
            )
        }
        refreshPhoneFiles()
    }

    fun openServerFolder(name: String) {
        if (_state.value.busy || _state.value.serverFiles.none { it.name == name && it.directory }) return
        setServerPath("${listedServerPath().trimEnd('/')}/${transferName(name)}")
        saveServerPath()
    }

    fun serverUp() {
        if (_state.value.busy) return
        val path = _state.value.resolvedServerPath ?: return
        setServerPath(path.substringBeforeLast('/').ifEmpty { "/" })
        saveServerPath()
    }

    fun openPhoneFolder(uri: String) {
        val current = _state.value
        if (current.busy) return
        val folder = current.phoneFiles.firstOrNull { it.uri == uri && it.directory } ?: return
        retry = null
        _state.update { it.copy(phoneDirectoryUri = uri, phoneParents = it.phoneParents + (it.phoneDirectoryUri ?: it.phoneTreeUri!!),
            phonePath = "${it.phonePath}/${folder.name}", phoneFiles = emptyList(), selectedPhoneFiles = emptySet(), canRetry = false) }
        refreshPhoneFiles()
    }

    fun phoneUp() {
        val current = _state.value
        if (current.busy || current.phoneParents.isEmpty()) return
        retry = null
        _state.update { it.copy(phoneDirectoryUri = it.phoneParents.last(), phoneParents = it.phoneParents.dropLast(1),
            phonePath = it.phonePath.substringBeforeLast('/'), phoneFiles = emptyList(), selectedPhoneFiles = emptySet(), canRetry = false) }
        refreshPhoneFiles()
    }

    fun selectAllServer() {
        if (!_state.value.busy) _state.update { it.copy(selectedServerFiles = it.serverFiles.filterNot { f -> f.directory }.map { f -> f.name }.toSet()) }
    }

    fun selectAllPhone() {
        if (!_state.value.busy) _state.update { it.copy(selectedPhoneFiles = it.phoneFiles.filterNot { f -> f.directory }.map { f -> f.uri }.toSet()) }
    }

    fun clearSelection() {
        if (!_state.value.busy) _state.update { it.copy(selectedServerFiles = emptySet(), selectedPhoneFiles = emptySet()) }
    }

    /** Keep a drag grant until every stream has been copied; a later upload needs no source grant. */
    fun receiveFiles(uris: List<Uri>, onConsumed: () -> Unit = {}) {
        if (_state.value.busy) { onConsumed(); return }
        retry = null
        cancelled.set(false)
        _state.update { it.copy(busy = true, canCancel = true, canRetry = false, error = null, message = null, progress = "Reading shared files…") }
        viewModelScope.launch {
            val activity = TransferActivityRegistry.begin()
            val imported = mutableListOf<PhoneTransferFile>()
            val directory = File(incoming, UUID.randomUUID().toString())
            val result = try {
                runCatchingIo {
                    clearLeftovers.join()
                    require(uris.isNotEmpty() && uris.all { it.scheme == "content" }) { "Drop files from a compatible app, or use Choose files." }
                    val resolver = getApplication<Application>().contentResolver
                    uris.distinct().forEachIndexed { index, uri ->
                        checkCancelled()
                        require(resolver.getType(uri) != DocumentsContract.Document.MIME_TYPE_DIR) { "Choose files inside the folder; folder transfers are not supported." }
                        val source = DocumentFile.fromSingleUri(getApplication(), uri)
                        require(source?.isDirectory != true) { "Choose files inside the folder; folder transfers are not supported." }
                        val name = transferName(source?.name ?: error("Could not read the file name. Choose files again."))
                        val target = File(directory, "$index/$name").apply { parentFile!!.mkdirs() }
                        resolver.openInputStream(uri).use { input ->
                            requireNotNull(input) { "Could not open $name. Choose files again." }
                            target.outputStream().use { output -> copyFile(input, output, "Reading ${index + 1}/${uris.size} · $name") }
                        }
                        imported += PhoneTransferFile(name, target.length(), false, Uri.fromFile(target).toString())
                    }
                }
            } finally {
                onConsumed()
                TransferActivityRegistry.end(activity)
            }
            if (result.isSuccess) {
                _state.update { it.copy(busy = false, canCancel = false, progress = null, pendingUploads = it.pendingUploads + imported,
                    message = "${imported.size} file(s) ready. Review the server destination, then upload.") }
                refresh()
            } else {
                withContext(Dispatchers.IO) { directory.deleteRecursively() }
                finishWithError(result.exceptionOrNull()!!)
            }
        }
    }

    fun discardPending() {
        if (_state.value.busy) return
        val files = _state.value.pendingUploads.map { File(Uri.parse(it.uri).path!!) }
        _state.update { it.copy(pendingUploads = emptyList(), canRetry = false) }
        viewModelScope.launch(Dispatchers.IO) { files.forEach { it.delete() } }
    }

    fun cancelTransfer() {
        if (_state.value.canCancel) {
            cancelled.set(true)
            _state.update { it.copy(progress = "Cancelling after the current I/O returns…", canCancel = false) }
        }
    }

    fun retryTransfer() { if (!_state.value.busy && _state.value.canRetry) retry?.invoke() }

    fun reportPhoneFolderError(message: String) {
        _state.update { it.copy(error = message, message = null) }
    }

    fun toggleServerFile(name: String) {
        if (_state.value.busy) return
        _state.update { state ->
            val selected = state.selectedServerFiles.toMutableSet()
            if (!selected.add(name)) selected.remove(name)
            state.copy(selectedServerFiles = selected)
        }
    }

    fun togglePhoneFile(uri: String) {
        if (_state.value.busy) return
        _state.update { state ->
            val selected = state.selectedPhoneFiles.toMutableSet()
            if (!selected.add(uri)) selected.remove(uri)
            state.copy(selectedPhoneFiles = selected)
        }
    }

    fun deleteServerFile(name: String) {
        val file = _state.value.serverFiles.firstOrNull { it.name == name && !it.directory } ?: return
        if (_state.value.busy) return
        retry = null
        _state.update { it.copy(busy = true, canRetry = false, progress = "Deleting ${file.name}…", error = null, message = null) }
        viewModelScope.launch {
            runCatchingIo {
                val (profile, secret) = profileAndSecret()
                client.deleteFile(profile, secret, listedServerPath(), file.name)
            }.onSuccess { resolvedPath ->
                _state.update {
                    it.copy(
                        busy = false,
                        progress = null,
                        resolvedServerPath = resolvedPath,
                        selectedServerFiles = it.selectedServerFiles - file.name,
                        message = "Deleted ${file.name}.",
                    )
                }
                refresh()
            }.onFailure(::finishWithError)
        }
    }

    fun deletePhoneFile(uri: String) {
        val file = _state.value.phoneFiles.firstOrNull { it.uri == uri && !it.directory } ?: return
        if (_state.value.busy) return
        retry = null
        _state.update { it.copy(busy = true, canRetry = false, progress = "Deleting ${file.name}…", error = null, message = null) }
        viewModelScope.launch {
            runCatchingIo {
                val root = phoneRoot() ?: error("The saved phone transfer folder is no longer accessible. Choose it again.")
                val target = root.listFiles().firstOrNull { it.uri.toString() == file.uri && !it.isDirectory }
                    ?: error("${file.name} is no longer in the phone transfer directory.")
                val app = getApplication<Application>()
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(app.contentResolver, target.uri)
                }.getOrElse {
                    target.delete()
                }
                require(deleted) { "Could not delete ${file.name}. The selected folder may not allow deletion." }
                val remaining = readPhoneFiles()
                require(remaining.none { it.uri == file.uri }) { "Android reported success, but ${file.name} is still present." }
                remaining
            }.onSuccess { remaining ->
                _state.update {
                    it.copy(
                        busy = false,
                        progress = null,
                        phoneFiles = remaining,
                        selectedPhoneFiles = it.selectedPhoneFiles - file.uri,
                        message = "Deleted ${file.name}.",
                    )
                }
            }.onFailure(::finishWithError)
        }
    }

    fun refresh() {
        if (_state.value.busy) return
        retry = null
        _state.update { withServer(it, it.serverId).copy(busy = true, canRetry = false, progress = "Refreshing…", error = null) }
        viewModelScope.launch {
            runCatchingIo {
                val (profile, secret) = profileAndSecret()
                val listing = client.list(profile, secret, _state.value.serverPath)
                val phoneFiles = readPhoneFiles()
                Triple(listing, phoneFiles, phoneRoot()?.name)
            }.onSuccess { (listing, phoneFiles, phoneLabel) ->
                _state.update {
                    it.copy(
                        busy = false,
                        progress = null,
                        resolvedServerPath = listing.absolutePath,
                        serverFiles = listing.files,
                        phoneFiles = phoneFiles,
                        phonePath = if (it.phoneParents.isEmpty()) phoneLabel ?: it.phonePath else it.phonePath,
                        selectedServerFiles = it.selectedServerFiles.intersect(listing.files.filterNot { file -> file.directory }.map { file -> file.name }.toSet()),
                        selectedPhoneFiles = it.selectedPhoneFiles.intersect(phoneFiles.filterNot { file -> file.directory }.map { file -> file.uri }.toSet()),
                        error = null,
                    )
                }
            }.onFailure(::finishWithError)
        }
    }

    fun refreshPhoneFiles() {
        if (_state.value.busy) return
        val directory = _state.value.phoneDirectoryUri
        viewModelScope.launch {
            runCatchingIo { readPhoneFiles() to phoneRoot()?.name }
                .onSuccess { (files, phoneLabel) -> _state.update {
                    if (it.phoneDirectoryUri != directory) it else it.copy(phoneFiles = files,
                        phonePath = if (it.phoneParents.isEmpty()) phoneLabel ?: it.phonePath else it.phonePath)
                } }
                .onFailure { error -> _state.update {
                    if (it.phoneDirectoryUri != directory) it else it.copy(error = error.message ?: error::class.java.simpleName)
                } }
        }
    }

    /** Document providers and local copies can block for seconds, so nothing here runs on the main thread. */
    private suspend fun <T> runCatchingIo(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    fun uploadSelected() = upload(_state.value.phoneFiles.filter { !it.directory && it.uri in _state.value.selectedPhoneFiles }, false)

    fun uploadPending() = upload(_state.value.pendingUploads, true)

    private fun upload(selected: List<PhoneTransferFile>, pending: Boolean) {
        if (selected.isEmpty() || _state.value.busy) return
        retry = if (pending) ::uploadPending else ::uploadSelected
        startTransfer("Preparing ${selected.size} file(s)…") {
            val app = getApplication<Application>()
            val (profile, secret) = profileAndSecret()
            val staging = File(app.cacheDir, "transfer/upload")
            val localFiles = selected.mapIndexed { index, item ->
                checkCancelled()
                val target = File(staging, "$index/${transferName(item.name)}").apply { parentFile!!.mkdirs() }
                app.contentResolver.openInputStream(Uri.parse(item.uri)).use { input ->
                    requireNotNull(input) { "Could not open ${item.name}. Choose the file again." }
                    target.outputStream().use { output -> copyFile(input, output, "Preparing ${index + 1}/${selected.size} · ${item.name}") }
                }
                target
            }
            client.upload(profile, secret, listedServerPath(), localFiles,
                onFileComplete = { file ->
                    val item = selected[localFiles.indexOf(file)]
                    _state.update { it.copy(selectedPhoneFiles = it.selectedPhoneFiles - item.uri,
                        pendingUploads = if (pending) it.pendingUploads.filterNot { f -> f.uri == item.uri } else it.pendingUploads) }
                    if (pending) File(Uri.parse(item.uri).path!!).delete()
                    if (file == localFiles.last()) retry = null
                }, checkCancelled = ::checkCancelled,
            ) { current, total, name ->
                _state.update { it.copy(progress = "Uploading $current/$total · $name") }
            }
            "Upload completed · ${selected.size} file(s). Existing files kept; copies use (n)."
        }
    }

    fun downloadSelected() {
        val selected = _state.value.serverFiles.filter { !it.directory && it.name in _state.value.selectedServerFiles }.map { it.name }
        if (selected.isEmpty() || _state.value.busy) return
        retry = ::downloadSelected
        download(selected, null)
    }

    private var pendingWorkspace: Pair<WorkspaceListing, List<String>>? = null

    /** Downloads, or asks for a phone folder first. A cloud folder may answer slowly, so it is checked in the background. */
    fun requestWorkspaceDownload(listing: WorkspaceListing, names: Set<String>) {
        if (_state.value.busy) return
        val selected = listing.selected(names)
        pendingWorkspace = listing to selected
        val folder = _state.value.phoneTreeUri
        _state.update {
            it.copy(workspaceTransfer = true, busy = true, canCancel = false, progress = "Checking the phone folder…", error = null, message = null, canRetry = false)
        }
        viewModelScope.launch {
            val usable = runCatchingIo { folder?.let { usablePhoneRoot(Uri.parse(it)) } != null }.getOrDefault(false)
            _state.update { it.copy(busy = false, progress = null, choosePhoneFolder = !usable) }
            if (usable) resumeWorkspaceDownload()
        }
    }

    /** The picker is open. */
    fun phoneFolderAsked() { _state.update { it.copy(choosePhoneFolder = false) } }

    fun cancelWorkspaceFolderChoice() { pendingWorkspace = null }

    fun chooseWorkspaceFolder(uri: Uri) {
        setPhoneTree(uri)
        if (_state.value.phoneTreeUri == uri.toString() && _state.value.error == null) resumeWorkspaceDownload()
        else cancelWorkspaceFolderChoice()
    }

    private fun resumeWorkspaceDownload() {
        val (listing, names) = pendingWorkspace ?: return
        pendingWorkspace = null
        downloadWorkspace(listing, names)
    }

    private fun downloadWorkspace(listing: WorkspaceListing, names: List<String>) {
        if (_state.value.busy) return
        retry = { downloadWorkspace(listing, names) }
        download(names, listing)
    }

    private fun download(selected: List<String>, workspace: WorkspaceListing?) {
        val remaining = selected.toMutableList()
        startTransfer("Downloading ${selected.size} file(s)…", workspace = workspace != null) {
            val app = getApplication<Application>()
            val (profile, secret) = if (workspace == null) profileAndSecret() else {
                val saved = profileRepository.find(workspace.profile.id) ?: error("The listing server was removed. Run ls again.")
                require(workspace.matches(saved)) { "The listing server changed. Run ls again." }
                val secret = profileRepository.loadSecret(saved.id)?.takeIf { it.isNotBlank() }
                    ?: error("No SSH authentication secret is stored.")
                saved to secret
            }
            val root = (if (workspace == null) phoneRoot() else _state.value.phoneTreeUri?.let { usablePhoneRoot(Uri.parse(it)) })
                ?: error("The saved phone transfer folder is no longer accessible. Choose it again.")
            // Fail folder conflicts before any files move.
            selected.forEach { item ->
                require(root.findFile(item)?.isDirectory != true) { "The phone folder already contains a folder named ${item}. Choose another destination." }
            }
            val files = client.download(profile, secret, workspace?.directory?.absolutePath ?: listedServerPath(), selected, File(app.cacheDir, "transfer/download"),
                workspace = workspace != null,
                checkCancelled = ::checkCancelled,
            ) { current, total, name -> _state.update { it.copy(progress = "Downloading $current/$total · $name") } }
            files.forEachIndexed { index, file ->
                checkCancelled()
                val name = availableTransferName(file.name) { root.findFile(it) != null }
                var target = root.createFile("application/octet-stream", ".pocketdev-${UUID.randomUUID()}.part")
                    ?: error("Could not create $name. Check folder access and free space.")
                try {
                    fun writeTarget() {
                        app.contentResolver.openOutputStream(target.uri, "w").use { output ->
                            requireNotNull(output) { "Could not write $name. Check folder access and free space." }
                            file.inputStream().use { input -> copyFile(input, output, "Saving ${index + 1}/${files.size} · $name") }
                        }
                        checkCancelled()
                    }
                    writeTarget()
                    require(root.findFile(name) == null) { "A file named $name appeared while saving. Retry to keep both copies." }
                    if (!target.renameTo(name)) {
                        // Some SAF providers support create/write but cannot rename documents.
                        require(target.delete()) { "Could not remove incomplete ${target.name}. Remove this .part file, then retry." }
                        target = root.createFile("application/octet-stream", name)
                            ?: error("Could not create $name. Check folder access and free space.")
                        writeTarget()
                    }
                } catch (error: Exception) {
                    if (target.exists()) require(target.delete()) {
                        "Could not remove incomplete ${target.name}. Remove it from the phone folder, then retry. ${error.message}"
                    }
                    throw error
                }
                if (workspace == null) _state.update { it.copy(selectedServerFiles = it.selectedServerFiles - file.name) }
                remaining.remove(file.name)
                if (remaining.isEmpty()) retry = null
                else if (workspace != null) retry = { downloadWorkspace(workspace, remaining.toList()) }
            }
            "Download completed · ${selected.size} file(s). Existing files kept; copies use (n)."
        }
    }

    private fun startTransfer(progress: String, workspace: Boolean = false, work: suspend () -> String) {
        cancelled.set(false)
        _state.update { it.copy(busy = true, canCancel = true, canRetry = false, progress = progress, error = null, message = null, workspaceTransfer = workspace) }
        viewModelScope.launch {
            val activity = TransferActivityRegistry.begin()
            val result = try { runCatchingIo { work() } } finally {
                clearStaging()
                TransferActivityRegistry.end(activity)
            }
            result.onSuccess { message ->
                _state.update { it.copy(busy = false, canCancel = false, progress = null, message = message) }
                if (workspace) refreshPhoneFiles() else refresh()
            }.onFailure { error ->
                finishWithError(error)
                refreshPhoneFiles()
            }
        }
    }

    private fun checkCancelled() { if (cancelled.get()) throw TransferCancelled() }

    private fun copyFile(input: InputStream, output: OutputStream, label: String) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            total += count
            _state.update { it.copy(progress = "$label · $total bytes") }
        }
    }

    /** The directory whose files are on screen. The path field may hold an edit that was not opened yet. */
    private fun listedServerPath(): String = _state.value.let { it.resolvedServerPath ?: it.serverPath }

    /** Transferred files may be private; do not leave copies in the app cache. */
    private suspend fun clearStaging() = withContext(NonCancellable + Dispatchers.IO) {
        File(getApplication<Application>().cacheDir, "transfer").deleteRecursively()
        Unit
    }

    private fun profileAndSecret() = run {
        val state = _state.value
        val profile = state.serverId?.let(profileRepository::find) ?: error("Add an SSH server first.")
        // The files on screen belong to the account they were listed from.
        require(state.servers.any { it.id == profile.id && it.sameAccount(profile) }) { "The server was changed. Refresh first." }
        require(profile.hostKeySha256.isNotBlank()) { "Trust the SSH server first." }
        val secret = profileRepository.loadSecret(profile.id)?.takeIf { it.isNotBlank() }
            ?: error("No SSH authentication secret is stored.")
        profile to secret
    }

    private fun phoneRoot(): DocumentFile? {
        val current = _state.value
        val root = current.phoneTreeUri?.let { usablePhoneRoot(Uri.parse(it)) } ?: return null
        var directory = root
        val descendants = current.phoneParents.drop(1) + listOfNotNull(current.phoneDirectoryUri?.takeIf { it != current.phoneTreeUri })
        for (uri in descendants) {
            directory = directory.listFiles().firstOrNull { it.uri.toString() == uri && it.isDirectory } ?: return null
        }
        return directory
    }

    private fun usablePhoneRoot(uri: Uri): DocumentFile? {
        val root = runCatching { DocumentFile.fromTreeUri(getApplication(), uri) }.getOrNull() ?: return null
        if (!root.isDirectory || !root.canRead() || !root.canWrite()) return null
        return root
    }

    private fun readPhoneFiles(): List<PhoneTransferFile> {
        val uriString = _state.value.phoneTreeUri ?: return emptyList()
        val root = phoneRoot() ?: error("The saved phone transfer folder is no longer accessible. Choose it again.")
        return root.listFiles()
            .mapNotNull { file ->
                val name = file.name ?: return@mapNotNull null
                PhoneTransferFile(
                    name = name,
                    sizeBytes = file.length(),
                    directory = file.isDirectory,
                    uri = file.uri.toString(),
                )
            }
            .sortedWith(compareBy<PhoneTransferFile> { !it.directory }.thenBy { it.name.lowercase() })
    }

    private class TransferCancelled : IOException("Transfer cancelled. Completed files were kept.")

    private fun finishWithError(error: Throwable) {
        val wasCancelled = generateSequence(error) { it.cause }.any { it is TransferCancelled }
        _state.update {
            it.copy(
                busy = false, canCancel = false, canRetry = retry != null,
                progress = null,
                error = if (wasCancelled) null else error.message ?: error::class.java.simpleName,
                message = if (wasCancelled) "Transfer cancelled. Completed files were kept." else null,
            )
        }
    }

    private companion object {
        const val PREFS_NAME = "pocketdev-transfer"
        const val KEY_SERVER_PATH = "serverPath"
        const val KEY_SERVER = "serverId"
        const val KEY_PHONE_TREE = "phoneTreeUri"
        const val KEY_PHONE_LABEL = "phoneFolderLabel"
    }
}
