# PocketDev

**A Git-native, mobile-first workflow tool for AI-assisted software development.**

Develop anywhere. Orchestrate AI. Stay in control.

PocketDev brings Git-based development workflows to your Android phone. Coordinate external coding agents, inspect project state, run tests and builds, verify changes and install APKs from your existing development server. Source code and development tools stay on the server; PocketDev connects directly over SSH without requiring its own server daemon.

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

1. Define the task in a Git issue and use a focused branch on your development server.
2. Run an external coding agent, such as Codex or Claude Code, through the SSH terminal, or work with an agent separately. PocketDev does not embed a coding agent.
3. Inspect changes and review the pull request using your Git hosting workflow. Use Checks before merge for exact-revision verification where configured.
4. After integration, use the project overview and Get APK to update, test, build and retrieve a verified Android artifact. For other projects, use configured commands and action profiles.

The development direction is tighter coordination of agent sessions, Git workflows and verified delivery. Dedicated AI usage tracking and broader agent orchestration are roadmap work, not guarantees of the current release.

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
