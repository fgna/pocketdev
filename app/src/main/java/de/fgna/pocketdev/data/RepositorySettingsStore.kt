package de.fgna.pocketdev.data

import android.content.Context
import de.fgna.pocketdev.project.ForgejoConfig
import de.fgna.pocketdev.project.GitProvider
import de.fgna.pocketdev.project.RepositorySettings

internal class RepositorySettingsStore(context: Context) {
    private val secrets = SecureSecretStore(context)
    private val prefs = context.getSharedPreferences("repository-settings", Context.MODE_PRIVATE)

    fun load(): RepositorySettings = runCatching {
        val fields = prefs.getString("providers", null)?.split('|')?.map(::decodeField)
            ?: return RepositorySettings()
        require(fields.size == 5)
        val forgejo = fields[1].takeIf(String::isNotEmpty)?.let {
            ForgejoConfig(it, fields[2].toInt(), fields[3].toBooleanStrict(), fields[4])
        }
        RepositorySettings(forgejo, GitProvider.valueOf(fields[0]))
    }.getOrElse { RepositorySettings() }

    fun save(settings: RepositorySettings) {
        val config = settings.forgejo
        val encoded = listOf(
            settings.defaultProvider.name, config?.base.orEmpty(), config?.sshPort.toString(),
            config?.allowHttp.toString(), config?.certificate.orEmpty(),
        ).joinToString("|", transform = ::encodeField)
        val previous = prefs.getString("providers", null)
        if (!prefs.edit().putString("providers", encoded).commit()) {
            prefs.edit().putString("providers", previous).commit()
            error("Could not save repository settings. Check device storage.")
        }
    }

    /** The token is bound to the instance it was entered for and is never offered to another one. */
    fun token(config: ForgejoConfig): String? = secrets.get(TOKEN)
        ?.takeIf { it.substringBefore('\n') == config.base }?.substringAfter('\n')

    fun saveToken(config: ForgejoConfig, token: String) = secrets.put(TOKEN, "${config.base}\n$token")

    fun removeToken() = secrets.remove(TOKEN)

    private companion object {
        const val TOKEN = "forgejo-token"
    }
}
