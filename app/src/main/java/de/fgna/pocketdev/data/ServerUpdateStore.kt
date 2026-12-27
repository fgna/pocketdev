package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.SshProfile
import org.json.JSONObject

/** Remembers which commit the last successful Update server of a project has put into service. */
class ServerUpdateStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-server-updates", Context.MODE_PRIVATE)

    fun load(profile: SshProfile, project: ProjectConfig): String? = runCatching {
        JSONObject(prefs.getString(project.id, null) ?: return null).takeIf { it.getString("place") == ApkEvidenceStore.place(profile, project) }?.getString("commit")
    }.getOrNull()

    fun save(profile: SshProfile, project: ProjectConfig, commit: String) =
        prefs.edit().putString(project.id, JSONObject().put("place", ApkEvidenceStore.place(profile, project)).put("commit", commit).toString()).apply()

    fun delete(projectId: String) = prefs.edit().remove(projectId).apply()
}
