package de.fgna.pocketdev.project

import de.fgna.pocketdev.ssh.DEFAULT_SERVER_ID

data class ProjectConfig(
    val name: String,
    val remotePath: String,
    val testCommand: String,
    val buildCommand: String,
    val githubRepository: String = "",
    val id: String = "",
    val actionProfileId: String = ActionProfileTemplates.android.id,
    val customActions: List<ActionDefinition> = emptyList(),
    val actionOrder: List<String> = emptyList(),
    val commandFavorites: List<String> = emptyList(),
    val apkPath: String = "",
    val provider: GitProvider = GitProvider.GitHub,
    /** The SSH server that holds [remotePath]. */
    val serverId: String = DEFAULT_SERVER_ID,
    val webPage: String = "",
    /** Updates the part of the project that runs on the server. */
    val serverUpdate: String = "",
    /** Relative to [remotePath]. If set, only changes in there make the APK outdated. */
    val appFolder: String = "",
) {
    fun withCommandFavorite(command: String, saved: Boolean): ProjectConfig {
        if (command.isBlank()) return this
        val remaining = commandFavorites.filterNot { it == command }
        return copy(commandFavorites = if (saved) (commandFavorites + command).distinct() else remaining)
    }
}

enum class ProjectAction {
    GIT_STATUS,
    TEST,
    BUILD,
}

object ProjectCommandBuilder {
    fun actionProfile(project: ProjectConfig, profiles: List<ActionProfile> = ActionProfileTemplates.all): ActionProfile =
        profiles.firstOrNull { it.id == project.actionProfileId }
            ?: throw IllegalArgumentException("Unknown action profile: ${project.actionProfileId}")

    fun configuredActions(project: ProjectConfig, profiles: List<ActionProfile> = ActionProfileTemplates.all): List<ActionDefinition> {
        val profile = actionProfile(project, profiles)
        val compatible = if (profile.id == ActionProfileTemplates.android.id) profile.copy(
            actions = profile.actions.map { action ->
                val legacy = when (action.id) {
                    "test" -> project.testCommand
                    "build" -> project.buildCommand
                    else -> action.command
                }
                action.copy(command = legacy.ifBlank { action.command }, enabled = action.enabled && legacy.isNotBlank())
            },
        ) else profile
        return ActionProfileResolver.resolve(compatible, project.customActions, project.actionOrder)
    }

    fun availableActions(project: ProjectConfig, profiles: List<ActionProfile> = ActionProfileTemplates.all): List<ActionDefinition> =
        configuredActions(project, profiles).filter { it.enabled }

    fun withEditedActions(project: ProjectConfig, actions: List<ActionDefinition>, profiles: List<ActionProfile> = ActionProfileTemplates.all): ProjectConfig {
        actions.forEach(ActionProfileResolver::validate)
        require(actions.map { it.id }.distinct().size == actions.size) { "Duplicate action IDs" }
        val inherited = configuredActions(project.copy(customActions = emptyList(), actionOrder = emptyList()), profiles)
        val byId = inherited.associateBy { it.id }
        val order = actions.map { it.id }
        return project.copy(
            customActions = actions.filter { it != byId[it.id] },
            actionOrder = if (order == inherited.map { it.id }) emptyList() else order,
        )
    }

    fun command(project: ProjectConfig, actionId: String, profiles: List<ActionProfile> = ActionProfileTemplates.all): String {
        val action = availableActions(project, profiles).firstOrNull { it.id == actionId }
            ?: throw IllegalArgumentException("Unknown project action: $actionId")
        ActionProfileResolver.validate(action)
        return action.command.trim()
    }

    fun validate(project: ProjectConfig, profiles: List<ActionProfile> = ActionProfileTemplates.all) {
        require(project.name.isNotBlank()) { "Project name is required" }
        require(project.remotePath.startsWith("/") && project.remotePath != "/" && '\u0000' !in project.remotePath) {
            "Use an absolute project directory other than /"
        }
        require(project.githubRepository.isBlank() || RepositoryEndpoint.validName(project.githubRepository)) {
            "Git repository must use owner/name format"
        }
        ApkArtifactPath.validateOptional(project.apkPath)
        ProjectWebPage.validateOptional(project.webPage)
        configuredActions(project, profiles)
    }

    const val CWD_MARKER_PREFIX = "__POCKETDEV_CWD__"

    fun command(project: ProjectConfig, action: ProjectAction): String {
        val actionCommand = when (action) {
            ProjectAction.GIT_STATUS -> "git status --short --branch"
            ProjectAction.TEST -> project.testCommand.trim()
            ProjectAction.BUILD -> project.buildCommand.trim()
        }
        require(actionCommand.isNotBlank()) { "Project action command is blank." }
        return actionCommand
    }

    fun inProject(project: ProjectConfig, command: String): String =
        inDirectory(project.remotePath, command)

    fun inDirectory(directory: String, command: String): String {
        val path = directory.trim()
        require(path.startsWith("/")) { "Working directory must be absolute." }
        val trimmedCommand = command.trim()
        require(trimmedCommand.isNotBlank()) { "Project command is blank." }
        return "cd ${shellQuote(path)} && $trimmedCommand"
    }

    // A server-only session starts in the SSH user's home until it reports a cwd.
    fun trackedInDirectory(directory: String?, command: String, token: String, inFish: ((command: String, marker: String) -> String)? = null): String {
        val path = directory?.trim()
        require(path == null || path.startsWith("/")) { "Working directory must be absolute." }
        val changeDirectory = if (path == null) "cd" else "cd ${shellQuote(path)}"
        val trimmedCommand = command.trim()
        require(trimmedCommand.isNotBlank()) { "Project command is blank." }
        require(token.matches(Regex("^[A-Za-z0-9._-]+$"))) { "Working-directory token is invalid." }
        val marker = "$CWD_MARKER_PREFIX$token:"
        if (inFish != null) return "$changeDirectory && {\n${inFish(trimmedCommand, marker)}\n}"
        // Assembled line by line: trimIndent would also strip indentation from the user's own lines.
        return listOf(
            "$changeDirectory && {",
            "trap 'rc=\$?; printf \"\\n$marker%s\\n\" \"\$PWD\"; exit \"\$rc\"' EXIT",
            trimmedCommand,
            "}",
        ).joinToString("\n")
    }

    fun extractWorkingDirectory(stdout: String, token: String): String? {
        val marker = "$CWD_MARKER_PREFIX$token:"
        return stdout.lineSequence()
            .lastOrNull { it.startsWith(marker) }
            ?.removePrefix(marker)
            ?.trim()
            ?.takeIf { it.startsWith("/") }
    }

    fun stripWorkingDirectoryMarker(stdout: String, token: String): String {
        val marker = Regex("(?m)^${Regex.escape("$CWD_MARKER_PREFIX$token:")}.*(?:\\r?\\n|$)")
        return stdout.replace(marker, "").trimEnd('\r', '\n')
    }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}

/** Every GitHub repository of these projects once, by name. */
internal fun List<ProjectConfig>.gitHubRepositories(): List<String> =
    filter { it.provider == GitProvider.GitHub && RepositoryEndpoint.validName(it.githubRepository) }.map { it.githubRepository }
        .distinctBy { it.lowercase() }.sortedBy { it.substringAfter('/').lowercase() }
