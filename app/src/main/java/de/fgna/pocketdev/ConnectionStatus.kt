package de.fgna.pocketdev

import de.fgna.pocketdev.project.ForgejoCheck
import de.fgna.pocketdev.ssh.SshFailureKind

enum class CheckState { NOT_CONFIGURED, UNCHECKED, CHECKING, OK, FAILED }

/** Result of the latest check of one service. Detail always says what to do next when attention is needed. */
data class ServiceStatus(
    val state: CheckState = CheckState.NOT_CONFIGURED,
    val detail: String? = null,
    val checkedAtMs: Long? = null,
    /** Offer the VPN settings next to the detail. */
    val vpnHint: Boolean = false,
) {
    /** The state in words, so it never depends on color alone. */
    val label: String
        get() = when (state) {
            CheckState.NOT_CONFIGURED -> "Not set up"
            CheckState.UNCHECKED -> "Not checked yet"
            CheckState.CHECKING -> "Checking…"
            CheckState.OK -> "Connected"
            CheckState.FAILED -> "Needs attention"
        }
}

internal fun sshFailureStatus(kind: SshFailureKind, vpnActive: Boolean, now: Long): ServiceStatus {
    val vpnHint = shouldHintAtVpn(kind, vpnActive)
    return ServiceStatus(CheckState.FAILED, sshFailureDetail(kind, vpnHint), now, vpnHint)
}

private fun sshFailureDetail(kind: SshFailureKind, vpnHint: Boolean): String = when (kind) {
    SshFailureKind.UNREACHABLE ->
        if (vpnHint) "Server not reachable. Is your VPN turned on? If you do not use one, check the host, port and your network."
        else "Server not reachable. Check the host, port and your network."
    SshFailureKind.INCOMPATIBLE -> "Server reached, but it supports only outdated encryption. Update its SSH server."
    SshFailureKind.AUTHENTICATION -> "Server reached, but sign-in was rejected. Check the username and the password or key."
    SshFailureKind.INVALID_PRIVATE_KEY -> "The private key could not be read. Paste the complete key, including its BEGIN and END lines."
    SshFailureKind.HOST_KEY -> "The server's host key changed. Verify the server before trusting it again."
}

internal fun forgejoStatus(result: ForgejoCheck, now: Long): ServiceStatus = ServiceStatus(
    state = if (result == ForgejoCheck.OK) CheckState.OK else CheckState.FAILED,
    checkedAtMs = now,
    detail = when (result) {
        ForgejoCheck.OK -> null
        ForgejoCheck.UNREACHABLE -> "Forgejo not reachable. Check the URL, port and your network or VPN."
        ForgejoCheck.UNTRUSTED -> "The HTTPS certificate is not trusted, has expired or belongs to another host."
        ForgejoCheck.REJECTED -> "Forgejo reached, but the access token was rejected. It needs the read:user permission."
        ForgejoCheck.UNEXPECTED -> "The server answered, but not like Forgejo. Check the base URL and its path."
    },
)
