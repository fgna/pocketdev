package de.fgna.pocketdev.artifact

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Why Android does not install an APK. With [removeFirst] only uninstalling the app on the phone helps. */
data class InstallProblem(val text: String, val removeFirst: Boolean = false) {
    companion object {
        private val OTHER_KEY = InstallProblem(
            "The app on this phone was signed with another key, for example because it was built on another computer. " +
                "Android then allows no update. Uninstall the app first; its data on this phone is lost.",
            removeFirst = true,
        )
        private val OLDER = InstallProblem(
            "The app on this phone has a higher version number, and Android does not go back. " +
                "Raise versionCode in the project, or uninstall the app first; its data on this phone is lost.",
            removeFirst = true,
        )

        /** What Android would refuse, known before its installer opens. Reads the APK; call from a background thread. */
        fun before(context: Context, apk: File): InstallProblem? {
            val packages = context.packageManager
            // Signing certificates of a file are not available on every supported Android version; signatures are.
            @Suppress("DEPRECATION")
            val flags = PackageManager.GET_SIGNATURES
            val new = runCatching { packages.getPackageArchiveInfo(apk.path, flags) }.getOrNull() ?: return null
            val old = runCatching { packages.getPackageInfo(new.packageName, flags) }.getOrNull() ?: return null
            val (newKeys, oldKeys) = new.keys() to old.keys()
            return when {
                newKeys.isNotEmpty() && oldKeys.isNotEmpty() && newKeys != oldKeys -> OTHER_KEY
                new.version() < old.version() -> OLDER
                else -> null
            }
        }

        /** What Android's installer answered. */
        fun after(status: Int, message: String): InstallProblem = when {
            "UPDATE_INCOMPATIBLE" in message || "signatures do not match" in message -> OTHER_KEY
            "VERSION_DOWNGRADE" in message -> OLDER
            status == PackageInstaller.STATUS_FAILURE_ABORTED -> InstallProblem("The installation was cancelled.")
            status == PackageInstaller.STATUS_FAILURE_BLOCKED ->
                InstallProblem("Android or a security app such as Play Protect blocked the installation." + detail(message))
            status == PackageInstaller.STATUS_FAILURE_STORAGE -> InstallProblem("There is not enough free storage on this phone.")
            status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> InstallProblem("The app does not support this phone or its Android version." + detail(message))
            else -> InstallProblem("Android could not install the app." + detail(message))
        }

        private fun detail(message: String) = message.trim().take(300).let { if (it.isEmpty()) "" else " It says: $it" }

        @Suppress("DEPRECATION")
        private fun PackageInfo.keys(): Set<Signature> = signatures.orEmpty().filterNotNull().toSet()

        @Suppress("DEPRECATION")
        private fun PackageInfo.version(): Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()
    }
}

/** The last answer of Android's installer for each app, so that it stays visible longer than a toast. */
object InstallFailures {
    private val _byPackage = MutableStateFlow(emptyMap<String, InstallProblem>())
    val byPackage = _byPackage.asStateFlow()
    private val _finished = MutableStateFlow(0)
    /** Counts the answers and the changes by other apps. Android's dialog closes before the installation has finished, so the installed version is read again then. */
    val finished = _finished.asStateFlow()

    /** The final answer to an installation. [packageName] is null if it could not be read. */
    fun finish(packageName: String?, problem: InstallProblem?) {
        packageName?.let { set(it, problem) }
        _finished.update { it + 1 }
    }

    /** Another app may have installed something, so the installed version is read again. */
    fun packagesChanged() = _finished.update { it + 1 }

    fun set(packageName: String, problem: InstallProblem?) =
        _byPackage.update { if (problem == null) it - packageName else it + (packageName to problem) }
}
