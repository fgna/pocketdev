package de.fgna.pocketdev.workflow

import android.content.Context
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.RepositoryEndpoint
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ssh.SshjCommandExecutor

/** A project with everything needed to reach it. */
internal class ProjectTarget(val project: ProjectConfig, val profile: SshProfile, val secret: String) {
    /** For gh, or null if the project is not on GitHub. */
    val gitHubRepository = project.githubRepository.takeIf { project.provider == GitProvider.GitHub && RepositoryEndpoint.validName(it) }
}

internal class ProjectConnection(context: Context, private val executor: SshjCommandExecutor) {
    private val servers = SshProfileRepository(context)
    private val projects = ProjectConfigRepository(context)

    /** Reads the sign-in data; call from a background thread. */
    fun target(projectId: String): ProjectTarget {
        val project = requireNotNull(projects.load().projects.firstOrNull { it.id == projectId }) { "The project no longer exists." }
        val profile = requireNotNull(servers.find(project.serverId)) { "The project has no server." }
        require(profile.hostKeySha256.isNotBlank()) { "Check the server under Servers first." }
        return ProjectTarget(project, profile, requireNotNull(servers.loadSecret(profile.id)?.ifBlank { null }) { "No sign-in data for this server." })
    }

    /** Runs a script that can be repeated without harm and returns its output, or throws with its last message. */
    suspend fun read(target: ProjectTarget, script: String, commandId: String): String {
        val result = RemoteSteps(executor, target.profile, target.secret, commandId).probe(script)
        check(result.exitCode == 0) { result.errors.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "The server did not answer completely." }
        return result.output
    }
}
