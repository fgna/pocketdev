package de.fgna.pocketdev.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import de.fgna.pocketdev.checks.CheckRun
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.SshProfile
import org.json.JSONObject

/** Keeps the latest check run of each branch. It stays on the phone and is not part of any backup. */
class CheckRunStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-checks", Context.MODE_PRIVATE)

    /** Newest first. */
    fun load(profile: SshProfile, project: ProjectConfig): List<CheckRun> = runCatching {
        val saved = JSONObject(prefs.getString(project.id, null) ?: return emptyList())
        if (saved.getString("place") != place(profile, project)) return emptyList()
        gson.fromJson<List<CheckRun>>(saved.getString("runs"), type)
    }.getOrDefault(emptyList())

    fun save(profile: SshProfile, project: ProjectConfig, run: CheckRun) {
        // A branch name can be used again. What was merged from it stays on record.
        val runs = (listOf(run) + load(profile, project).filterNot { it.revision == run.revision || it.merged == null && it.revision.branch == run.revision.branch }).take(MAXIMUM_RUNS)
        prefs.edit().putString(project.id, JSONObject().put("place", place(profile, project)).put("runs", gson.toJson(runs, type)).toString()).apply()
    }

    fun delete(projectId: String) = prefs.edit().remove(projectId).apply()

    private fun place(profile: SshProfile, project: ProjectConfig) =
        listOf(profile.username, profile.host, profile.port, profile.hostKeySha256, project.remotePath, project.githubRepository).joinToString("\n")

    private companion object {
        const val MAXIMUM_RUNS = 20
        val gson = Gson()
        val type = object : TypeToken<List<CheckRun>>() {}.type
    }
}
