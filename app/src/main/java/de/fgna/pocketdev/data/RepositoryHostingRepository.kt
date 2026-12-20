package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.RepositoryHosting
import de.fgna.pocketdev.project.RepositoryProvider

class RepositoryHostingRepository(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-repository-hosting", Context.MODE_PRIVATE)

    fun load(): RepositoryHosting = RepositoryHosting(
        forgejoUrl = prefs.getString("url", "").orEmpty(),
        forgejoSshHost = prefs.getString("sshHost", "").orEmpty(),
        forgejoSshPort = prefs.getInt("sshPort", 22),
        allowHttp = prefs.getBoolean("allowHttp", false),
        cloneOverWeb = prefs.getBoolean("cloneOverWeb", false),
        forgejoCaPath = prefs.getString("forgejoCaPath", "").orEmpty(),
        defaultProvider = if (prefs.getString("default", null) == RepositoryProvider.FORGEJO.name)
            RepositoryProvider.FORGEJO else RepositoryProvider.GITHUB,
    )

    fun save(settings: RepositoryHosting) {
        settings.validate()
        check(prefs.edit().putString("url", settings.forgejoUrl)
            .putString("sshHost", settings.forgejoSshHost).putInt("sshPort", settings.forgejoSshPort)
            .putBoolean("allowHttp", settings.allowHttp).putBoolean("cloneOverWeb", settings.cloneOverWeb)
            .putString("forgejoCaPath", settings.forgejoCaPath).putString("default", settings.defaultProvider.name)
            .commit()) { "Could not save repository hosting settings." }
    }
}
