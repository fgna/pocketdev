package de.fgna.pocketdev.overview

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import de.fgna.pocketdev.artifact.SshArtifactRetriever
import java.io.File

/** Android keeps an installed APK byte by byte and lets every app read it, so its hash proves which build runs. */
internal object InstalledPackage {
    fun nameOf(context: Context, apk: File): String? =
        runCatching { context.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName }.getOrNull()

    /** Reads the whole APK; call from a background thread. */
    fun read(context: Context, packageName: String?): InstalledApp {
        if (packageName == null) return InstalledApp.NoPackage
        val info = try {
            context.packageManager.getApplicationInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return InstalledApp.Missing
        }
        // A split installation was assembled from other files than the APK of the project.
        val by = otherInstaller(context, packageName)
        if (!info.splitSourceDirs.isNullOrEmpty()) return InstalledApp.Found(null, by)
        return InstalledApp.Found(runCatching { SshArtifactRetriever.localSha256(File(info.sourceDir)) }.getOrNull(), by)
    }

    /** Null if PocketDev installed the app, or if Android does not name a visible installer, for example after adb. */
    private fun otherInstaller(context: Context, packageName: String): OtherInstaller? = runCatching {
        val packages = context.packageManager
        @Suppress("DEPRECATION")
        val installer = if (Build.VERSION.SDK_INT >= 30) packages.getInstallSourceInfo(packageName).installingPackageName
        else packages.getInstallerPackageName(packageName)
        if (installer == null || installer == context.packageName) return null
        OtherInstaller(
            packages.getApplicationLabel(packages.getApplicationInfo(installer, 0)).toString(),
            packages.getPackageInfo(packageName, 0).lastUpdateTime,
        )
    }.getOrNull()
}
