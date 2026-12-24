package de.fgna.pocketdev.overview

import android.content.Context
import android.content.pm.PackageManager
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
        if (!info.splitSourceDirs.isNullOrEmpty()) return InstalledApp.Found(null)
        return InstalledApp.Found(runCatching { SshArtifactRetriever.localSha256(File(info.sourceDir)) }.getOrNull())
    }
}
