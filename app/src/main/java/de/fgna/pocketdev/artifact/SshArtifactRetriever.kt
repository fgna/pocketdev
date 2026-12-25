package de.fgna.pocketdev.artifact

import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.RemoteShellCommand
import de.fgna.pocketdev.ssh.SshConnectionFactory
import de.fgna.pocketdev.ssh.SshFailureKind
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.sshFailureKind
import de.fgna.pocketdev.transfer.TransferActivityRegistry
import de.fgna.pocketdev.workflow.ApkWorkflowScripts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

interface ArtifactRetriever {
    suspend fun downloadLatestApk(
        profile: SshProfile,
        secret: String,
        project: ProjectConfig,
        destinationDir: File,
        /** Refuse any other APK, for example one that was replaced after the build. */
        expectedSha256: String? = null,
    ): DownloadedArtifact
}

data class DownloadedArtifact(
    val remotePath: String,
    val localFile: File,
    val sizeBytes: Long,
    val sha256: String,
    /** The path inside the project. */
    val path: String = "",
)

class SshArtifactRetriever : ArtifactRetriever {
    override suspend fun downloadLatestApk(
        profile: SshProfile,
        secret: String,
        project: ProjectConfig,
        destinationDir: File,
        expectedSha256: String?,
    ): DownloadedArtifact = withContext(Dispatchers.IO) {
        require(profile.hostKeySha256.isNotBlank()) { "Trust the SSH server before downloading artifacts." }
        val transferId = TransferActivityRegistry.begin()
        try {
            var lastFailure: Exception? = null
            repeat(MAX_DOWNLOAD_ATTEMPTS) { attempt ->
                try {
                    return@withContext downloadLatestApkOnce(profile, secret, project, destinationDir, expectedSha256)
                } catch (error: Exception) {
                    // An ambiguous/unsafe artifact selection is a configuration
                    // decision, not an SSH transient; retrying cannot fix it.
                    if (error is IllegalArgumentException) throw error
                    // Repeating rejected credentials can lock the account or ban the phone's address.
                    if (sshFailureKind(error) != SshFailureKind.UNREACHABLE) throw error
                    lastFailure = error
                    cleanupDestination(destinationDir)
                    if (attempt < MAX_DOWNLOAD_ATTEMPTS - 1) {
                        Thread.sleep(RETRY_DELAY_MS * (attempt + 1))
                    }
                }
            }

            val cause = lastFailure
            error(
                "APK download failed after $MAX_DOWNLOAD_ATTEMPTS attempts: " +
                    (cause?.message ?: cause?.javaClass?.simpleName ?: "unknown error"),
            )
        } finally {
            TransferActivityRegistry.end(transferId)
        }
    }

    private fun downloadLatestApkOnce(
        profile: SshProfile,
        secret: String,
        project: ProjectConfig,
        destinationDir: File,
        expectedSha256: String?,
    ): DownloadedArtifact = SshConnectionFactory.withClient(profile, secret) { ssh ->
        val (path, remotePath) = discoverLatestApk(ssh, project)
        val remoteSha256 = remoteSha256(ssh, remotePath)
        require(expectedSha256 == null || remoteSha256.equals(expectedSha256, ignoreCase = true)) {
            "The APK on the server changed after the build. Tap Get APK again."
        }

        cleanupDestination(destinationDir)
        destinationDir.mkdirs()

        // Use a fresh local filename for every retrieval. Android's package installer may
        // reuse/carry cached state for an identical file name even after the
        // cache file has been replaced, which can result in installing an older APK.
        val remoteName = remotePath.substringAfterLast('/').ifBlank { "pocketdev-build.apk" }
        val baseName = remoteName.removeSuffix(".apk")
        val uniqueName = "$baseName-${System.currentTimeMillis()}.apk"
        val localFile = File(destinationDir, uniqueName)

        ssh.newSFTPClient().use { sftp ->
            sftp.get(remotePath, localFile.absolutePath)
        }
        require(localFile.isFile && localFile.length() > 0L) { "APK download completed without a readable local file." }

        val localSha256 = localSha256(localFile)
        require(localSha256.equals(remoteSha256, ignoreCase = true)) {
            "APK integrity check failed: server and downloaded SHA-256 differ."
        }
        File(localFile.absolutePath + VERIFIED_SUFFIX).writeText(localSha256)
        ArtifactDownloadHistory.recordSuccessfulDownload(destinationDir, localFile, localSha256)

        DownloadedArtifact(
            remotePath = remotePath,
            localFile = localFile,
            sizeBytes = localFile.length(),
            sha256 = localSha256,
            path = path,
        )
    }

