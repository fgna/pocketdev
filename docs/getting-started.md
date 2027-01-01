# Installation and first connection

These guides describe the development version, which can have features that the latest published APK does not have yet. Check **More → About PocketDev** for the version you installed. Use the [release notes and downloads](https://github.com/fgna/pocketdev/releases) to compare versions; an APK is available only when attached to a release. To build the development version, follow the [build instructions](../README.md#build-and-test).

## What you need

- Android 8.0 or later.
- An existing development server reachable by SSH, with an account you control.
- Git and the build/test tools required by your projects on that server. Android projects also need a JDK and Android SDK.
- For GitHub issue/PR information and merging, the GitHub CLI `gh`, signed in on the server. Coding agents use their own server installation and account.

PocketDev connects directly to SSH. Nightshift is optional; no PocketDev server daemon, GitHub account or AI subscription is needed for ordinary SSH commands and file transfers.

## Install PocketDev

1. Open a [published release](https://github.com/fgna/pocketdev/releases) and read its notes. Download its PocketDev APK if one is attached. Do not treat source-code archives as installable apps.
2. Open the APK on Android. If Android asks, allow the browser or file manager that opened it to install apps, then confirm installation. You can revoke that permission afterwards.
3. Open PocketDev. On first launch the setup wizard opens. You can return through **More → Setup wizard**.

An update needs the same signing key as the installed app. Debug/source builds and published builds may use different keys. See [installation troubleshooting](troubleshooting.md#android-refuses-the-apk) before removing an existing installation.

## Verify the SSH host and sign in

1. Enter the server address, port and username, and a password or supported private key. Use a reachable hostname such as `dev.example.org`; a private LAN address requires access to that network.
2. Tap **Save and test**. Before credentials are sent, PocketDev asks you to verify the server's SHA-256 host-key fingerprint.
3. Obtain the expected fingerprint through a separate trusted route: for example, the server console or its administrator. On the server, `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub -E sha256` prints the fingerprint of that host key. The server may offer another key type; compare the fingerprint for the key actually shown by PocketDev.
4. Confirm only when the fingerprints match. PocketDev pins the confirmed host key. If it later changes unexpectedly, stop and investigate with the administrator. Never disable verification to make a connection work.
5. After a successful test, open a **Terminal** and run `pwd` to confirm where you are. A Git project is not needed for this.

Under **More → Servers**, **Create new key** can generate a separate Ed25519 login key on the phone and install its public part using your existing working sign-in. The private key stays protected on the phone. See [Servers](servers.md) for multiple servers and changing accounts. To reach a private server away from home, see [Remote access](remote-access.md).

## Add the first project

1. Tap **Add a project** in the workspace or open **More → Projects**. The setup wizard offers this step, too.
2. Import `example/weather-app` or its repository URL, or enter an existing absolute directory such as `/home/dev/Projects/weather-app` in the advanced settings. Choose the correct server. Check that the directory and repository match before running commands.
3. For an import or clone, configure the server's Git access under **More → Git hosting** first. An existing directory can be used without a hosting account. If a folder is missing, use the offered create/clone flow deliberately.
4. Choose an [action profile](action-profiles.md). For an Android repository with `gradlew` at its root, set Test to `./gradlew testDebugUnitTest` and Build to `./gradlew assembleDebug`. Commands must fit your own repository.
5. Save, open the project and check its server, working directory and branch. Use **Git status** before changing a checkout with existing work.
6. Run Test, or for Android use [Get APK](get-apk.md). Read the exit status and output before continuing.

Continue with [common workflows](workflows.md), [GitHub and Forgejo](git-hosting.md), or [troubleshooting](troubleshooting.md).
