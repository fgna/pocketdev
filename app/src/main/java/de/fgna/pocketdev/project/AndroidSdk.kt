package de.fgna.pocketdev.project

/**
 * Finds the Android SDK on the server before Gradle runs. Commands over SSH often miss variables that a login on
 * the server sets. The SDK is passed on as an environment variable, so no file of the project changes.
 */
internal object AndroidSdk {
    /**
     * Runs before [command] in the project directory. If the Gradle folder is known and no SDK can be found, it says
     * how to name one and ends with status 1. Sets POCKETDEV_ANDROID_SDK in the shell to the SDK Gradle will use.
     * Projects without the Android plugin are left alone.
     */
    fun prepare(command: String): String {
        val folder = GradleWrapper.folderOf(command)
        return script.replace("@", "$")
            .replace("__FOLDER__", ProjectCommandBuilder.shellQuote(folder ?: "."))
            .replace("__REQUIRED__", if (folder != null) "yes" else "no")
    }

    // No shell globs: zsh stops at a pattern without a match.
    private val script = """
        pocketdev_android_sdk() {
          folder=__FOLDER__
          properties="@{folder#./}/local.properties"
          properties="@{properties#./}"
          [ -n "@(find "@folder" -maxdepth 3 -type f \( -name '*.gradle' -o -name '*.gradle.kts' -o -name '*.versions.toml' \) -exec grep -lE 'com\.android|libs\.plugins\.android' {} + 2>/dev/null | head -n 1)" ] || return 0
          configured=""
          if [ -f "@properties" ]; then
            configured="@(tr -d '\r' <"@properties" | sed -n 's/^[[:space:]]*sdk\.dir[[:space:]]*[=:][[:space:]]*//p' | tail -n 1 | sed 's/\\\(.\)/\1/g')"
          fi
          if [ -n "@configured" ] && [ -d "@configured" ]; then POCKETDEV_ANDROID_SDK="@configured"; return 0; fi
          sdk=""
          for candidate in "@ANDROID_HOME" "@ANDROID_SDK_ROOT"; do
            if [ -z "@sdk" ] && [ -n "@candidate" ] && [ -d "@candidate" ]; then sdk="@candidate"; fi
          done
          if [ -z "@sdk" ]; then
            if command -v timeout >/dev/null 2>&1; then
              login="@(timeout 10 "@{SHELL:-/bin/sh}" -lic env </dev/null 2>/dev/null)"
            else
              login="@("@{SHELL:-/bin/sh}" -lic env </dev/null 2>/dev/null)"
            fi
            for name in ANDROID_HOME ANDROID_SDK_ROOT; do
              candidate="@(printf '%s\n' "@login" | sed -n "s/^@name=//p" | tail -n 1)"
              if [ -z "@sdk" ] && [ -n "@candidate" ] && [ -d "@candidate" ]; then sdk="@candidate"; fi
            done
            for candidate in "@HOME/Android/Sdk" "@HOME/Android/sdk" "@HOME/android-sdk" "@HOME/.local/share/android-sdk" "@HOME/Library/Android/sdk" /opt/android-sdk /opt/android/sdk /usr/local/share/android-sdk /usr/local/android-sdk /usr/lib/android-sdk; do
              if [ -z "@sdk" ] && { [ -d "@candidate/platforms" ] || [ -d "@candidate/licenses" ] || [ -d "@candidate/cmdline-tools" ]; }; then sdk="@candidate"; fi
            done
          fi
          if [ -n "@configured" ] && [ __REQUIRED__ = yes ]; then
            printf 'PocketDev: %s names the Android SDK %s, but this folder does not exist on the server.\n' "@properties" "@configured" >&2
          elif [ -n "@sdk" ]; then
            POCKETDEV_ANDROID_SDK="@sdk"
            if [ "@sdk" != "@ANDROID_HOME" ]; then
              export ANDROID_HOME="@sdk" ANDROID_SDK_ROOT="@sdk"
              printf 'PocketDev: using the Android SDK in %s\n' "@sdk" >&2
            fi
            return 0
          elif [ __REQUIRED__ = no ]; then
            return 0
          else
            printf 'PocketDev: no Android SDK was found on the server.\n' >&2
          fi
          printf 'Run this command with the right folder, then try again:\necho "sdk.dir=%s" >> "%s"\n' "@{sdk:-/path/to/Android/Sdk}" "@properties" >&2
          return 1
        }
        pocketdev_android_sdk || exit 1
    """.trimIndent()
}
