package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.ssh.DEFAULT_SERVER_ID
import de.fgna.pocketdev.ssh.SshProfile
import org.json.JSONArray
import org.json.JSONObject

/** [selectedId] is used for new projects and while no project is open. */
data class ServerCollection(val servers: List<SshProfile>, val selectedId: String?)

/** SSH servers with separate secrets. Everything that uses a server refers to its ID. */
class SshProfileRepository(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-profile", Context.MODE_PRIVATE)
    private val secretStore = SecureSecretStore(context)

    fun load(): ServerCollection {
        val saved = prefs.getString(KEY_SERVERS, null)
        val servers = if (saved == null) listOfNotNull(singleServer()) else decode(saved)
        val selected = prefs.getString(KEY_SELECTED, null)
        return ServerCollection(servers, servers.firstOrNull { it.id == selected }?.id ?: servers.firstOrNull()?.id)
    }

    fun find(id: String): SshProfile? = load().servers.firstOrNull { it.id == id }

    /** Adds or replaces the server with this ID. A null secret keeps the stored one. */
    fun save(profile: SshProfile, secret: String?) {
        // First, because encryption can fail: a new address must never end up with the old password.
        if (!secret.isNullOrEmpty()) secretStore.put(secretKey(profile.id), secret)
        val current = load()
        val exists = current.servers.any { it.id == profile.id }
        store(
            if (exists) current.servers.map { if (it.id == profile.id) profile else it } else current.servers + profile,
            current.selectedId ?: profile.id,
        )
    }

    fun select(id: String) = store(load().servers, id)

    fun remove(id: String) {
        val current = load()
        store(current.servers.filterNot { it.id == id }, current.selectedId.takeIf { it != id })
        secretStore.remove(secretKey(id))
    }

    fun loadSecret(id: String): String? = secretStore.get(secretKey(id))

    private fun secretKey(id: String) = if (id == DEFAULT_SERVER_ID) SECRET_KEY else "$SECRET_KEY-$id"

    /** The only server of versions before 1.3. It keeps its secret and becomes the server of all projects. */
    private fun singleServer(): SshProfile? {
        return SshProfile(
            host = prefs.getString("host", null) ?: return null,
            port = prefs.getInt("port", 22),
            username = prefs.getString("username", null) ?: return null,
            hostKeySha256 = prefs.getString("hostKeySha256", null) ?: return null,
            authMode = authMode(prefs.getString("authMode", null)),
            loginShell = prefs.getBoolean("loginShell", true),
        )
    }

    private fun store(servers: List<SshProfile>, selectedId: String?) {
        prefs.edit()
            .putString(KEY_SERVERS, encode(servers))
            .putString(KEY_SELECTED, selectedId)
            .apply { LEGACY_KEYS.forEach(::remove) }
            .apply()
    }

    private fun encode(servers: List<SshProfile>) = JSONArray(servers.map {
        JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("port", it.port)
            .put("username", it.username).put("hostKeySha256", it.hostKeySha256)
            .put("authMode", it.authMode.name).put("loginShell", it.loginShell).put("fish", it.fish)
    }).toString()

    private fun decode(value: String): List<SshProfile> = runCatching {
        val saved = JSONArray(value)
        (0 until saved.length()).map(saved::getJSONObject).map {
            SshProfile(
                id = it.getString("id"), name = it.getString("name"), host = it.getString("host"), port = it.getInt("port"),
                username = it.getString("username"), hostKeySha256 = it.getString("hostKeySha256"),
                authMode = authMode(it.getString("authMode")), loginShell = it.getBoolean("loginShell"), fish = it.optBoolean("fish"),
            )
        }
    }.getOrDefault(emptyList())

    private fun authMode(value: String?) = AuthMode.entries.firstOrNull { it.name == value } ?: AuthMode.PASSWORD

    private companion object {
        const val SECRET_KEY = "ssh-auth-secret"
        const val KEY_SERVERS = "servers.v1"
        const val KEY_SELECTED = "selectedServerId"
        val LEGACY_KEYS = listOf("host", "port", "username", "hostKeySha256", "authMode", "loginShell")
    }
}
