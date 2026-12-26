package de.fgna.pocketdev.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshVersionsTest {
    @Test fun componentsNameTheirVersions() {
        assertTrue(SshVersions.client, SshVersions.client.matches(Regex("SSHJ \\d+\\.\\d+.*")))
        assertTrue(SshVersions.cryptography, SshVersions.cryptography.matches(Regex("Bouncy ?Castle \\d+\\.\\d+.*")))
    }

    @Test fun serverTextIsReadableAndHarmless() {
        assertEquals("OpenSSH 9.6p1 Ubuntu-3ubuntu13", SshVersions.software("SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13"))
        assertEquals("dropbear 2024.85", SshVersions.software("SSH-2.0-dropbear_2024.85"))
        assertEquals("Unknown", SshVersions.software(""))
        assertEquals("ab", SshVersions.software("SSH-2.0-a\u001b\nb"))
        assertEquals(80, SshVersions.software("x".repeat(500)).length)
    }

    @Test fun aConnectionTellsWhatTheServerUses() = LocalSshd().use { sshd ->
        assertNull(SshVersions.of(sshd.profile))
        // Nothing is remembered of a server that is not trusted yet.
        SshConnectionFactory.probe(sshd.profile.copy(hostKeySha256 = ""), sshd.clientKey)
        assertNull(SshVersions.of(sshd.profile.copy(hostKeySha256 = "")))
        SshConnectionFactory.probe(sshd.profile, sshd.clientKey)
        val info = SshVersions.of(sshd.profile)!!
        assertTrue(info.toString(), info.software.startsWith("OpenSSH "))
        assertEquals(info.toString(), 3, info.algorithms.split(" · ").size)
    }
}
