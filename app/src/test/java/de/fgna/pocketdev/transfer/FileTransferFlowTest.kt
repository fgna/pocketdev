package de.fgna.pocketdev.transfer

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * A folder of the test machine offered the way Android offers a chosen folder. Robolectric still uses the
 * query call that DocumentsProvider refuses, so this answers the same requests as a plain provider.
 */
class FolderProvider : ContentProvider() {
    private fun file(id: String) = File(folder(context!!), id.removePrefix("root"))
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, arguments: Array<out String>?, order: String?): Cursor {
        val id = DocumentsContract.getDocumentId(uri)
        val ids = if (uri.lastPathSegment == "children") file(id).list().orEmpty().map { "$id/$it" } else listOf(id)
        return MatrixCursor(projection!!).apply {
            ids.map { it to file(it) }.filter { (_, file) -> file.exists() }.forEach { (documentId, file) ->
                newRow().add(Document.COLUMN_DOCUMENT_ID, documentId).add(Document.COLUMN_DISPLAY_NAME, file.name)
                    .add(Document.COLUMN_SIZE, file.length())
                    .add(Document.COLUMN_MIME_TYPE, if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream")
                    .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_DIR_SUPPORTS_CREATE)
            }
        }
    }
    override fun call(method: String, argument: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION") val uri = extras!!.getParcelable<Uri>("uri")!!
        val id = DocumentsContract.getDocumentId(uri)
        return Bundle().apply {
            when (method) {
                "android:createDocument" -> {
                    val name = extras.getString(Document.COLUMN_DISPLAY_NAME)!!
                    check(File(file(id), name).createNewFile())
                    putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, "$id/$name"))
                }
                "android:deleteDocument" -> check(file(id).deleteRecursively())
                "android:renameDocument" -> {
                    if (!renameSupported) throw UnsupportedOperationException("Rename unsupported")
                    val name = extras.getString(Document.COLUMN_DISPLAY_NAME)!!
                    check(file(id).renameTo(File(file(id).parentFile, name)))
                    putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, id.substringBeforeLast('/') + "/" + name))
                }
                else -> error(method)
            }
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode == "r") onRead?.invoke()
        if (mode.contains("w")) onWrite?.invoke()
        if (failWrites && mode.contains("w")) throw java.io.IOException("Phone storage is full. Free space and retry.")
        return ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, arguments: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, arguments: Array<out String>?) = 0

    companion object {
        var renameSupported = true
        var onRead: (() -> Unit)? = null
        var onWrite: (() -> Unit)? = null
        var failWrites = false
        const val AUTHORITY = "de.fgna.pocketdev.test.folder"
        fun folder(context: Context) = File(context.filesDir, "phone").apply { mkdirs() }
    }
}

/** Android grants access to the chosen folder; the test environment has no such grant. */
class FolderGrantApplication : Application() {
    override fun checkCallingOrSelfUriPermission(uri: Uri, modeFlags: Int) =
        if (uri.authority == FolderProvider.AUTHORITY) PackageManager.PERMISSION_GRANTED
        else super.checkCallingOrSelfUriPermission(uri, modeFlags)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FolderGrantApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class FileTransferFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val phone get() = FolderProvider.folder(app)

    @Before fun prepare() {
        FolderProvider.renameSupported = true
        FolderProvider.onRead = null
        FolderProvider.onWrite = null
        FolderProvider.failWrites = false
        FakeAndroidKeyStore.install()
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
    }

