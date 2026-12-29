package de.fgna.pocketdev.ssh

import de.fgna.pocketdev.project.ProjectCommandBuilder
import java.io.File
import java.security.Security
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.*
import org.junit.Test

/** Exercises the real transport, authentication and shell path against a loopback OpenSSH server. */
class SshdIntegrationTest {
    private fun run(sshd: LocalSshd, command: String, id: String? = "tab"): Pair<Int?, String> = runBlocking {
        withTimeout(90_000) {
            val events = SshjCommandExecutor().execute(sshd.profile, sshd.clientKey, command, commandId = id).toList()
            val failure = events.filterIsInstance<CommandEvent.ConnectionFailed>().firstOrNull()
            assertNull("${failure?.message}\n${sshd.log()}", failure)
            events.filterIsInstance<CommandEvent.Completed>().single().exitCode to
                events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text }
        }
    }

    @Test fun ed25519HostAndClientKeysConnect() = LocalSshd().use { sshd ->
        assertEquals(0 to "ok", run(sshd, "printf ok"))
    }

    @Test fun ecdsaHostAndClientKeysConnect() = LocalSshd("ecdsa", "ecdsa").use { sshd ->
        assertEquals(0 to "ok", run(sshd, "printf ok"))
    }

    @Test fun rsaHostAndClientKeysStillConnect() = LocalSshd("rsa", "rsa").use { sshd ->
        assertEquals(0 to "ok", run(sshd, "printf ok"))
    }

    @Test fun unreadableKeyIsDescribedWithoutShowingIt() = LocalSshd().use { sshd ->
        val body = sshd.clientKey.substringAfter('\n')
        val error = failure(sshd.profile, body)
        assertEquals(SshFailureKind.INVALID_PRIVATE_KEY, error.kind)
        assertTrue(error.message, error.message.contains("Paste the complete key"))
        assertFalse(error.message, error.message.contains(body.take(10)))
    }

    @Test fun unreadableOpenSshBodyIsAKeyError() = LocalSshd().use { sshd ->
        val brokenKey = sshd.clientKey.lineSequence().filter { it.startsWith("-----") }.joinToString("\n")
        val error = failure(sshd.profile, brokenKey)
        assertEquals(SshFailureKind.INVALID_PRIVATE_KEY, error.kind)
        assertNull(error.publicKeyFingerprint)
    }

    @Test fun protectedKeyExplainsThatAPassphraseIsNeeded() = LocalSshd().use { sshd ->
        val error = failure(sshd.profile, sshd.clientKeyWithPassphrase())
        assertEquals(SshFailureKind.PASSPHRASE_REQUIRED, error.kind)
        assertTrue(error.message.contains("requires a passphrase"))
        assertNull(error.publicKeyFingerprint)
    }

    @Test fun smallPacketsAreSentAtOnce() = SshConnectionFactory.createClient().use { client ->
        client.socketFactory.createSocket().use { assertTrue(it.tcpNoDelay) }
    }

    @Test fun brokenAlgorithmsAreRefused() {
        for (options in listOf(
            "Ciphers 3des-cbc", "Ciphers aes128-cbc", "Ciphers aes128-ctr\nMACs hmac-sha1", "Ciphers aes128-ctr\nMACs hmac-md5",
            "KexAlgorithms diffie-hellman-group1-sha1", "KexAlgorithms diffie-hellman-group14-sha1",
        )) LocalSshd(options = options).use { sshd ->
            assertEquals(options, SshFailureKind.INCOMPATIBLE, failure(sshd.profile, sshd.clientKey).kind)
        }
    }

    @Test fun everyOfferedAlgorithmConnects() {
        // A plain JVM has no ChaCha20 that SSHJ can use. Otherwise it is only there if a Robolectric test ran before.
        val added = Security.addProvider(BouncyCastleProvider()) != -1
        try { connectWithEveryAlgorithm() } finally { if (added) Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME) }
    }

    private fun connectWithEveryAlgorithm() {
        for (options in listOf(
            "Ciphers aes256-ctr\nMACs hmac-sha2-256-etm@openssh.com", "Ciphers aes128-ctr\nMACs hmac-sha2-512-etm@openssh.com",
            "Ciphers aes192-ctr\nMACs hmac-sha2-256", "Ciphers aes256-ctr\nMACs hmac-sha2-512",
            "Ciphers aes256-gcm@openssh.com", "Ciphers aes128-gcm@openssh.com", "Ciphers chacha20-poly1305@openssh.com",
        ) + listOf(
            "curve25519-sha256@libssh.org", "ecdh-sha2-nistp256", "ecdh-sha2-nistp384", "ecdh-sha2-nistp521",
            "diffie-hellman-group14-sha256", "diffie-hellman-group16-sha512", "diffie-hellman-group18-sha512",
            "diffie-hellman-group-exchange-sha256",
        ).map { "KexAlgorithms $it" }) LocalSshd(options = options).use { sshd ->
            val result = runCatching { SshConnectionFactory.withClient(sshd.profile, sshd.clientKey) { it.isAuthenticated } }
            assertEquals("$options: ${result.exceptionOrNull()}", true, result.getOrNull())
        }
    }

    @Test fun firstContactShowsTheFingerprintThatOpenSshPrints() {
        for (type in listOf("rsa", "ed25519", "ecdsa")) LocalSshd(type).use { sshd ->
            val events = runBlocking { withTimeout(90_000) {
                SshjCommandExecutor().execute(sshd.profile.copy(hostKeySha256 = ""), "never sent", "true").toList()
            } }
            assertEquals(CommandEvent.HostKeyTrustRequired(sshd.profile.hostKeySha256), events.last())
        }
    }

    @Test fun md5PinsFromOlderVersionsStayValid() = LocalSshd("rsa").use { sshd ->
        val old = sshd.profile.copy(hostKeySha256 = sshd.fingerprint("md5").removePrefix("MD5:"))
        val events = runBlocking { withTimeout(90_000) { SshjCommandExecutor().execute(old, sshd.clientKey, "true").toList() } }
        assertEquals(CommandEvent.Completed(0), events.last())
    }

    @Test fun indentedMultilineCommandsReachTheShellUnchanged() = LocalSshd("rsa", "rsa").use { sshd ->
        val command = "printf '%s' 'a\n                  b\n                c'"
        val (exit, output) = run(sshd, ProjectCommandBuilder.trackedInDirectory("/tmp", command, "tab"))
        assertEquals(0, exit)
        assertEquals("a\n                  b\n                c", output.substringBefore("\n__POCKETDEV_CWD__"))
    }

    @Test fun stopEndsProcessesThatIgnoreInterrupt() = LocalSshd("rsa", "rsa").use { sshd ->
        val pidFile = File.createTempFile("pocketdev-pid", null)
        try {
            runBlocking {
                withTimeout(25_000) {
                    val events = CopyOnWriteArrayList<CommandEvent>()
                    val job = launch(Dispatchers.IO) {
                        SshjCommandExecutor().execute(sshd.profile, sshd.clientKey,
                            "trap '' INT; sleep 300 & echo $! > ${pidFile.path}; echo started; wait", commandId = "stop")
                            .collect(events::add)
                    }
                    while (events.none { it is CommandEvent.Output }) Thread.sleep(20)
                    assertTrue(SshjCommandExecutor.cancelMatching("stop"))
                    job.join()
                    assertEquals(130, (events.last() as CommandEvent.Completed).exitCode)
                }
            }
            val pid = pidFile.readText().trim()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (File("/proc/$pid").exists() && System.nanoTime() < deadline) Thread.sleep(50)
            assertFalse("process survived Stop", File("/proc/$pid").exists())
        } finally {
            runCatching { ProcessHandle.of(pidFile.readText().trim().toLong()).ifPresent { it.destroyForcibly() } }
            pidFile.delete()
        }
    }

    @Test fun ptyRunsInteractiveProgramAndCloses() = LocalSshd("rsa", "rsa").use { sshd ->
        runBlocking {
            withTimeout(90_000) {
                val screen = TerminalScreen(80, 24)
                val session = PtyTerminalSession()
                val job = launch(Dispatchers.IO) {
                    session.run(sshd.profile, sshd.clientKey, { 80 to 24 }) { screen.accept(it) }
                }
                while (!session.send("read -r -p 'Reply: ' x; echo \"got:\$x\"\n")) delay(1)
                while (screen.render().lines().none { it.startsWith("Reply:") }) delay(1)
                assertTrue(session.send("hello\r"))
                while (!screen.render().contains("got:hello")) delay(1)
                session.close()
                job.join()
            }
        }
    }

    private fun failure(profile: SshProfile, secret: String, command: String = "true"): CommandEvent.ConnectionFailed = runBlocking {
        withTimeout(90_000) {
            SshjCommandExecutor().execute(profile, secret, command, commandId = "failure").toList().last() as CommandEvent.ConnectionFailed
        }
    }

    @Test fun failuresNameTheSettingThatNeedsAttention() = LocalSshd().use { sshd ->
        LocalSshd().use { other ->
            val rejected = failure(sshd.profile, other.clientKey)
            assertEquals(SshFailureKind.AUTHENTICATION, rejected.kind)
            assertEquals(other.clientFingerprint(), rejected.publicKeyFingerprint)
            assertTrue(rejected.message.contains(other.clientFingerprint()))
            assertEquals(SshFailureKind.INVALID_PRIVATE_KEY, failure(sshd.profile, "not a key").kind)
            assertEquals(SshFailureKind.HOST_KEY,
                failure(sshd.profile.copy(hostKeySha256 = other.profile.hostKeySha256), sshd.clientKey).kind)
        }
        val unusedPort = java.net.ServerSocket(0).use { it.localPort }
        assertEquals(SshFailureKind.UNREACHABLE, failure(sshd.profile.copy(port = unusedPort), sshd.clientKey).kind)
    }

    @Test fun lostConnectionIsReportedInsteadOfThrown() = LocalSshd().use { sshd ->
        // The parent of the remote shell is this connection's sshd process.
        val lost = failure(sshd.profile, sshd.clientKey, "echo partial; sleep 0.3; kill -9 \$PPID; sleep 5")
        assertEquals(SshFailureKind.UNREACHABLE, lost.kind)
    }

    @Test fun stopWorksWhileStillConnecting() {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { silent ->
            runBlocking {
                withTimeout(10_000) {
                    val events = CopyOnWriteArrayList<CommandEvent>()
                    val job = launch(Dispatchers.IO) {
                        SshjCommandExecutor().execute(SshProfile("127.0.0.1", silent.localPort, "x",
                            "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"), "x", "true", commandId = "connecting").collect(events::add)
                    }
                    while (!SshjCommandExecutor.cancelMatching("connecting")) Thread.sleep(20)
                    job.join()
                    assertEquals(130, (events.last() as CommandEvent.Completed).exitCode)
                    assertEquals(0, SshjCommandExecutor.activeUserCommandCount())
                }
            }
        }
    }

    @Test fun stopEndsEveryPhaseOfConnectingAtOnce() = LocalSshd().use { sshd ->
        runBlocking {
            for (delayMs in listOf(0L, 5, 10, 15, 20, 30, 40, 60, 80, 120, 200)) {
                val events = CopyOnWriteArrayList<CommandEvent>()
                val job = launch(Dispatchers.IO) {
                    SshjCommandExecutor().execute(sshd.profile, sshd.clientKey, "read -r x", commandId = "early-$delayMs").collect(events::add)
                }
                withTimeout(5_000) {
                    while (SshjCommandExecutor.activeUserCommandCount() == 0) delay(1)
                    delay(delayMs)
                    withContext(Dispatchers.IO) { assertTrue(SshjCommandExecutor.cancelMatching("early-$delayMs")) }
                    job.join()
                }
                assertEquals(130, (events.last() as CommandEvent.Completed).exitCode)
            }
        }
    }

    @Test fun stopNeverMatchesAnotherCommandByText() = LocalSshd().use { sshd ->
        runBlocking {
            withTimeout(90_000) {
                val events = CopyOnWriteArrayList<CommandEvent>()
                val job = launch(Dispatchers.IO) {
                    SshjCommandExecutor().execute(sshd.profile, sshd.clientKey, "echo tab-2; read -r x", commandId = "tab-1").collect(events::add)
                }
                while (events.none { it is CommandEvent.Output }) Thread.sleep(20)
                assertFalse(SshjCommandExecutor.cancelMatching("tab-2"))
                assertTrue(SshjCommandExecutor.cancelMatching("tab-1"))
                job.join()
            }
        }
    }

    @Test fun parallelTabsShareOneGitKeyAgent() = LocalSshd().use { sshd ->
        val sockets = runBlocking(Dispatchers.IO) {
            (1..4).map { tab ->
                async { run(sshd, GitSshAgent.wrap("ssh-add -l >/dev/null 2>&1; echo $?"), "agent-$tab") }
            }.awaitAll()
        }
        // Exit status 1 means that an agent answered and holds no key yet; 2 would mean no agent.
        assertEquals(List(4) { 0 to "1\n" }, sockets)
        val agents = ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains("ssh-agent -a ${sshd.home}/") }.count()
        assertEquals(1, agents)
    }

    @Test fun slowAgentStartIsNotOvertakenByWaitingTabs() = LocalSshd().use { sshd ->
        val bin = File(sshd.home, "slow-bin").apply { mkdirs() }
        File(bin, "ssh-agent").apply {
            writeText("#!/bin/sh\necho start >> '${sshd.home}/starts'\n/bin/sleep 1.3\nPATH=\"\${PATH#*:}\" exec ssh-agent \"\$@\"\n")
            setExecutable(true)
        }
        // As many looks as in 13 seconds, longer than tabs once waited, but ten times as fast.
        File(bin, "sleep").apply { writeText("#!/bin/sh\nexec /bin/sleep 0.1\n"); setExecutable(true) }
        val command = "PATH='$bin':\"\$PATH\"\n" + GitSshAgent.wrap("ssh-add -l >/dev/null 2>&1; echo $?")
        val tabs = runBlocking(Dispatchers.IO) {
            (1..3).map { tab -> async { run(sshd, command, "slow-agent-$tab") } }.awaitAll()
        }
        assertEquals(List(3) { 0 to "1\n" }, tabs)
        assertEquals(listOf("start"), File(sshd.home, "starts").readLines())
    }

    @Test fun anInterruptedAgentStartDoesNotBlockTheNextOne() = LocalSshd().use { sshd ->
        val gone = ProcessBuilder("sh", "-c", "echo \$\$").start().inputStream.bufferedReader().readText().trim()
        val cache = File(sshd.home, ".cache/pocketdev").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(cache, "ssh-agent.sock.holder").toPath(), java.nio.file.Path.of("$gone"))
        val tabs = runBlocking(Dispatchers.IO) {
            (1..3).map { tab -> async { run(sshd, GitSshAgent.wrap("ssh-add -l >/dev/null 2>&1; echo $?"), "left-$tab") } }.awaitAll()
        }
        assertEquals(List(3) { 0 to "1\n" }, tabs)
        assertEquals(listOf("ssh-agent.sock"), cache.list()!!.toList())
    }

    @Test fun filesAndApksSurviveTheRoundTrip() = LocalSshd().use { sshd ->
        val root = java.nio.file.Files.createTempDirectory("pocketdev-files").toFile()
        try {
            val content = ByteArray(300_000) { (it * 31).toByte() }
            val source = File(root, "it's ä.bin").apply { writeBytes(content) }
            val server = File(root, "server dir")
            val apk = File(root, "project/build/outputs/apk/debug/app.apk").apply { parentFile!!.mkdirs(); writeBytes(content) }
            runBlocking {
                withTimeout(90_000) {
                    val client = de.fgna.pocketdev.transfer.SshFileTransferClient()
                    client.upload(sshd.profile, sshd.clientKey, server.path, listOf(source)) { _, _, _ -> }
                    assertEquals(listOf(source.name), client.list(sshd.profile, sshd.clientKey, server.path).files.map { it.name })
                    val back = client.download(sshd.profile, sshd.clientKey, server.path, listOf(source.name), File(root, "back")) { _, _, _ -> }
                    assertArrayEquals(content, back.single().readBytes())
                    val downloaded = de.fgna.pocketdev.artifact.SshArtifactRetriever().downloadLatestApk(
                        sshd.profile, sshd.clientKey,
                        de.fgna.pocketdev.project.ProjectConfig("p", File(root, "project").path, "", ""), File(root, "apk"),
                    )
                    assertArrayEquals(content, downloaded.localFile.readBytes())
                    assertEquals(apk.canonicalPath, downloaded.remotePath)
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
