package de.fgna.pocketdev

import de.fgna.pocketdev.project.ForgejoCheck
import de.fgna.pocketdev.ssh.AuthMode
import de.fgna.pocketdev.ssh.PROTECTED_PRIVATE_KEY
import de.fgna.pocketdev.ssh.SshFailureKind
import de.fgna.pocketdev.ssh.UNREADABLE_PRIVATE_KEY

enum class CheckState { NOT_CONFIGURED, UNCHECKED, CHECKING, OK, FAILED }

/** Result of the latest check of one service. Detail always says what to do next when attention is needed. */
data class ServiceStatus(
    val state: CheckState = CheckState.NOT_CONFIGURED,
    val detail: String? = null,
    val checkedAtMs: Long? = null,
    /** Offer the VPN settings next to the detail. */
    val vpnHint: Boolean = false,
    val publicKeyFingerprint: String? = null,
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

internal fun sshFailureStatus(
    kind: SshFailureKind,
    vpnActive: Boolean,
    now: Long,
    publicKeyFingerprint: String? = null,
    keySource: String = "the saved private key",
): ServiceStatus {
    val vpnHint = shouldHintAtVpn(kind, vpnActive)
    val detail = if (publicKeyFingerprint != null) {
        "PocketDev loaded $keySource, but public-key sign-in failed. Compare the client fingerprint " +
            "with the key that works in your SSH client, then check the username and the server's authorized keys."
    } else sshFailureDetail(kind, vpnHint)
    return ServiceStatus(CheckState.FAILED, detail, now, vpnHint, publicKeyFingerprint)
}

private fun sshFailureDetail(kind: SshFailureKind, vpnHint: Boolean): String = when (kind) {
    SshFailureKind.UNREACHABLE ->
        if (vpnHint) "Server not reachable. Is your VPN turned on? If you do not use one, check the host, port and your network."
        else "Server not reachable. Check the host, port and your network."
    SshFailureKind.INCOMPATIBLE -> "Server reached, but it supports only outdated encryption. Update its SSH server."
    SshFailureKind.AUTHENTICATION -> "Server reached, but sign-in was rejected. Check the username and the password or key."
    SshFailureKind.INVALID_PRIVATE_KEY -> UNREADABLE_PRIVATE_KEY
    SshFailureKind.PASSPHRASE_REQUIRED -> PROTECTED_PRIVATE_KEY
    SshFailureKind.HOST_KEY -> "The server's host key changed. Verify the server before trusting it again."
}

internal fun missingSshSecret(mode: AuthMode): ServiceStatus = ServiceStatus(
    CheckState.FAILED,
    if (mode == AuthMode.PRIVATE_KEY) "PocketDev could not load a saved private key for this server. Edit the server and paste the key again."
    else "PocketDev could not load a saved password for this server. Edit the server and enter the password again.",
)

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
