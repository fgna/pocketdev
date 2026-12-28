package de.fgna.pocketdev.preview

import de.fgna.pocketdev.ssh.LocalSshd
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class Issue452WebPreviewTest {
    private class Running(val session: WebPreviewSession) : AutoCloseable {
        val states = CopyOnWriteArrayList<WebPreviewState>()
        lateinit var thread: Thread
        fun start(sshd: LocalSshd, target: WebPreviewTarget, profile: de.fgna.pocketdev.ssh.SshProfile = sshd.profile) {
            thread = Thread { session.run(profile, sshd.clientKey, target) }.apply { start() }
        }
        fun await(predicate: (WebPreviewState) -> Boolean): WebPreviewState {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
            while (System.nanoTime() < deadline) {
                states.lastOrNull()?.let { if (predicate(it)) return it }
                Thread.sleep(25)
            }
            error("Preview did not reach expected state: $states")
        }
        fun ready() = await { it.phase == PreviewPhase.READY || it.phase == PreviewPhase.FAILED }.also {
            assertEquals(it.toString(), PreviewPhase.READY, it.phase)
        }
        override fun close() { session.close(); thread.join(5000); assertFalse("preview worker stopped: ${thread.stackTrace.joinToString("\n")}", thread.isAlive) }
    }

    private fun running(localPort: Int = 0): Running {
        lateinit var running: Running
        running = Running(WebPreviewSession(localPort = localPort) { running.states += it })
        return running
    }

    private fun get(url: String): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 3000
        connection.readTimeout = 3000
        return try {
            val code = connection.responseCode
            code to (if (code == 200) connection.inputStream.bufferedReader().use { it.readText() } else "")
        } finally { connection.disconnect() }
    }

    @Test fun localhostUrlsAreStrictAndKeepTheirRawSuffix() {
        for (directory in listOf("", ".", "relative/site", "/", "//", "///", "/tmp/site\nother")) {
            assertTrue(runCatching { WebPreviewTarget.Static(directory) }.isFailure)
        }
        for (host in listOf("localhost", "127.0.0.1", "[::1]")) {
            val target = WebPreviewTarget.Existing.parse("http://$host:4312/a%2Fb?token=a%26b#part")
            assertEquals(4312, target.port)
            assertEquals("http://127.0.0.1:8123/a%2Fb?token=a%26b#part", target.browserUrl(8123))
        }
        assertEquals(80, WebPreviewTarget.Existing.parse("http://localhost/").port)
        for (url in listOf("https://localhost:3000", "http://example.com:3000", "http://127.1:3000", "http://0.0.0.0:3000", "http://localhost.example:3000", "http://user@localhost:3000", "http://localhost:0", "http://localhost:65536", "http://localhost:-1", "http://localhost:abc", "http://localhost:3000/\nsecret")) {
            assertTrue(url, runCatching { WebPreviewTarget.Existing.parse(url) }.isFailure)
        }
        assertEquals(listOf("http://localhost:3000/a?q=b#c"), previewOutputUrls("Ready http://localhost:3000/a?q=b#c\nhttps://example.com http://0.0.0.0:4000"))
    }

    @Test fun realSshHttpRoundTripConfinesFilesAndStopClosesOwnedServer() = LocalSshd().use { sshd ->
        val root = File(sshd.home, "website ' space").apply { mkdirs() }
        File(root, "index.html").writeText("preview one")
        File(root, "file.txt").writeText("asset")
        File(root, ".env").writeText("secret")
        File(root, "id_rsa").writeText("secret")
        File(root, "private.key").writeText("secret")
        val outside = File(sshd.home, "outside.txt").apply { writeText("outside") }
        Files.createSymbolicLink(File(root, "link.txt").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "linked").toPath(), sshd.home.toPath())
        running().use { preview ->
            preview.start(sshd, WebPreviewTarget.Static(root.path))
            val ready = preview.ready()
            val base = ready.browserUrl!!
            assertEquals(200 to "preview one", get(base))
            File(root, "index.html").writeText("preview two")
            assertEquals(200 to "preview two", get(base))
            assertEquals(200 to "asset", get(base + "file.txt"))
            for (path in listOf("../outside.txt", "%2e%2e/outside.txt", "link.txt", "linked/outside.txt", ".env", "%2eenv", "id_rsa", "private.key", "%00", "linked%2foutside.txt")) {
                assertEquals(path, 404, get(base + path).first)
            }
            val remotePort = ready.remotePort!!
            val pid = ready.remotePid!!
            assertTrue("actual owned process identity", ProcessHandle.of(pid).get().info().arguments().orElse(emptyArray()).contains(root.path))
            preview.session.close()
            preview.await { it.phase == PreviewPhase.STOPPED }
            assertTrue(runCatching { get(base) }.isFailure)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (runCatching { get("http://127.0.0.1:$remotePort/") }.isSuccess && System.nanoTime() < deadline) Thread.sleep(25)
            assertTrue("owned Python server exited", runCatching { get("http://127.0.0.1:$remotePort/") }.isFailure)
            assertFalse("owned PID exited", ProcessHandle.of(pid).map { it.isAlive }.orElse(false))
        }
    }

    @Test fun existingServerIsForwardedButNeverStopped() = LocalSshd().use { sshd ->
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/page") { exchange ->
            val bytes = exchange.requestURI.rawQuery.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val original = "http://localhost:${server.address.port}/page?q=a%26b#fragment"
            running().use { preview ->
                preview.start(sshd, WebPreviewTarget.Existing.parse(original))
                val ready = preview.ready()
                assertEquals(200 to "q=a%26b", get(ready.browserUrl!!))
                assertFalse("no sensitive URL in diagnostics", ready.toString().contains("a%26b"))
            }
            assertEquals(200 to "q=a%26b", get(original))
        } finally { server.stop(0) }
    }

    @Test fun localhostAndIpv6UrlsReachAnIpv6OnlyServer() = LocalSshd().use { sshd ->
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("::1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("ok".toByteArray()) }
        }
        server.start()
        try {
            for (host in listOf("localhost", "[::1]")) running().use { preview ->
                preview.start(sshd, WebPreviewTarget.Existing.parse("http://$host:${server.address.port}/"))
                assertEquals(200 to "ok", get(preview.ready().browserUrl!!))
            }
        } finally { server.stop(0) }
    }

    @Test fun occupiedLocalPortFailsWithoutDisruptingItsOwner() = LocalSshd().use { sshd ->
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            running(occupied.localPort).use { preview ->
                preview.start(sshd, WebPreviewTarget.Existing.parse("http://localhost:12345"))
                assertEquals(PreviewPhase.FAILED, preview.await { it.phase == PreviewPhase.FAILED }.phase)
                assertFalse(occupied.isClosed)
            }
        }
    }

    @Test fun atomicAllocationAvoidsOccupiedPortsAndMissingHttpNeverBecomesReady() = LocalSshd().use { sshd ->
        val root = File(sshd.home, "site").apply { mkdirs() }
        File(root, "index.html").writeText("ok")
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            running().use { preview ->
                preview.start(sshd, WebPreviewTarget.Static(root.path))
                val ready = preview.ready()
                assertNotEquals(occupied.localPort, ready.remotePort)
                assertNotEquals(occupied.localPort, URL(ready.browserUrl).port)
                assertEquals(200 to "ok", get(ready.browserUrl!!))
            }
            // A listening TCP socket is insufficient: readiness needs an actual HTTP response.
            running().use { preview ->
                preview.start(sshd, WebPreviewTarget.Existing.parse("http://localhost:${occupied.localPort}"))
                preview.await { it.phase == PreviewPhase.FAILED }
                assertFalse(preview.states.any { it.phase == PreviewPhase.READY })
            }
        }
    }

    @Test fun missingDirectoryUntrustedHostAndWrongProfileNeverBecomeReady() = LocalSshd().use { sshd ->
        val alias = File(sshd.home, "alias")
        Files.createSymbolicLink(alias.toPath(), sshd.home.toPath())
        for ((target, profile) in listOf(
            WebPreviewTarget.Static("/does-not-exist") to sshd.profile,
            WebPreviewTarget.Static(alias.path) to sshd.profile,
            WebPreviewTarget.Static("/tmp/..") to sshd.profile,
            WebPreviewTarget.Static(sshd.home.path) to sshd.profile.copy(hostKeySha256 = ""),
            WebPreviewTarget.Static(sshd.home.path) to sshd.profile.copy(hostKeySha256 = "SHA256:wrong", id = "other"),
        )) running().use { preview ->
            preview.start(sshd, target, profile)
            preview.await { it.phase == PreviewPhase.FAILED }
            assertFalse(preview.states.any { it.phase == PreviewPhase.READY })
        }
    }

    @Test fun droppedConnectionReleasesListenerAndFailsTruthfully() = LocalSshd().use { sshd ->
        val root = File(sshd.home, "site").apply { mkdirs() }
        File(root, "index.html").writeText("ok")
        running().use { preview ->
            preview.start(sshd, WebPreviewTarget.Static(root.path))
            val ready = preview.ready()
            sshd.dropConnections()
            preview.await { it.phase == PreviewPhase.FAILED }
            assertTrue(runCatching { get(ready.browserUrl!!) }.isFailure)
        }
    }

    @Test fun staticServerHasBoundedExpiryWithoutRemoteCleanup() {
        val root = Files.createTempDirectory("preview-expiry").toFile()
        val process = ProcessBuilder("sh", "-c", StaticPreviewServer.command(root.path, lifetimeSeconds = 1)).start()
        try {
            val report = com.google.gson.JsonParser.parseString(process.inputStream.bufferedReader().readLine()).asJsonObject
            assertTrue(report.get("port").asInt in 1..65535)
            assertTrue("server expires with stdin still open", process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(process.errorStream.bufferedReader().readText(), 0, process.exitValue())
        } finally { process.destroyForcibly(); root.deleteRecursively() }
    }

    @Test fun cancellationDuringStartupReleasesEveryOwnedResource() = LocalSshd().use { sshd ->
        repeat(3) {
            running().use { preview ->
                preview.start(sshd, WebPreviewTarget.Static(sshd.home.path))
                preview.await { it.phase == PreviewPhase.STARTING }
                preview.session.close()
                preview.await { it.phase == PreviewPhase.STOPPED }
                assertFalse(preview.states.any { it.phase == PreviewPhase.READY })
            }
        }
    }

    @Test fun refusedForwardCleansOwnedServerWithoutReadyUrl() = LocalSshd(options = "AllowTcpForwarding no").use { sshd ->
        val root = File(sshd.home, "site").apply { mkdirs() }
        File(root, "index.html").writeText("ok")
        running().use { preview ->
            preview.start(sshd, WebPreviewTarget.Static(root.path))
            preview.await { it.phase == PreviewPhase.FAILED }
            assertFalse(preview.states.any { it.phase == PreviewPhase.READY })
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            fun serverAlive() = ProcessHandle.allProcesses().use { processes -> processes.anyMatch { process ->
                process.info().arguments().orElse(emptyArray()).contains(root.path)
            } }
            while (serverAlive() && System.nanoTime() < deadline) Thread.sleep(25)
            assertFalse("owned server cleaned after forwarding failure", serverAlive())
        }
    }

    @Test fun cancellationBeforeStartNeverConnects() = LocalSshd().use { sshd ->
        running().use { preview ->
            preview.session.close()
            preview.start(sshd, WebPreviewTarget.Static(sshd.home.path))
            assertEquals(PreviewPhase.STOPPED, preview.await { it.phase == PreviewPhase.STOPPED }.phase)
        }
    }
}
