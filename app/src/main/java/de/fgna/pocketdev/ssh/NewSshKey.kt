package de.fgna.pocketdev.ssh

import de.fgna.pocketdev.project.ProjectCommandBuilder.shellQuote
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import net.schmizz.sshj.SSHClient
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil

/** A key that is created on the phone. Only [authorizedKey], its public part, is ever sent. */
internal class NewSshKey private constructor(val privateKey: String, val authorizedKey: String) {
    /** The part that identifies the entry, without the comment. */
    private val entry = authorizedKey.split(' ').take(2).joinToString(" ")

    /** Keeps everything that is there, also if the last line does not end. */
    internal val addScript = """
        umask 077
        file="@HOME/.ssh/authorized_keys"
        mkdir -p "@HOME/.ssh" && touch "@file" && chmod go-w "@HOME/.ssh" "@file" || exit 1
        grep -qF -- ${shellQuote(entry)} "@file" && exit 0
        if [ -s "@file" ] && [ -n "@(tail -c 1 "@file")" ]; then echo >> "@file" || exit 1; fi
        printf '%s\n' ${shellQuote(authorizedKey)} >> "@file"
    """.trimIndent().replace("@", "$")

    /** Writes into the same file, so that a link and its permissions stay. */
    private val removeScript = """
        file="@HOME/.ssh/authorized_keys"
        rest="@(grep -vF -- ${shellQuote(entry)} "@file")"
        [ @? -le 1 ] || exit 1
        if [ -n "@rest" ]; then printf '%s\n' "@rest" > "@file"; else : > "@file"; fi
    """.trimIndent().replace("@", "$")

    /**
     * Adds the key to the account through the sign-in used so far and tries it. Only then [keep] may replace that sign-in.
     * If anything fails, the entry is removed again and nothing has changed.
     */
    fun use(profile: SshProfile, secret: String, keep: (SshProfile) -> Unit) {
        SshConnectionFactory.withClient(profile, secret) { it.script(addScript, "PocketDev could not add the key to ~/.ssh/authorized_keys on the server.") }
        try {
            val changed = profile.copy(authMode = AuthMode.PRIVATE_KEY)
            try {
                SshConnectionFactory.probe(changed, privateKey)
            } catch (error: SshConnectException) {
                if (error.kind != SshFailureKind.AUTHENTICATION) throw error
                error("The server did not accept the new key. It may allow only certain keys or keep them in another place.")
            }
            keep(changed)
        } catch (error: Exception) {
            val reason = error.message ?: "The new key could not be used."
            val removed = runCatching { SshConnectionFactory.withClient(profile, secret) { it.script(removeScript, "") } }.isSuccess
            throw IllegalStateException(
                "$reason Your sign-in has not changed." +
                    if (removed) "" else " The entry \"${authorizedKey.split(' ', limit = 3).last()}\" may still be in ~/.ssh/authorized_keys and can be deleted there.",
            )
        }
    }

    private fun SSHClient.script(script: String, problem: String) = startSession().use { session ->
        // The login shell of the account can be any.
        val command = session.exec("exec sh -c ${shellQuote(script)}")
        val errors = command.errorStream.bufferedReader().readText().trim()
        command.join(SECONDS, TimeUnit.SECONDS)
        check(command.exitStatus == 0) { listOf(problem, errors.lines().last()).filter { it.isNotEmpty() }.joinToString(" ") }
    }

    companion object {
        private const val SECONDS = 20L

        /** Ed25519, in the format of OpenSSH. [comment] names the entry on the server. */
        fun create(comment: String, random: SecureRandom = SecureRandom()): NewSshKey {
            require(comment.matches(Regex("[A-Za-z0-9 :._-]+"))) { "The comment does not fit into authorized_keys." }
            val key = Ed25519PrivateKeyParameters(random)
            val content = Base64.getMimeEncoder(70, byteArrayOf('\n'.code.toByte())).encodeToString(OpenSSHPrivateKeyUtil.encodePrivateKey(key))
            val public = Base64.getEncoder().encodeToString(OpenSSHPublicKeyUtil.encodePublicKey(key.generatePublicKey()))
            return NewSshKey("-----BEGIN OPENSSH PRIVATE KEY-----\n$content\n-----END OPENSSH PRIVATE KEY-----\n", "ssh-ed25519 $public $comment")
        }
    }
}
