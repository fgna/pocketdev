package de.fgna.pocketdev.ssh

import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.userauth.UserAuthException

/** Why an SSH connection attempt ended, so the UI can name the setting that needs attention. */
enum class SshFailureKind { UNREACHABLE, INCOMPATIBLE, AUTHENTICATION, INVALID_PRIVATE_KEY, PASSPHRASE_REQUIRED, HOST_KEY }

/** A connection failure with a reason safe to show in the UI and an optional public-key identifier. */
internal class SshConnectException(
    message: String,
    val kind: SshFailureKind,
    cause: Throwable?,
    val publicKeyFingerprint: String? = null,
) : IllegalStateException(message, cause)

internal const val UNREADABLE_PRIVATE_KEY =
    "The private key could not be read. Paste the complete key, including its BEGIN and END lines. PocketDev supports Ed25519, RSA and ECDSA."
internal const val PROTECTED_PRIVATE_KEY =
    "The private key requires a passphrase. This field needs a device-specific SSH key without a passphrase."

internal fun sshFailureKind(error: Throwable): SshFailureKind {
    for (cause in generateSequence(error) { it.cause }.take(10)) {
        when {
            cause is SshConnectException -> return cause.kind
            cause is UserAuthException -> return SshFailureKind.AUTHENTICATION
            cause is SSHException && cause.disconnectReason == DisconnectReason.HOST_KEY_NOT_VERIFIABLE ->
                return SshFailureKind.HOST_KEY
            // SSHJ has no own type or reason for a failed algorithm negotiation.
            cause is SSHException && cause.message?.startsWith("Unable to reach a settlement") == true ->
                return SshFailureKind.INCOMPATIBLE
        }
    }
    return SshFailureKind.UNREACHABLE
}
