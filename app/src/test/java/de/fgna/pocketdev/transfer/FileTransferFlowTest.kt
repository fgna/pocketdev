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
                else -> error(method)
            }
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, arguments: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, arguments: Array<out String>?) = 0

    companion object {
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
        FakeAndroidKeyStore.install()
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
    }

    private fun FileTransferViewModel.finish(): FileTransferState {
        val deadline = System.nanoTime() + 20_000_000_000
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
        assertEquals("from server", File(phone, name).readText())
        assertEquals(listOf(name), phone.list()!!.toList())

        vm.deleteServerFile(name)
        assertNull(vm.finish().error)
        assertFalse(File(server, name).exists())
        assertTrue(File(phone, name).exists())
        vm.deletePhoneFile(vm.state.value.phoneFiles.single().uri)
        assertNull(vm.finish().error)
        assertFalse(File(phone, name).exists())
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
