# PocketDev

**A Git-native, mobile-first workflow tool for AI-assisted software development.**

Develop anywhere. Orchestrate AI. Stay in control.

Manage your development projects directly from your Android phone. Work with AI coding agents on your development server, manage Git workflows, run tests and builds, review and merge changes, and install integrity-verified APKs.

PocketDev connects directly to your existing development environment over SSH. Your source code, development tools and coding agents remain on the server. No dedicated server component or AI subscription is required to use PocketDev.

<p align="center">
  <img src="docs/assets/pocketdev.webp" alt="PocketDev showing the project overview, a project workspace and the SSH terminal" width="840">
</p>

<p align="center">
  <a href="https://github.com/user-attachments/assets/33f99f76-4e83-48e4-a2f5-013935f5d446"><img src="docs/assets/video.webp" alt="Watch the video about PocketDev, 80 seconds, with sound" width="380"></a>
</p>

## What it does

**Project overview.** See which projects require attention at a glance, whether your server has the latest commits, a new build is needed, or an app on your phone is out of date. [Project overview](docs/overview.md)

**Workspace.** Each project has its own tab with command output, frequently used actions and a command field.

- **Get APK** checks for changes, runs your selected tests, builds the app and downloads the APK. It verifies the file before offering it for installation and reuses results that are still valid. Supported test options include unit tests, Playwright and Android emulator tests. [Get APK](docs/get-apk.md)
- **Git branches:** view the current branch and switch between local and remote branches.
- **Long-running commands:** keep work running while your phone is locked. Get APK can also reconnect to tests and builds running on the server after a connection loss.
- **Custom actions:** use project-specific buttons for workflows such as Docker Compose, or save frequently used commands as favorites. [Action profiles](docs/action-profiles.md), [command favorites](docs/command-favorites.md)
- **Update server:** update projects that include a server-side component. [Server updates](docs/overview.md#projects-with-a-part-on-the-server)
- **Git Issue:** prepare a GitHub or Forgejo issue draft after a command fails. Review the diagnostic information before sharing it.

**Terminal.** Open multiple SSH terminals, including full-screen terminal applications. Use the Android keyboard, a compact keyboard with shell-specific keys or a separate text field for longer commands. Bash, zsh and fish are supported. [SSH terminal](docs/command-input.md)

**Additional tools.** Transfer files between your phone and server and connect to [multiple servers](docs/servers.md).

**Verification and AI-assisted development:**

- **Checks before merge:** test the exact candidate that would result from a merge. PocketDev offers a GitHub pull request merge only when the required checks pass and repository protections allow it. [Pre-merge checks](docs/checks-before-merge.md)
- **Owner checks:** answer whether a finished feature is what you wanted. [Owner checks](docs/owner-checks.md)
- **Nightshift:** let external coding agents work through queued issues on your server, and follow and control them from the phone. It is optional, disabled by default and still experimental; PocketDev installs it on the server when you ask for it. [Nightshift](docs/nightshift.md)

## From issue to verified delivery

1. **Define the task.** Create an issue on GitHub or Forgejo that describes the change you want to make.
2. **Implement on a branch.** Launch an external coding agent such as Codex or Claude Code in the [terminal](docs/command-input.md), or use [tmux](docs/codex-remote-tmux.md) for longer sessions. The agent works on the server using your own account or subscription.
3. **Review and verify.** Review the pull request on GitHub or Forgejo. Run [pre-merge checks](docs/checks-before-merge.md) on the candidate revision, combining the proposed changes with the current target branch.
4. **Merge.** Decide when the changes are ready. For GitHub pull requests, PocketDev enables merging once the required checks, reviews and repository protections are satisfied.
5. **Install or integrate.** The [project overview](docs/overview.md) highlights outdated apps. Use [Get APK](docs/get-apk.md) to build, verify and retrieve the new version, then confirm installation on Android. Non-Android projects use their configured commands.

The roadmap includes a broader [AI usage and subscription overview](https://github.com/fgna/pocketdev/issues/258) and further improvements to [automated issue delivery across AI coding subscriptions](https://github.com/fgna/pocketdev/issues/277). These are ongoing initiatives, separate from the features available today.

## Getting started

You need an Android device running Android 8.0 or later and an SSH-accessible server with your development tools installed.

1. Install PocketDev using an APK from the [releases page](https://github.com/fgna/pocketdev/releases), or [build it yourself](#build-and-test).
2. On first launch, the setup wizard opens. Enter the server address, username and password or private key (Ed25519, ECDSA or RSA without a passphrase), then tap **Save and test**. Before sending credentials, PocketDev displays the server's SHA-256 host-key fingerprint. Verify it against the output of `ssh-keygen -lf` for the server's `/etc/ssh/ssh_host_*_key.pub` files. After SSH connects, the optional first-project step reuses project import and shows Git checkout/access and GitHub CLI authentication readiness for a selected GitHub project. Missing `gh` does not block terminal or file transfers; installation and sign-in stay manual. Forgejo setup is optional. You can skip any step and reopen the wizard under **More → Setup wizard**.
3. The workspace explains connection problems and how to address them. **More** shows the current status of your servers and Forgejo. For a standalone SSH session, tap **Terminal** in the workspace or use the command field. A Git account or project is not required.
4. To add a project, tap **Add a project** in the workspace or open **More → Projects**. Enter the remote project directory or import a GitHub repository by its identifier or URL. Cloning requires Git access on the server. Use **More → Git hosting** to create a GitHub SSH key on the server. For GitHub and self-hosted Forgejo configuration, see [GitHub and Forgejo](docs/git-hosting.md).
5. If you connect from outside your home network, you may need a VPN. See [Remote access](docs/remote-access.md).
6. Choose an action profile and configure the project commands to match your development environment. Use the command field or saved favorites for other tasks.
7. For Android projects, tap **Get APK** to check for changes, run selected tests, build and retrieve the APK. Results that remain valid are reused. If multiple artifacts are found, select the intended file. PocketDev remembers your selection and verifies the APK's SHA-256 digest before installation. See [Get APK](docs/get-apk.md).

PocketDev is maintained through GitHub issues. This README describes the development branch, which may contain features that are not yet included in the latest published APK.

## Security

PocketDev is designed for development servers you control. It is not designed to expose your development machine to the public internet.

- SSH host keys are pinned; host-key verification must remain enabled.
- Credentials and private keys must never be logged or committed.
- Authentication secrets are stored using protected Android storage.
- Diagnostic information is presented for review before sharing. PocketDev does not silently upload source code, diffs, credentials or arbitrary logs.
- Before an APK can be installed, its SHA-256 digest must match the server-side digest.

## Build and test

Building PocketDev requires JDK 17 and the Android SDK (API 37). The Gradle wrapper is included in the repository.

```bash
./gradlew testDebugUnitTest assembleDebug
adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk
```

Some tests start a local SSH server and are skipped if `sshd` is unavailable. See [Emulator tests](docs/emulator-tests.md) for instructions on running Android emulator tests.

PocketDev is written in Kotlin with Jetpack Compose and uses [SSHJ](https://github.com/hierynomus/sshj) for SSH connections. Project-specific commands and paths are kept separate from the SSH transport.

## Documentation

- [Documentation index](docs/README.md), with [getting started](docs/getting-started.md) and [troubleshooting](docs/troubleshooting.md)
- [Repository guidelines](AGENTS.md): product scope and architecture
- [Release process](RELEASING.md): versioning and publishing
- [F-Droid](docs/fdroid.md): submission status

## License

Copyright (C) 2026 fgna

PocketDev is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version (**GPL-3.0-or-later**). It comes without any warranty. See `LICENSE`.
