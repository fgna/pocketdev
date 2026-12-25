package de.fgna.pocketdev.ssh

import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.userauth.UserAuthException

/** Why an SSH connection attempt ended, so the UI can name the setting that needs attention. */
enum class SshFailureKind { UNREACHABLE, INCOMPATIBLE, AUTHENTICATION, INVALID_PRIVATE_KEY, HOST_KEY }

/** All addresses of a host failed. Keeps the most specific reason that the combined message would hide. */
internal class SshConnectException(message: String, val kind: SshFailureKind, cause: Throwable?) :
    IllegalStateException(message, cause)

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
