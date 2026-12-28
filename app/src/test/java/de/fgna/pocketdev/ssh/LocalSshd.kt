package de.fgna.pocketdev.ssh

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue

/** A throwaway loopback OpenSSH server with generated keys. Tests are skipped where sshd is absent. */
internal class LocalSshd(hostKeyType: String = "ed25519", clientKeyType: String = "ed25519", options: String = "") : AutoCloseable {
    private val dir: File = Files.createTempDirectory("pocketdev-sshd").toFile()
    private val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    private val server: Process

    /** Home directory of every remote command, so tests never touch the developer's own files or agents. */
    val home: File = File(dir, "home").apply { mkdirs(); setReadable(true, false); setWritable(true, false); setExecutable(true, false) }
    val clientKey: String
    val profile: SshProfile

    init {
        val sshd = listOf("/usr/sbin/sshd", "/usr/bin/sshd").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("OpenSSH server is not installed", sshd != null)
        // Root-run servers need the privilege separation directory; it is absent in some containers.
        if (System.getProperty("user.name") == "root") assumeTrue(File("/run/sshd").let { it.isDirectory || it.mkdirs() })
        keygen(hostKeyType, "host")
        keygen(clientKeyType, "client")
        clientKey = File(dir, "client").readText()
        File(dir, "authorized").writeText(File(dir, "client.pub").readText())
        File(dir, "config").writeText(
            """
            ListenAddress 127.0.0.1
            Port $port
            HostKey $dir/host
            PidFile $dir/pid
            AuthorizedKeysFile $dir/authorized
            PermitRootLogin yes
            PasswordAuthentication no
            StrictModes no
            MaxStartups 50
            SetEnv HOME=$home
            Subsystem sftp internal-sftp
            """.trimIndent() + "\n$options\n",
        )
        // The machine that runs the tests may use Nightshift itself. Its real log must not get into them.
        File(home, ".local/bin/journalctl").apply { parentFile!!.mkdirs(); writeText("#!/bin/sh\n"); setExecutable(true, false) }
        server = ProcessBuilder(sshd!!.path, "-D", "-e", "-f", "$dir/config")
            .redirectErrorStream(true).redirectOutput(File(dir, "log")).start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (runCatching { Socket("127.0.0.1", port).close() }.isFailure) {
            check(server.isAlive && System.nanoTime() < deadline) { "sshd did not start: ${log()}" }
            Thread.sleep(50)
        }
        profile = SshProfile(
            host = "127.0.0.1", port = port, username = System.getProperty("user.name").orEmpty(),
            hostKeySha256 = fingerprint(), authMode = AuthMode.PRIVATE_KEY,
        )
    }

    fun log(): String = File(dir, "log").takeIf(File::isFile)?.readText().orEmpty()

    /**
     * Ends every open connection like a lost network. New ones are still accepted.
     * Tests compile against Android's [Process], which offers neither its pid nor its children, so the pid comes from sshd.
     * All descendants, because sshd can hold a connection in a child of its child.
     */
    fun dropConnections() {
        val pid = File(dir, "pid").readText().trim().toLong()
        ProcessHandle.of(pid).get().descendants().forEach { it.destroyForcibly() }
    }

    private fun keygen(type: String, name: String) =
        run("ssh-keygen", "-q", "-t", type, "-N", "", "-f", "$dir/$name")

    fun clientFingerprint(): String = run("ssh-keygen", "-lf", "$dir/client.pub").split(' ')[1]

    fun clientKeyWithPassphrase(): String {
        val encrypted = File(dir, "client-encrypted")
        Files.copy(File(dir, "client").toPath(), encrypted.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
        run("ssh-keygen", "-p", "-P", "", "-N", "fixture only", "-f", encrypted.path)
        return encrypted.readText()
    }

    fun fingerprint(hash: String = "sha256"): String = run("ssh-keygen", "-l", "-E", hash, "-f", "$dir/host.pub").split(' ')[1]

    private fun run(vararg command: String): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
        return output
    }

    override fun close() {
        server.destroy()
        server.waitFor(5, TimeUnit.SECONDS)
        // Agents outlive their SSH connection by design; end the ones started below this home.
        ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains("ssh-agent -a ${home.path}/") }
            .forEach { it.destroy() }
        dir.deleteRecursively()
    }
}
