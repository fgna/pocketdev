package de.fgna.pocketdev.project

/** An Android app that a script of the project builds, for example a Godot game or an embedded Gradle project. Paths are relative to the project. */
data class ScriptApp(
    val buildScript: String,
    /** Empty if there is none next to [buildScript]. */
    val testScript: String = "",
    /** Where the script writes the APK, or empty if that is not known. */
    val exportPath: String = "",
) {
    /** The project with Get APK: its scripts take the place of Gradle in Test and Build. */
    fun configure(project: ProjectConfig): ProjectConfig {
        val template = ActionProfileTemplates.android.actions.associateBy { it.id }
        fun action(id: String, script: String) = template.getValue(id).let { if (script.isEmpty()) it.copy(enabled = false) else it.copy(command = command(script)) }
        return project.copy(
            actionProfileId = ActionProfileTemplates.android.id,
            customActions = project.customActions.filterNot { it.id in setOf("test", "build") } + action("test", testScript) + action("build", buildScript),
            // Get APK finds the usual folder by itself.
            apkPath = project.apkPath.ifBlank { exportPath.takeUnless { "/$it".contains("/build/outputs/apk/") || runCatching { ApkArtifactPath.validateOptional(it) }.isFailure }.orEmpty() },
        )
    }

    // The script may lack the permission to be started directly.
    private fun command(script: String) = "bash " + if (script.matches(Regex("[A-Za-z0-9._][A-Za-z0-9._/-]*"))) script else ProjectCommandBuilder.shellQuote("./$script")

    companion object {
        /** Not for a project with a Build command or a profile that was chosen on purpose. */
        fun fits(project: ProjectConfig): Boolean =
            project.actionProfileId in setOf(ActionProfileTemplates.generic.id, ActionProfileTemplates.android.id) &&
                ProjectCommandBuilder.configuredActions(project).none { it.id == "build" && !GradleWrapper.isDefaultAction("build", it.command.trim()) }
    }
}
