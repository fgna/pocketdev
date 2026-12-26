package de.fgna.pocketdev.nightshift

import android.content.Context
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Runs scripts on the server of Nightshift, with its pinned host key. */
internal class NightshiftConnection(context: Context) {
    private val servers = SshProfileRepository(context)
    private val executor = SshjCommandExecutor()

    /** Null means the first server. */
    suspend fun run(serverId: String?, script: String, input: String? = null): String {
        val (profile, secret) = withContext(Dispatchers.IO) {
            val stored = servers.load().servers
            val profile = checkNotNull(stored.firstOrNull { it.id == serverId } ?: stored.firstOrNull()) { "Add a server first." }
            check(profile.hostKeySha256.isNotBlank()) { "Check the server under More → Servers first." }
            profile to checkNotNull(servers.loadSecret(profile.id)?.ifBlank { null }) { "No sign-in data for ${profile.label}." }
        }
        val output = StringBuilder()
        val errors = StringBuilder()
        var exitCode: Int? = null
        // Without a command ID: following a run must not look like a running command of the user.
        executor.execute(profile, secret, script, stdinText = input, interactiveSudo = false).collect { event ->
            when (event) {
                is CommandEvent.Output -> (if (event.stream == OutputStreamKind.STDOUT) output else errors).append(event.text)
                is CommandEvent.Completed -> exitCode = event.exitCode
                is CommandEvent.ConnectionFailed -> errors.clear().append(event.message)
                is CommandEvent.HostKeyTrustRequired -> errors.clear().append("The server shows a new fingerprint. Check it under More → Servers.")
                else -> Unit
            }
        }
        check(exitCode == 0) { errors.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "The server did not answer completely." }
        return output.toString()
    }

    suspend fun board(serverId: String?, fresh: Boolean): NightshiftBoard {
        val output = run(serverId, NightshiftScripts.load(fresh))
        return NightshiftBoard.parse(NightshiftScripts.parse(output), NightshiftScripts.log(output))
    }
}
