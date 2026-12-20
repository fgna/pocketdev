package de.fgna.pocketdev

import de.fgna.pocketdev.project.ActionDefinition
import de.fgna.pocketdev.project.ActionProfile
import de.fgna.pocketdev.project.ActionProfileResolver
import de.fgna.pocketdev.project.ActionProfileTemplates
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.project.RepositoryProvider

data class ProjectEditorState(
    val name: String = "",
    val remotePath: String = "",
    val testCommand: String = "(cd android && ./gradlew test)",
    val buildCommand: String = "(cd android && ./gradlew assembleDebug)",
    val githubRepository: String = "",
    val apkPath: String = "",
    val actionProfileId: String = "android-gradle",
    val actions: List<ActionDefinition> = ActionProfileTemplates.android.actions,
    val error: String? = null,
    val repositoryProvider: RepositoryProvider = RepositoryProvider.GITHUB,
    val forgejoInstance: String = "",
) {
    /** The dialog and save path must validate the same normalized configuration. */
    internal fun toProject(
        id: String = "",
        profiles: List<ActionProfile> = ActionProfileTemplates.all,
        commandFavorites: List<String> = emptyList(),
    ): ProjectConfig {
        actions.forEach(ActionProfileResolver::validate)
        require(actions.map { it.id }.distinct().size == actions.size) { "Duplicate action IDs" }
        val android = actionProfileId == ActionProfileTemplates.android.id
        val base = ProjectConfig(
            id = id, name = name.trim(), remotePath = remotePath.trim(),
            testCommand = if (android) actions.firstOrNull { it.id == "test" }?.command ?: testCommand else testCommand,
            buildCommand = if (android) actions.firstOrNull { it.id == "build" }?.command ?: buildCommand else buildCommand,
            githubRepository = githubRepository.trim(), apkPath = apkPath.trim(),
            actionProfileId = actionProfileId, commandFavorites = commandFavorites,
            repositoryProvider = repositoryProvider, forgejoInstance = forgejoInstance,
        )
        return ProjectCommandBuilder.withEditedActions(base, actions, profiles)
            .also { ProjectCommandBuilder.validate(it, profiles) }
    }

    internal fun validationError(profiles: List<ActionProfile>): String? =
        runCatching { toProject(profiles = profiles) }.exceptionOrNull()?.let {
            it.message ?: "Check the project settings."
        }
}
