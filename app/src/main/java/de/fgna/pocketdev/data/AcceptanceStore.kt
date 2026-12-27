package de.fgna.pocketdev.data

import android.content.Context
import com.google.gson.Gson
import de.fgna.pocketdev.acceptance.AcceptanceSession
import org.json.JSONObject

/** Keeps answers until they are saved to their issue, so that a guided check can go on later. */
class AcceptanceStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-acceptance", Context.MODE_PRIVATE)

    fun load(projectId: String, repository: String): AcceptanceSession? = runCatching {
        val saved = JSONObject(prefs.getString(projectId, null) ?: return null)
        if (saved.getString("repository") != repository) return null
        gson.fromJson(saved.getString("session"), AcceptanceSession::class.java)
    }.getOrNull()

    fun save(projectId: String, repository: String, session: AcceptanceSession) =
        prefs.edit().putString(projectId, JSONObject().put("repository", repository).put("session", gson.toJson(session)).toString()).apply()

    fun delete(projectId: String) = prefs.edit().remove(projectId).apply()

    private companion object {
        val gson = Gson()
    }
}