    private fun FileTransferViewModel.finish(): FileTransferState {
        val deadline = System.nanoTime() + 90_000_000_000
        var quiet = 0
        // Transfers are followed by a refresh, so wait until nothing starts any more.
        while (quiet < 5) {
            assertTrue("timed out: ${state.value}", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
            quiet = if (state.value.busy) 0 else quiet + 1
        }
        return state.value
    }

    private fun connect(sshd: LocalSshd): FileTransferViewModel {
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        return FileTransferViewModel(app).apply {
            setPhoneTree(DocumentsContract.buildTreeDocumentUri(FolderProvider.AUTHORITY, "root"))
            assertNull(state.value.error)
            refresh()
            assertNull(finish().error)
        }
    }

    private fun FileTransferViewModel.openServer(directory: File) {
        setServerPath(directory.path)
        saveServerPath()
    }

    @Test fun workspaceLsDownloadsOneAndManyFromOriginDespiteProjectAndServerSwitch() = LocalSshd().use { first ->
        LocalSshd().use { second ->
            val repository = SshProfileRepository(app)
            repository.save(first.profile, first.clientKey)
            val secondProfile = second.profile.copy(id = "second")
            repository.save(secondProfile, second.clientKey)
            val dir = File(first.home, "project dir").apply { mkdirs() }
            val other = File(second.home, "other project").apply { mkdirs() }
            val special = "it's a \"file\" \$HOME.txt"
            File(dir, special).writeText("from first")
            File(dir, "second.txt").writeText("second file")
            File(dir, ".hidden").writeText("hidden")
            File(dir, "folder").mkdir()
            java.nio.file.Files.createSymbolicLink(File(dir, "link").toPath(), File(dir, special).toPath())
            File(other, special).writeText("wrong server")
            val projects = de.fgna.pocketdev.data.ProjectConfigRepository(app)
            projects.upsert(de.fgna.pocketdev.project.ProjectConfig("first", dir.path, "", "", id = "first"))
            projects.upsert(de.fgna.pocketdev.project.ProjectConfig("second", other.path, "", "", id = "second", serverId = secondProfile.id))
            val workspace = de.fgna.pocketdev.PocketDevViewModel(app, de.fgna.pocketdev.openedTabs(app))
            fun await(condition: () -> Boolean) {
                val deadline = System.nanoTime() + 90_000_000_000
                while (!condition()) {
                    assertTrue("Workspace timed out: ${workspace.state.value}", System.nanoTime() < deadline)
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
                    Thread.sleep(10)
                }
            }
            workspace.selectTab("first")
            // The last line counts, in the folder where the lines before it ended.
            workspace.setCommand("cd /\ncd '${dir.path}'\nls -l ../'${dir.name}'")
            workspace.runCommand()
            await { workspace.state.value.sessions["first"]?.workspaceListing != null }
            val listing = workspace.state.value.sessions.getValue("first").workspaceListing!!
            assertEquals(dir.canonicalPath, listing.directory.absolutePath)
            assertEquals(setOf(special, "second.txt"), listing.selectableNames)
            assertTrue(listing.directory.files.single { it.name == "folder" }.directory)
            assertFalse(listing.directory.files.any { it.name == ".hidden" })
            assertTrue(workspace.state.value.command.combinedOutput.contains("second.txt"))
            workspace.selectTab("second")
            assertNull(workspace.state.value.sessions["second"]?.workspaceListing)

            val vm = FileTransferViewModel(app)
            vm.selectServer(secondProfile.id)
            vm.finish()
            vm.refresh()
            assertNull(vm.finish().error)
            val before = vm.state.value
            // No phone folder configured: opening the picker keeps the exact source selection.
            assertNull(vm.state.value.phoneTreeUri)
            vm.requestWorkspaceDownload(listing, setOf(special))
            // The background check can finish before the caller observes busy, especially with no saved URI.
            val folderCheck = vm.finish()
            assertNull(folderCheck.error)
            assertTrue(folderCheck.choosePhoneFolder)
            assertTrue(phone.list().orEmpty().isEmpty())
            vm.phoneFolderAsked()
            vm.chooseWorkspaceFolder(DocumentsContract.buildTreeDocumentUri(FolderProvider.AUTHORITY, "root"))
            assertNull(vm.finish().error)
            assertEquals("from first", File(phone, special).readText())
            vm.requestWorkspaceDownload(listing, listing.selectableNames)
            assertNull(vm.finish().error)
            assertFalse(vm.state.value.choosePhoneFolder)
            assertEquals("second file", File(phone, "second.txt").readText())
            assertEquals("from first", File(phone, special.removeSuffix(".txt") + " (1).txt").readText())
            assertEquals(before.serverId, vm.state.value.serverId)
            assertEquals(before.serverPath, vm.state.value.serverPath)
            assertEquals(before.resolvedServerPath, vm.state.value.resolvedServerPath)
            assertEquals(before.serverFiles, vm.state.value.serverFiles)

            // Replaced by a directory: no recursive get and no phone file.
            File(dir, "second.txt").delete()
            File(dir, "second.txt").mkdir()
            vm.requestWorkspaceDownload(listing, setOf("second.txt"))
            assertNotNull(vm.finish().error)
            assertFalse(File(phone, "second (1).txt").exists())
            File(dir, "second.txt").delete()
            java.nio.file.Files.createSymbolicLink(File(dir, "second.txt").toPath(), File(dir, special).toPath())
            vm.requestWorkspaceDownload(listing, setOf("second.txt"))
            assertNotNull(vm.finish().error)
            assertFalse(File(phone, "second (1).txt").exists())

            dir.deleteRecursively()
            vm.requestWorkspaceDownload(listing, setOf(special))
            assertNotNull(vm.finish().error)
            assertFalse(dir.exists())
            workspace.selectTab("first")
            workspace.setCommand("pwd")
            workspace.runCommand()
            await { !workspace.state.value.command.running }
            assertNull(workspace.state.value.sessions.getValue("first").workspaceListing)
        }
    }

    @Test fun filesTravelBothWaysAndCanBeDeleted() = LocalSshd().use { sshd ->
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        val vm = connect(sshd)
        assertEquals(server.path, vm.state.value.resolvedServerPath)
        val name = "it's a \"test\" \$HOME.txt"
        File(phone, name).writeText("from phone")
        vm.refresh()
        val file = vm.finish().phoneFiles.single()
        vm.togglePhoneFile(file.uri)
        vm.uploadSelected()
        assertNull(vm.finish().error)
        assertEquals("from phone", File(server, name).readText())
        assertTrue(vm.state.value.selectedPhoneFiles.isEmpty())

        File(server, name).writeText("from server")
        vm.toggleServerFile(name)
        vm.downloadSelected()
        assertNull(vm.finish().error)
        assertEquals("from phone", File(phone, name).readText())
        val copyName = name.removeSuffix(".txt") + " (1).txt"
        assertEquals("from server", File(phone, copyName).readText())
        assertEquals(setOf(name, copyName), phone.list()!!.toSet())

        vm.deleteServerFile(name)
        assertNull(vm.finish().error)
        assertFalse(File(server, name).exists())
        assertTrue(File(phone, name).exists())
        vm.deletePhoneFile(vm.state.value.phoneFiles.first { it.name == name }.uri)
        assertNull(vm.finish().error)
        assertFalse(File(phone, name).exists())
    }

    @Test fun pickerAndDropImportsAreCopiedBeforePermissionIsReleasedAndUploadTogether() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        File(phone, "one.txt").writeText("one")
        File(phone, "two.txt").writeText("two")
        vm.refresh()
        vm.finish()
        var released = false
        var reads = 0
        FolderProvider.onRead = { assertFalse("Source grant must outlive reading", released); reads++ }
        try {
            vm.receiveFiles(vm.state.value.phoneFiles.map { Uri.parse(it.uri) }) {
                assertEquals(2, reads)
                released = true
            }
            assertNull(vm.finish().error)
        } finally { FolderProvider.onRead = null }
        assertTrue(released)
        assertEquals(2, vm.state.value.pendingUploads.size)
        // A temporary source grant may disappear as soon as the import finishes.
        phone.listFiles()!!.forEach { it.delete() }
        vm.uploadPending()
        assertNull(vm.finish().error)
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        assertEquals("one", File(server, "one.txt").readText())
        assertEquals("two", File(server, "two.txt").readText())
        assertTrue(vm.state.value.pendingUploads.isEmpty())
    }

