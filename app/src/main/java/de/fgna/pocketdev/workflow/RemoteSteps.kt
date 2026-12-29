package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.CommandOutputUpdate
import de.fgna.pocketdev.ssh.CommandUiState
import de.fgna.pocketdev.ssh.DetachedCommand
import de.fgna.pocketdev.ssh.GitSshAgent
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import de.fgna.pocketdev.ssh.commandOutputUpdates
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

/** The steps of one workflow on one server. Stop reaches all of them through [commandId], also between connections. */
internal class RemoteSteps(
    private val executor: SshjCommandExecutor,
    private val profile: SshProfile,
    private val secret: String,
    private val commandId: String,
    private val observe: (Flow<CommandEvent>) -> Flow<CommandEvent> = { it },
) {
    private var reached = false

    /** Runs a short script that can be repeated without harm, so a short interruption does not end the workflow. */
    suspend fun probe(script: String): RemoteResult {
        val stop = SshjCommandExecutor.holdDetached(commandId)
        try {
            for (delayMs in RETRY_DELAYS_MS) {
                val result = probeOnce(script)
                if (result.exitCode != null) reached = true
                if (result.exitCode != null || !reached) return result
                withTimeoutOrNull(delayMs) { stop.await() }
                if (stop.isCompleted) return RemoteResult(130, "", "")
            }
            return probeOnce(script)
        } finally {
            SshjCommandExecutor.releaseDetached(commandId, stop)
        }
    }

    private suspend fun probeOnce(script: String): RemoteResult {
        val output = StringBuilder()
        val errors = StringBuilder()
        var exitCode: Int? = null
        observe(executor.execute(profile, secret, GitSshAgent.wrap(script), commandId = commandId, interactiveSudo = false)).collect { event ->
            when (event) {
                is CommandEvent.Output -> (if (event.stream == OutputStreamKind.STDOUT) output else errors).append(event.text)
                is CommandEvent.Completed -> exitCode = event.exitCode
                is CommandEvent.ConnectionFailed -> errors.clear().append(event.message)
                else -> Unit
            }
        }
        return RemoteResult(exitCode, output.toString(), errors.toString())
    }

    /** Runs a long command that survives a lost connection. */
    suspend fun execute(script: String, initial: CommandUiState, job: ApkCheckpoint? = null, resume: Boolean = false, onAnswered: (Int) -> Unit = {}, onUpdate: (CommandOutputUpdate) -> Unit): RemoteResult {
        var last = initial
        DetachedCommand(commandId, jobId = job?.jobId ?: java.util.UUID.randomUUID().toString(), resumeOnly = resume,
            answered = job?.answeredPrompts ?: 0, onAnswered = onAnswered) { remoteScript, id ->
            observe(executor.execute(profile.copy(loginShell = false), secret, remoteScript, commandId = id, interactiveSudo = id != null))
        }.execute(GitSshAgent.wrap(script), profile.loginShell, profile.fish).commandOutputUpdates(initial, job?.jobId ?: commandId).collect { update ->
            last = update.command
            onUpdate(update)
        }
        return RemoteResult(last.exitCode.takeIf { last.connectionError == null }, last.combinedOutput, last.connectionError.orEmpty())
    }

    private companion object {
        val RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 10_000L)
    }
}
