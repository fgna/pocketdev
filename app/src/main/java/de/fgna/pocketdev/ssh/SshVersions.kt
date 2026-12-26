package de.fgna.pocketdev.ssh

import java.util.concurrent.ConcurrentHashMap
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.NegotiatedAlgorithms
import org.bouncycastle.jce.provider.BouncyCastleProvider

/** The software of an SSH server and what it agreed on with PocketDev. */
data class SshServerInfo(val software: String, val algorithms: String)

object SshVersions {
    /** Both libraries know their versions, so nothing has to be kept up to date here. */
    val client: String by lazy { DefaultConfig().version.replace('_', ' ') }
    val cryptography: String by lazy { BouncyCastleProvider().info.replace(" Security Provider v", " ") }

    /** From the latest connection to each server since the start of the app. */
    private val servers = ConcurrentHashMap<String, SshServerInfo>()

    fun of(profile: SshProfile): SshServerInfo? = servers[key(profile)]

    internal fun remember(profile: SshProfile, client: SSHClient, agreed: NegotiatedAlgorithms?) {
        servers[key(profile)] = SshServerInfo(
            software(client.transport.serverVersion.orEmpty()),
            listOfNotNull(agreed?.keyExchangeAlgorithm, agreed?.signatureAlgorithm, agreed?.client2ServerCipherAlgorithm).joinToString(" · "),
        )
    }

    /** "SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13" is "OpenSSH 9.6p1 Ubuntu-3ubuntu13". The server chooses this text. */
    internal fun software(version: String): String =
        version.replace(Regex("^SSH-[^-]*-"), "").replace('_', ' ').filter { it in ' '..'~' }.take(80).trim().ifEmpty { "Unknown" }

    private fun key(profile: SshProfile) = "${profile.host}:${profile.port} ${profile.hostKeySha256}"
}
