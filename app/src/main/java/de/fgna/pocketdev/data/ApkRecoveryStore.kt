package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.workflow.ApkCheckpoint
import de.fgna.pocketdev.workflow.ApkStage
import de.fgna.pocketdev.workflow.apkIdentity
import org.json.JSONObject

/** An interrupted job remains visible even when its local metadata cannot be read. */
data class ApkRecovery(
    val place: String = "",
    val configuration: String = "",
    val checkpoint: ApkCheckpoint? = null,
    val problem: String? = null,
) {
    val message: String get() = problem ?: "Interrupted Get APK · ${checkpoint?.stage?.label ?: "Stage unknown"}"
    val action: String get() = if (problem == null) "Reconnect Get APK" else "Dismiss recovery"
}

class ApkRecoveryStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-apk-recovery", Context.MODE_PRIVATE)

    fun load(): Map<String, ApkRecovery> = prefs.all.keys.associateWith { id ->
        runCatching {
            val json = JSONObject(prefs.getString(id, null)!!)
            require(json.getInt("version") == 1)
            val apks = json.getJSONObject("apks")
            val written = json.optJSONObject("written") ?: JSONObject()
            ApkRecovery(json.getString("place"), json.getString("configuration"), ApkCheckpoint(
                json.getString("job"), ApkStage.valueOf(json.getString("stage")), json.getString("test"), json.getString("command"),
                json.optString("sources").ifEmpty { null }, json.optString("surroundings").ifEmpty { null }, json.getBoolean("known"),
                apks.keys().asSequence().associateWith(apks::getString), json.getInt("answered"),
                written.keys().asSequence().associateWith(written::getString),
            ))
        }.getOrElse { ApkRecovery(problem = "Get APK recovery metadata is unavailable. The server command may still be running.") }
    }

    /** Commit before connecting: a killed process must never leave a launched job without its identity. */
    fun save(projectId: String, recovery: ApkRecovery?) {
        val editor = prefs.edit()
        if (recovery == null) editor.remove(projectId) else {
            val job = requireNotNull(recovery.checkpoint)
            val json = JSONObject().put("version", 1).put("place", recovery.place).put("configuration", recovery.configuration)
                .put("job", job.jobId).put("stage", job.stage.name).put("test", job.test).put("command", job.commandHash)
                .putOpt("sources", job.sources).putOpt("surroundings", job.surroundings).put("known", job.inputsKnown)
                .put("apks", JSONObject(job.beforeApks)).put("written", JSONObject(job.beforeWritten)).put("answered", job.answeredPrompts)
            editor.putString(projectId, json.toString())
        }
        check(editor.commit()) { "Could not save Get APK recovery metadata" }
    }

    companion object {
        fun place(profile: SshProfile, project: ProjectConfig) = apkIdentity(profile.id, project.id, ApkEvidenceStore.place(profile, project))
    }
}