    private fun cleanupDestination(destinationDir: File) {
        destinationDir.mkdirs()
        destinationDir.listFiles()?.forEach { old ->
            if (old.isFile && !ArtifactDownloadHistory.shouldPreserveDuringCleanup(old)) old.delete()
        }
    }

    private fun discoverLatestApk(ssh: SSHClient, project: ProjectConfig): Pair<String, String> {
        ApkArtifactPath.validateOptional(project.apkPath)
        val root = ProjectCommandBuilder.shellQuote(project.remotePath)
        // The caller only downloads a relative path. The host resolves the
        // actual path and rejects symlinks escaping the configured project.
        val configured = project.apkPath
        val command = if (configured.isNotBlank()) {
            "cd $root && printf '%s\\n' " + ProjectCommandBuilder.shellQuote(configured)
        } else {
            "cd $root || exit\n${ApkWorkflowScripts.findApks}\npocketdev_apks"
        }
        val candidates = ssh.startSession().use { session ->
            val remote = session.exec(RemoteShellCommand.posix(command))
            val stdout = remote.inputStream.bufferedReader().readText()
            val stderr = remote.errorStream.bufferedReader().readText().trim()
            remote.join()
            require(remote.exitStatus == 0) { stderr.ifBlank { "APK discovery failed." } }
            stdout.lineSequence().filter { it.isNotBlank() }.toList()
        }
        val chosen = ApkArtifactPath.select(configured, candidates)
        // realpath resolves symlinked parents as well. Check confinement on
        // the host and return the true, readable, nonempty regular file.
        val relative = ProjectCommandBuilder.shellQuote(chosen)
        val verify = """
            cd $root && base=$(pwd -P) && file=$(realpath -e -- $relative) &&
            case "${'$'}file" in "${'$'}base"/*) ;; *) exit 42 ;; esac &&
            test -f "${'$'}file" && test -s "${'$'}file" && test ! -L $relative &&
            printf '%s\n' "${'$'}file"
        """.trimIndent().replace("\n", " ")
        val remotePath = ssh.startSession().use { session ->
            val remote = session.exec(RemoteShellCommand.posix(verify))
            val output = remote.inputStream.bufferedReader().readText().trim()
            val errors = remote.errorStream.bufferedReader().readText().trim()
            remote.join()
            require(remote.exitStatus == 0 && output.startsWith("/")) {
                errors.ifBlank { "APK is missing, empty, a symlink, or outside the configured project." }
            }
            output
        }
        // Return the verified absolute path. downloadLatestApkOnce must not
        // concatenate it with the project root a second time.
        return chosen to remotePath
    }

    private fun remoteSha256(ssh: SSHClient, remotePath: String): String {
        val quotedPath = ProjectCommandBuilder.shellQuote(remotePath)
        ssh.startSession().use { session ->
            val remote = session.exec(RemoteShellCommand.posix("sha256sum -- $quotedPath | cut -d' ' -f1"))
            val stdout = remote.inputStream.bufferedReader().readText().trim()
            val stderr = remote.errorStream.bufferedReader().readText().trim()
            remote.join()
            val exit = remote.exitStatus ?: -1
            require(exit == 0 && SHA256.matches(stdout)) {
                stderr.ifBlank { "Could not calculate SHA-256 for the server APK." }
            }
            return stdout.lowercase()
        }
    }

    companion object {
        const val VERIFIED_SUFFIX = ".sha256-verified"
        private const val MAX_DOWNLOAD_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 750L
        private val SHA256 = Regex("^[0-9a-fA-F]{64}$")

        fun localSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count <= 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}
