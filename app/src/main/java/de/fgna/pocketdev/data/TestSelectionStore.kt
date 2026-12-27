package de.fgna.pocketdev.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Which tests run before the build of a project, by id and name. A project without an entry runs its Test command. */
class TestSelectionStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-tests", Context.MODE_PRIVATE)

    fun load(): Map<String, Map<String, String>> = prefs.all.mapNotNull { (projectId, value) ->
        runCatching {
            val list = JSONArray(value as String)
            projectId to (0 until list.length()).map(list::getJSONObject).associate { it.getString("id") to it.getString("name") }
        }.getOrNull()
    }.toMap()

    fun save(projectId: String, tests: Map<String, String>) = prefs.edit()
        .putString(projectId, JSONArray(tests.map { (id, name) -> JSONObject().put("id", id).put("name", name) }).toString()).apply()

    fun delete(projectId: String) = prefs.edit().remove(projectId).apply()
}