    @Test fun filesWithTheSameNameFromDifferentProvidersOrFoldersStayDistinct() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        listOf("first", "second").forEach { folder ->
            File(phone, folder).mkdirs()
            File(phone, "$folder/same.txt").writeText(folder)
        }
        val uris = listOf("first", "second").map {
            DocumentsContract.buildDocumentUri(FolderProvider.AUTHORITY, "root/$it/same.txt")
        }
        vm.receiveFiles(uris)
        assertNull(vm.finish().error)
        vm.uploadPending()
        assertNull(vm.finish().error)
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        assertEquals("first", File(server, "same.txt").readText())
        assertEquals("second", File(server, "same (1).txt").readText())
    }

    @Test fun batchUploadKeepsExistingFilesAndDoesNotLeavePartialFiles() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        File(server, "same.txt").writeText("existing")
        File(phone, "same.txt").writeText("new")
        File(phone, "other.txt").writeText("other")
        vm.refresh()
        vm.finish().phoneFiles.forEach { vm.togglePhoneFile(it.uri) }
        vm.uploadSelected()
        assertNull(vm.finish().error)
        assertEquals("existing", File(server, "same.txt").readText())
        assertEquals("new", File(server, "same (1).txt").readText())
        assertEquals("other", File(server, "other.txt").readText())
        assertEquals(3, server.list()!!.size)
    }

    @Test fun foldersOpenAndUpReturnsToTheSameParentWithoutOldSelections() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        File(server, "child").mkdirs()
        File(server, "child/server.txt").writeText("server")
        File(phone, "child").mkdirs()
        File(phone, "child/phone.txt").writeText("phone")
        vm.refresh()
        vm.finish()
        vm.openServerFolder("child")
        assertEquals(listOf("server.txt"), vm.finish().serverFiles.map { it.name })
        vm.toggleServerFile("server.txt")
        vm.serverUp()
        assertTrue(vm.finish().selectedServerFiles.isEmpty())
        assertEquals(server.path, vm.state.value.resolvedServerPath)
        vm.openPhoneFolder(vm.state.value.phoneFiles.single().uri)
        assertEquals(listOf("phone.txt"), vm.finish().phoneFiles.map { it.name })
        vm.phoneUp()
        assertEquals(listOf("child"), vm.finish().phoneFiles.map { it.name })
    }

    @Test fun failedPhoneSaveRemovesPartialFileAndCanRetry() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        File(server, "one.txt").writeText("complete")
        vm.refresh()
        vm.finish()
        vm.toggleServerFile("one.txt")
        FolderProvider.failWrites = true
        try {
            vm.downloadSelected()
            assertNotNull(vm.finish().error)
            assertTrue(phone.list()!!.isEmpty())
            assertTrue(vm.state.value.canRetry)
        } finally { FolderProvider.failWrites = false }
        vm.retryTransfer()
        assertNull(vm.finish().error)
        assertEquals("complete", File(phone, "one.txt").readText())
    }

    @Test fun cancelUploadKeepsSelectionAndRetryFinishesWithoutAnActiveTransferLeak() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        File(phone, "one.txt").writeText("one")
        vm.refresh()
        vm.finish().phoneFiles.forEach { vm.togglePhoneFile(it.uri) }
        FolderProvider.onRead = { vm.cancelTransfer() }
        try {
            vm.uploadSelected()
            val cancelled = vm.finish()
            assertNull(cancelled.error)
            assertTrue(cancelled.message.orEmpty().contains("cancelled"))
            assertTrue(cancelled.canRetry)
            assertEquals(1, cancelled.selectedPhoneFiles.size)
            assertEquals(0, TransferActivityRegistry.activeCount())
            assertFalse(File(app.cacheDir, "transfer").exists())
        } finally { FolderProvider.onRead = null }
        vm.retryTransfer()
        assertNull(vm.finish().error)
        assertEquals("one", File(sshd.home, "Downloads/PocketDevTransfer/one.txt").readText())
    }

    @Test fun cancellingSecondPhoneSaveRetriesOnlyTheRemainingFile() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        val server = File(sshd.home, "Downloads/PocketDevTransfer")
        File(server, "one.txt").writeText("one")
        File(server, "two.txt").writeText("two")
        vm.refresh()
        vm.finish().serverFiles.forEach { vm.toggleServerFile(it.name) }
        var writes = 0
        FolderProvider.onWrite = { if (++writes == 2) vm.cancelTransfer() }
        try {
            vm.downloadSelected()
            assertTrue(vm.finish().message.orEmpty().contains("cancelled"))
            assertEquals(setOf("two.txt"), vm.state.value.selectedServerFiles)
            assertEquals(listOf("one.txt"), phone.list()!!.toList())
        } finally { FolderProvider.onWrite = null }
        vm.retryTransfer()
        assertNull(vm.finish().error)
        assertEquals(setOf("one.txt", "two.txt"), phone.list()!!.toSet())
        assertEquals("two", File(phone, "two.txt").readText())
    }

    @Test fun cancelledNetworkUploadCleansRemotePartialFile() = LocalSshd().use { sshd ->
        val source = File(phone, "large.bin").apply { writeBytes(ByteArray(500_000) { 42 }) }
        val remote = File(sshd.home, "transfer")
        var cancelled = false
        kotlinx.coroutines.runBlocking {
            try {
                SshFileTransferClient().upload(sshd.profile, sshd.clientKey, remote.path, listOf(source),
                    checkCancelled = { if (cancelled) throw java.io.IOException("cancelled") },
                ) { _, _, progress -> if (progress.contains("bytes")) cancelled = true }
                fail("Expected cancellation")
            } catch (expected: java.io.IOException) { assertTrue(cancelled) }
        }
        assertTrue(remote.list()!!.isEmpty())
    }

    @Test fun downloadsStillWorkWithAProviderThatCannotRename() = LocalSshd().use { sshd ->
        val vm = connect(sshd)
        File(sshd.home, "Downloads/PocketDevTransfer/one.txt").writeText("one")
        vm.refresh()
        vm.finish()
        vm.toggleServerFile("one.txt")
        FolderProvider.renameSupported = false
        try {
            vm.downloadSelected()
            assertNull(vm.finish().error)
            assertEquals(listOf("one.txt"), phone.list()!!.toList())
            assertEquals("one", File(phone, "one.txt").readText())
        } finally { FolderProvider.renameSupported = true }
    }

    @Test fun downloadNeverReplacesAFolder() = LocalSshd().use { sshd ->
        val server = File(sshd.home, "transfer").apply { mkdirs() }
        File(server, "photos").writeText("a file")
        File(phone, "photos").mkdirs()
        File(phone, "photos/precious.jpg").writeText("precious")
        val vm = connect(sshd)
        vm.openServer(server)
        vm.finish()
        vm.toggleServerFile("photos")
        vm.downloadSelected()
        assertTrue(vm.finish().error.orEmpty().contains("photos"))
        assertEquals("precious", File(phone, "photos/precious.jpg").readText())
    }

    @Test fun actionsApplyToTheListedDirectory() = LocalSshd().use { sshd ->
        val listed = File(sshd.home, "listed").apply { mkdirs() }
        val other = File(sshd.home, "other").apply { mkdirs() }
        for (directory in listOf(listed, other)) File(directory, "same.txt").writeText(directory.name)
        val vm = connect(sshd)
        vm.openServer(listed)
        vm.finish()
        // The field was edited, but the list still shows the first directory.
        vm.setServerPath(other.path)
        vm.toggleServerFile("same.txt")
        vm.downloadSelected()
        vm.finish()
        assertEquals("listed", File(phone, "same.txt").readText())
        vm.openServer(listed)
        vm.finish()
        vm.setServerPath(other.path)
        vm.deleteServerFile("same.txt")
        vm.finish()
        assertFalse(File(listed, "same.txt").exists())
        assertTrue(File(other, "same.txt").exists())

        File(sshd.home, "file").writeText("not a directory")
        vm.openServer(File(sshd.home, "file"))
        assertNotNull(vm.finish().error)
        assertTrue(vm.state.value.serverFiles.isEmpty())
    }
}
