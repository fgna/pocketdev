package de.fgna.pocketdev

import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.GitHubKeyScripts
import de.fgna.pocketdev.ssh.GitHubStep
import de.fgna.pocketdev.ssh.OutputStreamKind
import de.fgna.pocketdev.ssh.SshProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GitHubAccess(val step: GitHubStep = GitHubStep.UNKNOWN, val account: String? = null, val publicKey: String? = null, val problem: String? = null)

/** Checks and sets up the access of each server to GitHub. [run] returns null if no sign-in data is stored for the server. */
class GitHubKeys(
    private val scope: CoroutineScope,
    private val run: (SshProfile, command: String, stdin: String?) -> Flow<CommandEvent>?,
    private val onChecked: (serverId: String) -> Unit,
) {
    private val _state = MutableStateFlow<Map<String, GitHubAccess>>(emptyMap())
    val state: StateFlow<Map<String, GitHubAccess>> = _state.asStateFlow()

    fun check(server: SshProfile) = start(server, null, null)

    /** Creates a key only if the server has none. */
    fun create(server: SshProfile, passphrase: String) = start(server, "${GitHubKeyScripts.trustGitHub}\n${GitHubKeyScripts.create}", passphrase + "\n")

    fun trustGitHub(server: SshProfile) = start(server, GitHubKeyScripts.trustGitHub, null)

    private fun start(server: SshProfile, change: String?, stdin: String?) {
        if (_state.value[server.id]?.step == GitHubStep.CHECKING) return
        show(server, GitHubAccess(GitHubStep.CHECKING))
        scope.launch {
            val problem = change?.let { execute(server, it, stdin).problem }
            show(server, if (problem != null) GitHubAccess(GitHubStep.FAILED, problem = problem) else {
                val result = execute(server, GitHubKeyScripts.check, null)
                if (result.lost != null) GitHubAccess(GitHubStep.FAILED, problem = result.lost)
                else GitHubKeyScripts.parse(result.output).let { GitHubAccess(it.step, it.account, it.publicKey, it.problem) }
            })
            onChecked(server.id)
        }
    }

    private class Result(val output: String, errors: String, exitCode: Int?, val lost: String?) {
        val problem = lost ?: if (exitCode == 0) null else errors.lines().lastOrNull { it.isNotBlank() } ?: "The server could not do this (exit $exitCode)."
    }

    private suspend fun execute(server: SshProfile, command: String, stdin: String?): Result {
        var output = ""
        var errors = ""
        var exitCode: Int? = null
        var lost: String? = null
        val events = run(server, command, stdin) ?: return Result("", "", null, "No sign-in data for this server")
        events.collect { event ->
            when (event) {
                is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) output += event.text else errors += event.text
                is CommandEvent.Completed -> exitCode = event.exitCode
                is CommandEvent.ConnectionFailed -> lost = event.message
                is CommandEvent.HostKeyTrustRequired -> lost = "Check this server under Servers and confirm its host key first."
                else -> Unit
            }
        }
        return Result(output, errors, exitCode, lost)
    }

    private fun show(server: SshProfile, access: GitHubAccess) = _state.update { it + (server.id to access) }
}
