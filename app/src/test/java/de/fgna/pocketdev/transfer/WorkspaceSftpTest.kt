package de.fgna.pocketdev.transfer

import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkspaceSftpTest {
    @Test fun nonCreatingListingAndSingleAndMultipleDownloads() = LocalSshd().use { server ->
        runBlocking {
            val client = SshFileTransferClient()
            val folder = File(server.home, "listing dir").apply { mkdirs() }
            val name = "a file '\$HOME.txt"
            File(folder, name).writeText("first")
            File(folder, "second").writeText("second")
            File(folder, ".hidden").writeText("hidden")
            File(folder, "dir").mkdir()
            Files.createSymbolicLink(File(folder, "link").toPath(), File(folder, name).toPath())
            val listing = WorkspaceListing(server.profile, client.listWorkspace(server.profile, server.clientKey, folder.path)!!)
            assertEquals(setOf(name, "second"), listing.selectableNames)
            assertFalse(listing.directory.files.any { it.name == ".hidden" })
            // The same folder and its hidden file, listed from another one. A single file is no folder.
            suspend fun after(command: String) = client.listWorkspace(server.profile, server.clientKey, server.home.path, LsCommand.parse(command)!!)
            assertEquals(listing.directory, after("ls -l 'listing dir'"))
            assertEquals(setOf(name, "second", ".hidden"), WorkspaceListing(server.profile, after("ls -la listing\\ dir/dir/..")!!).selectableNames)
            assertNull(after("ls -l 'listing dir/second'"))
            Files.createSymbolicLink(File(server.home, "short").toPath(), folder.toPath())
            assertNull(after("ls -l short"))
            assertEquals(listing.directory, after("ls -l short/"))
            val stage = File(server.home, "stage")
            val progress = mutableListOf<Pair<Int, Int>>()
            suspend fun download(names: List<String>) = client.download(server.profile, server.clientKey,
                listing.directory.absolutePath, names, stage, workspace = true) { index, total, _ -> progress += index to total }
            assertEquals(listOf("first"), download(listOf(name)).map { it.readText() })
            assertEquals(listOf("first", "second"), download(listOf(name, "second")).map { it.readText() })
            assertTrue(progress.contains(1 to 1))
            assertTrue(progress.contains(2 to 2))
            // Many blocks are on their way at once; they must arrive complete and in order. An empty file is a file, too.
            val large = ByteArray(3_000_001).also { java.util.Random(1).nextBytes(it) }
            File(folder, "second").writeBytes(large)
            assertTrue(large.contentEquals(download(listOf("second")).single().readBytes()))
            File(folder, "second").writeBytes(ByteArray(0))
            assertEquals(0L, download(listOf("second")).single().length())
            File(folder, "second").delete()
            File(folder, "second").mkdir()
            assertTrue(runCatching { download(listOf("second")) }.isFailure)
            File(folder, "second").delete()
            Files.createSymbolicLink(File(folder, "second").toPath(), File(folder, name).toPath())
            assertTrue(runCatching { download(listOf("second")) }.isFailure)
            folder.deleteRecursively()
            assertTrue(runCatching { download(listOf(name)) }.isFailure)
            assertTrue(runCatching { client.listWorkspace(server.profile, server.clientKey, folder.path) }.isFailure)
            assertFalse(folder.exists())
        }
    }
}
