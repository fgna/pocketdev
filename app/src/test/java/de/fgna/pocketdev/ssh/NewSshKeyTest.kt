package de.fgna.pocketdev.ssh

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class NewSshKeyTest {
    private val LocalSshd.authorized get() = File(home, ".ssh/authorized_keys")

    /** The server reads its keys from another file, so the usual place links to it. */
    private fun LocalSshd.link(): String {
        val real = File(home.parentFile, "authorized")
        authorized.parentFile!!.mkdirs()
        Files.createSymbolicLink(authorized.toPath(), real.toPath())
        real.writeText("# mine\n" + real.readText().trimEnd())
        return real.readText()
    }

    @Test fun aNewKeyIsAddedTriedAndThenKept() = LocalSshd().use { sshd ->
        val before = sshd.link()
        val key = NewSshKey.create("PocketDev 2026-12-26")
        var kept: SshProfile? = null
        repeat(2) { key.use(sshd.profile, sshd.clientKey) { kept = it } }
        assertEquals(sshd.profile, kept)
        assertEquals("nothing else changes, and nothing is added twice", "$before\n${key.authorizedKey}\n", sshd.authorized.readText())
        assertTrue(Files.isSymbolicLink(sshd.authorized.toPath()))
        SshConnectionFactory.probe(sshd.profile, key.privateKey)
        // Another one can be created with the key of PocketDev, and the first sign-in still works.
        NewSshKey.create("PocketDev 2026-12-27").use(sshd.profile, key.privateKey) {}
        SshConnectionFactory.probe(sshd.profile, sshd.clientKey)
        assertEquals(4, sshd.authorized.readLines().size)
    }

    @Test fun aKeyThatDoesNotWorkIsRemovedAgain() = LocalSshd().use { sshd ->
        // Without the link this server never looks at the file.
        sshd.authorized.apply { parentFile!!.mkdirs(); writeText("ssh-ed25519 AAAA other's \\ key\n") }
        val error = assertThrows(IllegalStateException::class.java) {
            NewSshKey.create("PocketDev").use(sshd.profile, sshd.clientKey) { fail("must not be kept") }
        }
        assertTrue(error.message, error.message!!.startsWith("The server did not accept the new key."))
        assertTrue(error.message, error.message!!.endsWith("Your sign-in has not changed."))
        assertEquals("ssh-ed25519 AAAA other's \\ key\n", sshd.authorized.readText())
    }

    @Test fun aKeyThatCannotBeStoredIsRemovedAgain() = LocalSshd().use { sshd ->
        val before = sshd.link()
        val error = assertThrows(IllegalStateException::class.java) {
            NewSshKey.create("PocketDev").use(sshd.profile, sshd.clientKey) { error("No space left.") }
        }
        assertEquals("No space left. Your sign-in has not changed.", error.message)
        assertEquals("$before\n", sshd.authorized.readText())
    }

    @Test fun opensshReadsTheKey() {
        val folder = Files.createTempDirectory("key").toFile()
        try {
            val key = NewSshKey.create("PocketDev")
            val file = File(folder, "key").apply { writeText(key.privateKey); setReadable(false, false); setReadable(true, true); setWritable(false, false) }
            val process = ProcessBuilder("ssh-keygen", "-y", "-f", file.path).redirectErrorStream(true).start()
            val public = process.inputStream.bufferedReader().readText().trim()
            assertEquals(key.authorizedKey.split(' ').take(2), public.split(' ').take(2))
            assertNotEquals(key.authorizedKey, NewSshKey.create("PocketDev").authorizedKey)
        } finally {
            folder.deleteRecursively()
        }
    }
}
