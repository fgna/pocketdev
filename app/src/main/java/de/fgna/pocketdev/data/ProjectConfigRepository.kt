package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.ProjectConfig
import java.util.UUID

data class ProjectCollection(
    val projects: List<ProjectConfig>,
    val activeProjectId: String?,
) {
    val activeProject: ProjectConfig?
        get() = projects.firstOrNull { it.id == activeProjectId } ?: projects.firstOrNull()
}

class ProjectConfigRepository(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-projects", Context.MODE_PRIVATE)
    private val legacyPrefs = context.getSharedPreferences("pocketdev-project", Context.MODE_PRIVATE)

    fun load(): ProjectCollection {
        // A migration that storage refused is shown from memory and tried again on the next load.
        migrateLegacyIfNeeded()?.let { return it }
        val projects = ProjectConfigCodec.decode(prefs.getString(KEY_PROJECTS, "").orEmpty())
        val requestedActiveId = prefs.getString(KEY_ACTIVE_PROJECT_ID, null)
        val activeId = requestedActiveId
            ?.takeIf { id -> projects.any { it.id == id } }
            ?: projects.firstOrNull()?.id
        if (activeId != requestedActiveId) {
            prefs.edit().putString(KEY_ACTIVE_PROJECT_ID, activeId).apply()
        }
        return ProjectCollection(projects = projects, activeProjectId = activeId)
    }

    fun upsert(project: ProjectConfig, makeActive: Boolean = true): ProjectCollection {
        val current = load()
        val storedProject = project.copy(id = project.id.ifBlank { UUID.randomUUID().toString() })
        val projects = current.projects.toMutableList()
        val index = projects.indexOfFirst { it.id == storedProject.id }
        if (index >= 0) projects[index] = storedProject else projects += storedProject
        val activeId = if (makeActive) storedProject.id else current.activeProjectId
        saveCollection(projects, activeId)
        return ProjectCollection(projects, activeId)
    }

    fun setActive(projectId: String): ProjectCollection {
        val current = load()
        require(current.projects.any { it.id == projectId }) { "Unknown project." }
        prefs.edit().putString(KEY_ACTIVE_PROJECT_ID, projectId).apply()
        return current.copy(activeProjectId = projectId)
    }

    /** The last opened project first. Before anything was remembered, only the last used one is known. */
    fun recent(): List<String> = prefs.getString(KEY_RECENT, null)?.lines() ?: listOfNotNull(prefs.getString(KEY_ACTIVE_PROJECT_ID, null))

    fun remember(projectId: String): List<String> = (listOf(projectId) + recent()).distinct().take(MAX_RECENT)
        .also { prefs.edit().putString(KEY_RECENT, it.joinToString("\n")).apply() }

    fun delete(projectId: String): ProjectCollection {
        val current = load()
        val projects = current.projects.filterNot { it.id == projectId }
        val activeId = when {
            current.activeProjectId != projectId && projects.any { it.id == current.activeProjectId } -> current.activeProjectId
            else -> projects.firstOrNull()?.id
        }
        saveCollection(projects, activeId)
        return ProjectCollection(projects, activeId)
    }

    private fun saveCollection(projects: List<ProjectConfig>, activeId: String?) {
        // SharedPreferences applies a commit to its in-memory map before writing it out, even when the write
        // then fails. Put the last confirmed values back so later loads never build on a rejected change.
        val previousProjects = prefs.getString(KEY_PROJECTS, null)
        val previousActiveId = prefs.getString(KEY_ACTIVE_PROJECT_ID, null)
        val previousMigrated = prefs.getBoolean(KEY_MIGRATED, false)
        val saved = runCatching {
            prefs.edit()
                .putString(KEY_PROJECTS, ProjectConfigCodec.encode(projects))
                .putString(KEY_ACTIVE_PROJECT_ID, activeId)
                .putBoolean(KEY_MIGRATED, true)
                .commit()
        }.getOrDefault(false)
        if (saved) return
        runCatching {
            prefs.edit()
                .putString(KEY_PROJECTS, previousProjects)
                .putString(KEY_ACTIVE_PROJECT_ID, previousActiveId)
                .putBoolean(KEY_MIGRATED, previousMigrated)
                .commit()
        }
        error("Could not save project. Check device storage and try again.")
    }

    /** Null once the projects are stored; the unsaved collection while storage refuses the migration. */
    private fun migrateLegacyIfNeeded(): ProjectCollection? {
        if (prefs.getBoolean(KEY_MIGRATED, false)) return null
        val name = legacyPrefs.getString("name", null)
        val remotePath = legacyPrefs.getString("remotePath", null)
        val legacy = if (name != null && remotePath != null) {
            ProjectConfig(
                name = name,
                remotePath = remotePath,
                testCommand = legacyPrefs.getString("testCommand", "").orEmpty(),
                buildCommand = legacyPrefs.getString("buildCommand", "").orEmpty(),
                githubRepository = legacyPrefs.getString("githubRepository", "").orEmpty(),
                // Derived from the legacy project, so a migration that storage refused and retries later
                // keeps the id the app already shows and works with.
                id = UUID.nameUUIDFromBytes("pocketdev-legacy\u0000$name\u0000$remotePath".toByteArray()).toString(),
            )
        } else {
            null
        }
        val projects = legacy?.let(::listOf).orEmpty()
        return runCatching { saveCollection(projects, legacy?.id); null }
            .getOrElse { ProjectCollection(projects, legacy?.id) }
    }

    private companion object {
        const val KEY_PROJECTS = "projects.v1"
        const val KEY_ACTIVE_PROJECT_ID = "activeProjectId"
        const val KEY_RECENT = "recentProjectIds"
        const val MAX_RECENT = 10
        const val KEY_MIGRATED = "legacyMigrated"
    }
}
