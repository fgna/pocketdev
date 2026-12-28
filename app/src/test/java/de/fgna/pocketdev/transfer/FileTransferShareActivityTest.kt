package de.fgna.pocketdev.transfer

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelProvider
import de.fgna.pocketdev.FakeAndroidKeyStore
import de.fgna.pocketdev.InteractiveMainActivity
import de.fgna.pocketdev.forgetEarlierApplication
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FolderGrantApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class FileTransferShareActivityTest {
    @Test fun coldAndWarmAndroidSharesPrepareFilesInTheSameActivityViewModel() {
        forgetEarlierApplication()
        val app = RuntimeEnvironment.getApplication()
        FakeAndroidKeyStore.install()
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
        val uris = listOf("one.txt", "two.txt").map { name ->
            File(FolderProvider.folder(app), name).writeText(name)
            DocumentsContract.buildDocumentUri(FolderProvider.AUTHORITY, "root/$name")
        }
        // What a session leaves behind if Android ends the app before the upload.
        val leftover = File(app.cacheDir, "incoming/earlier/0/private.txt").apply { parentFile!!.mkdirs(); writeText("old") }
        val share = fileShareIntent(app, uris).setClass(app, InteractiveMainActivity::class.java)
        val controller = Robolectric.buildActivity(InteractiveMainActivity::class.java, share).setup()
        try {
            val vm = ViewModelProvider(controller.get())[FileTransferViewModel::class.java]
            assertSame(app, vm.getApplication())
            fun awaitPending(count: Int) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                while (vm.state.value.busy || vm.state.value.pendingUploads.size != count) {
                    assertTrue(vm.state.value.toString(), System.nanoTime() < deadline)
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
                    Thread.sleep(10)
                }
            }
            awaitPending(2)
            assertFalse(leftover.exists())
            assertEquals(listOf("one.txt", "two.txt"), vm.state.value.pendingUploads.map { it.name })
            vm.state.value.pendingUploads.forEach { assertEquals(it.name, File(Uri.parse(it.uri).path!!).readText()) }
            controller.newIntent(fileShareIntent(app, listOf(uris.first())))
            awaitPending(3)
            assertSame(vm, ViewModelProvider(controller.get())[FileTransferViewModel::class.java])
            assertEquals(0, TransferActivityRegistry.activeCount())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
