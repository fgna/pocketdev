package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.ApkApps
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.workflow.ApkEvidence
import de.fgna.pocketdev.workflow.Revision
import de.fgna.pocketdev.workflow.StageEvidence
import de.fgna.pocketdev.workflow.TestCatalog
import org.json.JSONArray
import org.json.JSONObject

/** Remembers test and build evidence for each project on each server. Holds hashes, never file contents. */
class ApkEvidenceStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-apk-evidence", Context.MODE_PRIVATE)

    fun load(profile: SshProfile, project: ProjectConfig): ApkEvidence = runCatching {
        val saved = JSONObject(prefs.getString(project.id, null) ?: return ApkEvidence())
        if (saved.getString("place") != place(profile, project)) return ApkEvidence()
        val apks = saved.getJSONObject("apks")
        ApkEvidence(saved.tests(), saved.stage("build"), apks.keys().asSequence().associateWith(apks::getString),
            saved.revisions(), saved.packages(project), saved.optJSONObject("failedTests")?.revision())
    }.getOrDefault(ApkEvidence())

    fun save(profile: SshProfile, project: ProjectConfig, evidence: ApkEvidence) {
        val json = JSONObject().put("place", place(profile, project)).put("apks", JSONObject(evidence.apks))
            .put("packages", JSONObject(evidence.packages))
            .put("revisions", JSONArray(evidence.revisions.map { (sha256, revision) ->
                JSONObject().put("apk", sha256).put("commit", revision.commit).put("clean", revision.clean).putOpt("edits", revision.edits)
                    .putOpt("folder", revision.appFolder.ifEmpty { null }).putOpt("appEdits", revision.appEdits)
            }))
        json.put("tests", JSONObject(evidence.tests.mapValues { it.value.json() }))
        evidence.failedTests?.let { json.put("failedTests", JSONObject().put("commit", it.commit).put("clean", it.clean).putOpt("edits", it.edits)) }
        evidence.build?.let { json.put("build", it.json()) }
        prefs.edit().putString(project.id, json.toString()).apply()
    }

    fun delete(projectId: String) = prefs.edit().remove(projectId).apply()

    internal companion object {
        /** The same project on another server, account or folder starts without evidence. */
        fun place(profile: SshProfile, project: ProjectConfig) =
            listOf(profile.username, profile.host, profile.port, profile.hostKeySha256, project.remotePath).joinToString("\n")
    }

    private fun JSONObject.packages(project: ProjectConfig): Map<String, String> {
        optJSONObject("packages")?.let { saved -> return saved.keys().asSequence().associateWith(saved::getString) }
        // Written before a project could have several apps.
        val only = optString("package").ifEmpty { return emptyMap() }
        return mapOf((if (project.apkPath.isBlank()) "" else ApkApps.module(project.apkPath)) to only)
    }

    private fun JSONObject.revisions(): Map<String, Revision> {
        val list = optJSONArray("revisions") ?: return emptyMap()
        return (0 until list.length()).map(list::getJSONObject).associate {
            it.getString("apk") to it.revision()
        }
    }

    private fun JSONObject.revision() = Revision(
        getString("commit"), getBoolean("clean"), optString("edits").ifEmpty { null }, optString("folder"), optString("appEdits").ifEmpty { null },
    )

    private fun JSONObject.tests(): Map<String, StageEvidence> {
        optJSONObject("tests")?.let { saved -> return saved.keys().asSequence().mapNotNull { id -> saved.stage(id)?.let { id to it } }.toMap() }
        // Written before a project could have several tests.
        return stage("test")?.let { mapOf(TestCatalog.PROJECT to it) }.orEmpty()
    }

    private fun JSONObject.stage(name: String) =
        optJSONObject(name)?.let { StageEvidence(it.getString("command"), it.getString("sources"), it.getString("surroundings")) }

    private fun StageEvidence.json() =
        JSONObject().put("command", command).put("sources", sources).put("surroundings", surroundings)
}
