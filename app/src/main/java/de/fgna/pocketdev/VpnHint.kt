package de.fgna.pocketdev

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.widget.Toast
import de.fgna.pocketdev.ssh.SshFailureKind

/** Only an unreachable server can be explained by a VPN that is off; every other failure had an answer from it. */
internal fun shouldHintAtVpn(kind: SshFailureKind, vpnActive: Boolean): Boolean =
    kind == SshFailureKind.UNREACHABLE && !vpnActive

/** Any VPN counts, even one that excludes PocketDev. An unknown state counts as active, so no wrong hint appears. */
internal fun isVpnActive(context: Context): Boolean = runCatching {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION") // The replacement is a callback; this is a single question after a failure.
    connectivity.allNetworks.any {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }
}.getOrDefault(true)

/** Android's VPN list works with every VPN app and without any. */
internal fun openVpnSettings(context: Context) {
    val opened = listOf(Settings.ACTION_VPN_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS).any { action ->
        runCatching { context.startActivity(Intent(action)) }.isSuccess
    }
    if (!opened) Toast.makeText(context, "Could not open the VPN settings.", Toast.LENGTH_LONG).show()
}
