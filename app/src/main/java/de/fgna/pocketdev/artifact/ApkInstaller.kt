package de.fgna.pocketdev.artifact

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import de.fgna.pocketdev.overview.InstalledPackage
import java.io.File

object ApkInstaller {
    private const val ACTION_INSTALL_RESULT = "de.fgna.pocketdev.APK_INSTALL_RESULT"
    internal const val EXTRA_PACKAGE = "de.fgna.pocketdev.PACKAGE"

    /** Copies the whole APK into an installer session; call from a background thread. */
    fun install(context: Context, file: File) {
        require(file.isFile && file.length() > 0L) { "Downloaded APK is no longer available." }

        if (!context.packageManager.canRequestPackageInstalls()) {
            toast(context, "Allow PocketDev to install unknown apps, then tap Open APK again.")
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return
        }

        val packageName = InstalledPackage.nameOf(context, file)
        packageName?.let { InstallFailures.set(it, null) }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(file.length())
        }
        val sessionId = installer.createSession(params)

        try {
            writeAndCommit(context, installer, sessionId, file, packageName)
        } catch (error: Exception) {
            // An abandoned session would keep its copy of the APK on the device.
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }

        toast(context, "APK verified · starting Android installer…")
    }

    private fun writeAndCommit(context: Context, installer: PackageInstaller, sessionId: Int, file: File, packageName: String?) {
        installer.openSession(sessionId).use { session ->
            file.inputStream().use { input ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }

            val resultIntent = Intent(context, ApkInstallResultReceiver::class.java).apply {
                action = ACTION_INSTALL_RESULT
                putExtra(EXTRA_PACKAGE, packageName)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                resultIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pendingIntent.intentSender)
        }
    }

    private fun toast(context: Context, text: String) = ContextCompat.getMainExecutor(context).execute {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
}

class ApkInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        // Android names the package only sometimes, so the session carries it as well.
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) ?: intent.getStringExtra(ApkInstaller.EXTRA_PACKAGE)

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmation)
                } else {
                    Toast.makeText(context, "Android did not provide an install confirmation screen.", Toast.LENGTH_LONG).show()
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                packageName?.let { InstallFailures.set(it, null) }
                Toast.makeText(context, "APK installed successfully.", Toast.LENGTH_LONG).show()
            }

            else -> {
                val problem = InstallProblem.after(status, message)
                packageName?.let { InstallFailures.set(it, problem) }
                Toast.makeText(context, "Not installed. ${problem.text}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
