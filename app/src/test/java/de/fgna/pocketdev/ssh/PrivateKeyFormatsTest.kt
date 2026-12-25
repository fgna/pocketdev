package de.fgna.pocketdev.ssh

import java.io.File
import java.nio.file.Files
import java.security.KeyFactory
import java.security.Provider
import java.security.Security
import kotlin.system.exitProcess
import org.junit.Assert.*
import org.junit.Test

/** Every format of ssh-keygen must sign in, with the Java providers and with Conscrypt, the default on Android. */
class PrivateKeyFormatsTest {
    private fun signIn() {
        for (type in listOf("rsa", "ecdsa", "ed25519")) for (format in if (type == "ed25519") listOf("RFC4716") else listOf("PEM", "PKCS8", "RFC4716")) LocalSshd(clientKeyType = type).use { sshd ->
            val file = Files.createTempFile("key", "").toFile()
            try {
                file.writeText(sshd.clientKey)
                file.setReadable(false, false); file.setReadable(true, true)
                val change = ProcessBuilder("ssh-keygen", "-q", "-p", "-N", "", "-m", format, "-f", file.path).redirectErrorStream(true).start()
                assertEquals(change.inputStream.bufferedReader().readText(), 0, change.waitFor())
                val user = runCatching { SshConnectionFactory.withClient(sshd.profile, file.readText()) { it.isAuthenticated } }
                assertEquals("$type $format: ${user.exceptionOrNull()}", true, user.getOrNull())
            } finally {
                file.delete()
            }
        }
    }

    @Test fun allFormatsWorkWithJavaProviders() = signIn()

    @Test fun allFormatsWorkWithConscrypt() = signInWithConscrypt(ownEd25519 = false)

    /** Newer Android versions bring their own Ed25519, whose keys SSHJ does not recognize. */
    @Test fun allFormatsWorkWithTheConscryptOfNewerAndroidVersions() =
        signInWithConscrypt(ownEd25519 = true, System.getProperty("pocketdev.newer.conscrypt") + File.pathSeparator)

    private fun signInWithConscrypt(ownEd25519: Boolean, first: String = "") {
        // Replacing the providers would affect all later tests in this JVM, so it happens in another one.
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-cp", first + System.getProperty("java.class.path"), PrivateKeyFormatsTest::class.java.name, "$ownEd25519")
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        assertTrue(output, output.contains(DONE))
    }

    companion object {
        private const val DONE = "all formats signed in with Conscrypt"

        @JvmStatic fun main(arguments: Array<String>) {
            Security.insertProviderAt(Class.forName("org.conscrypt.OpenSSLProvider").getConstructor().newInstance() as Provider, 1)
            check(KeyFactory.getInstance("RSA").provider.name == "Conscrypt")
            check((KeyFactory.getInstance("Ed25519").provider.name == "Conscrypt") == arguments.single().toBoolean())
            PrivateKeyFormatsTest().signIn()
            println(DONE)
            exitProcess(0)
        }
    }
}
