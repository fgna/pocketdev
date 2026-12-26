# PocketDev

**A Git-native, mobile-first workflow tool for AI-assisted software development.**

Develop anywhere. Orchestrate AI. Stay in control.

From your Android phone you see which projects need something, work with the coding agents on your development server, run tests and builds, merge what is proven and install the app. PocketDev connects directly over SSH to a machine you already have. Nothing has to be installed there for it, and source code and tools stay on the server. It runs no AI itself and works without one.

<p align="center">
  <img src="docs/assets/pocketdev.webp" alt="PocketDev: the overview of all projects, the workspace of one project and the terminal" width="840">
</p>

## What it does

**Overview.** One sentence says which projects need something. For each one you see whether the server is behind main, the app has to be built, or the phone has an older version. [More](docs/overview.md)

**Workspace.** Every project has its tab with the output, the buttons you use often and a command field.

- **Get APK** checks for changes, tests, builds, downloads and verifies the app, and skips what is still valid. You choose the tests, for example unit tests, Playwright or an Android emulator. [More](docs/get-apk.md)
- The current branch is always visible. Tap it to see the others, also those that only exist on origin, and to switch.
- Long commands go on while the phone is locked. Tests and builds of Get APK also survive a lost connection.
- Project buttons, for example for Docker Compose, and favorites for your own commands. [Action profiles](docs/action-profiles.md), [favorites](docs/command-favorites.md)
- **Update server** for projects with a part that runs on the server. [More](docs/overview.md#projects-with-a-part-on-the-server)
- After a failure, **Git Issue** prepares a draft for GitHub or Forgejo. You review it before anything is sent.

**Terminal.** Several SSH terminals side by side, for full-screen programs too. Type live with the Android keyboard or a compact one with the keys a shell needs, or write a longer command in a text field. Bash, zsh and fish are supported. [More](docs/command-input.md)

**More.** File transfer between phone and server, [several servers](docs/servers.md), an [SSH tunnel](docs/ssh-browser-auth.md) for signing in with the browser, and all settings.

**Tests and coding agents**, if you use them:

- **Checks before merge** merges a pull request only with proof for exactly its commits. [More](docs/checks-before-merge.md)
- **Owner checks** goes through the open points of your acceptance issues. [More](docs/owner-checks.md)
- **Nightshift** shows and controls coding agents that work through your issues on the server. It is off by default and not public yet. [More](docs/nightshift.md)

## From issue to verified delivery

1. **Issue.** Describe the task as an issue on GitHub or Forgejo.
2. **Branch and agent.** Start a coding agent such as Codex or Claude Code in the [terminal](docs/command-input.md), or [in tmux](docs/codex-remote-tmux.md) for long jobs. It works on the server, on a branch and with your own subscription.
3. **Review and test.** Read the pull request on GitHub or Forgejo. [Checks before merge](docs/checks-before-merge.md) runs the tests on exactly its commits.
4. **Merge.** You decide. For pull requests on GitHub, PocketDev merges only with this proof.
5. **App.** The [overview](docs/overview.md) shows that the phone is behind, and [Get APK](docs/get-apk.md) builds, verifies and installs the new version. Other projects use their own commands.

Planned, not available yet: seeing [what is left of your AI subscriptions](https://github.com/fgna/pocketdev/issues/258), and [working through many issues with them](https://github.com/fgna/pocketdev/issues/277) from the phone.

## Getting started

You need Android 8.0 or newer and a server you can reach over SSH, with your development tools installed.

1. Install PocketDev with an APK from the [releases page](https://github.com/fgna/pocketdev/releases), or [build it yourself](#build-and-test).
2. The setup wizard opens on first launch. Enter your server address, username and password or private key (Ed25519, ECDSA or RSA without a passphrase), then tap **Save and test**. Before anything is sent, PocketDev shows the server's SHA-256 host-key fingerprint. Compare it with the output of `ssh-keygen -lf` for the server's `/etc/ssh/ssh_host_*_key.pub` files. The Forgejo step is optional. Every step can be skipped, and **More → Setup wizard** reopens it.
3. The workspace shows a notice when a connection needs attention and what to do about it. **More** always shows the state of the servers and Forgejo. For SSH only, choose **Open SSH terminal** or use the command field. No Git account or project is required.
4. Optionally add a project in **More → Projects**. Enter its remote directory manually or import a GitHub repository by identifier or URL. Cloning needs Git access on the server. **More → Git hosting** creates the SSH key for GitHub there. For this and a self-hosted Forgejo, see [GitHub and Forgejo](docs/git-hosting.md).
5. Away from home, the server may be reachable only through a VPN. See [Reaching your server while away](docs/remote-access.md).
6. Choose an action profile and adjust the project commands to match your build environment. Use the command field or saved favorites for other tasks.
7. For Android projects, tap **Get APK**. It checks for changes, tests, builds and downloads, and skips what is still valid. See [Get APK](docs/get-apk.md). If multiple artifacts are discovered, select the intended file; PocketDev remembers the selection for the project and verifies its SHA-256 before installation.

PocketDev 1.x is maintained through GitHub issues. This page describes the development branch, which may be newer than the latest published APK.

## Security

PocketDev assumes that you control the server. It is not made to expose a development machine to the public internet.

- SSH host keys are pinned; host verification must not be disabled.
- Credentials and private keys must never be logged or committed.
- Stored authentication secrets use Android-side protected storage rather than ordinary plaintext preferences.
- Diagnostic flows remain reviewable; PocketDev does not silently upload source, diffs, credentials or arbitrary logs.
- APK installation requires the downloaded file to match the server-side SHA-256 digest.

## Build and test

You need JDK 17 and the Android SDK (API 37). The Gradle wrapper is included.

```bash
./gradlew testDebugUnitTest assembleDebug
adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk
```

Some tests start a local SSH server and are skipped without `sshd`. For tests on an emulator, see [Emulator tests](docs/emulator-tests.md).

PocketDev is written in Kotlin with Jetpack Compose and uses [SSHJ](https://github.com/hierynomus/sshj) for SSH. The commands and paths of a project are kept apart from the SSH code.

## Documentation

- [All documentation](docs/README.md)
- [AGENTS.md](AGENTS.md): product and architecture rules for work on this repository
- [RELEASING.md](RELEASING.md): versions and releases
- [F-Droid](docs/fdroid.md): state of the submission

## License

Copyright (C) 2026 fgna

PocketDev is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version (**GPL-3.0-or-later**). It comes without any warranty. See `LICENSE`.
