package de.fgna.pocketdev.transfer

import de.fgna.pocketdev.ssh.SshProfile
import org.junit.Assert.*
import org.junit.Test

class WorkspaceListingTest {
    private val profile = SshProfile("example.invalid", username = "developer", hostKeySha256 = "SHA256:fixture")
    private val listing = WorkspaceListing(profile, RemoteDirectoryListing("/project", listOf(
        RemoteTransferFile("a file.txt", 1, false),
        RemoteTransferFile("a'\$b.txt", 2, false),
        RemoteTransferFile("folder", 0, true),
        RemoteTransferFile("link", 0, false, false),
        RemoteTransferFile("../bad", 0, false),
    )))

    @Test fun onlySafeRegularFilesCanBeSelected() {
        assertEquals(setOf("a file.txt", "a'\$b.txt"), listing.selectableNames)
        assertEquals(listOf("a file.txt", "a'\$b.txt"), listing.selected(listing.selectableNames))
        assertEquals(listOf("a file.txt"), listing.selected(setOf("a file.txt")))
        for (name in listOf("link", "folder", "../bad", "unknown")) {
            assertTrue(runCatching { listing.selected(setOf(name)) }.isFailure)
        }
    }

    @Test fun originMustStillBeTheSameTrustedAccount() {
        assertTrue(listing.matches(profile.copy(name = "Renamed")))
        assertFalse(listing.matches(profile.copy(id = "other")))
        assertFalse(listing.matches(profile.copy(port = 2222)))
        assertFalse(listing.matches(profile.copy(hostKeySha256 = "SHA256:other")))
        assertFalse(listing.matches(profile.copy(username = "other")))
    }
}
