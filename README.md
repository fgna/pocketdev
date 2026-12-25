# PocketDev

PocketDev is a mobile-first Android control surface for a remote development server. It is designed for common development workflows from a phone without trying to turn the phone into a full IDE.

PocketDev connects directly to an existing development machine over SSH. It can manage multiple projects, run remote commands with streaming output, keep long-running work alive in the background, retrieve and install APK artifacts, transfer files between phone and server, and prepare a reviewable GitHub or Forgejo issue draft from failed commands.

<p align="center">
  <img src="docs/assets/pocketdev.webp" alt="PocketDev showing connection status, project controls and remote build output" width="640">
</p>

## Why PocketDev

PocketDev is useful when the real development environment already lives on a workstation or server, but you want to handle routine development loops from a phone: pull, test, build, inspect failures, retrieve an APK, move a file, or stop a command without opening a laptop or using a general-purpose mobile SSH client.

The project deliberately stays a control surface rather than becoming a miniature IDE. Source editing and heavy development tooling remain on the remote machine.

## Main capabilities

- Guided setup and connection status for SSH and Forgejo.
- Direct SSH connection with pinned host keys and protected credentials.
- Several SSH servers with separate credentials. See [Servers](docs/servers.md).
- Multiple saved projects, parallel workspace tabs and custom tab names. Tabs open from the overview and stay until the app is restarted. `●` means running, `!` failed, and a bold name a result you have not seen yet.
- GitHub and self-hosted Forgejo repository import, reuse of existing remote checkouts and automatic cloning when needed.
- Remembered working directory, Git branch display and project-specific multi-line command favorites.
- One-tap **Pull main**, Test / Build actions and reusable Android, Docker Compose and custom action profiles. Test and Build find the folder that contains the Gradle wrapper and the Android SDK.
- Streaming command output, exit status, Copy, Stop/Ctrl-C and automatic input dialogs for recognized prompts, including sudo.
- Several interactive SSH terminals (PTY) side by side, with a text selection and copy mode for retained terminal output.
- Human-readable progress for Codex JSON jobs and server-side logs.
- Persistent remote SSH agent for Git keys and optional loopback-only SSH forwarding for browser-based CLI authentication.
- Optional **Open web page** button per project, for a dashboard or preview on the server. Enter a port such as `8790` or a full address in the project settings.
- Optional **Update server** button for projects with a part that runs on the server. See [Overview](docs/overview.md#projects-with-a-part-on-the-server).
- **Overview** of all projects: which ones are behind main, need a build or are not installed yet, with open pull requests and issues. See [Overview](docs/overview.md).
- **Checks before merge** for branches and pull requests: rules from the repository decide what is required, and a fresh copy on the server is checked, for example with unit tests, Playwright or an Android build. A pull request can be merged only with proof for exactly its commits. See [Checks before merge](docs/checks-before-merge.md).
- **Owner checks**: goes through the open checks of your acceptance issues one by one and saves the results there after your review. See [Owner checks](docs/owner-checks.md).
- **Nightshift** (optional): follow and control coding agents that work through your issues on the server. See [Nightshift](docs/nightshift.md).
- APK discovery, per-project artifact selection, SHA-256 verification and Android package installation.
- Background execution protection and retry support for APK/file transfers.
- Two-way multi-file transfer between phone and server under **More → Files**.
- Choice of tests that run before a build, for example project tests, `npm test`, Playwright or an [Android emulator](docs/emulator-tests.md). See [Get APK](docs/get-apk.md).
- Reviewable GitHub or Forgejo issue drafts from failed commands.

## Getting started

You need an Android device running Android 8.0 (API 26) or newer and an existing SSH-accessible development machine with your development tools installed. PocketDev does not require a separate server daemon.

1. Install PocketDev using an available APK from the [releases page](https://github.com/fgna/pocketdev/releases), or build it using the instructions below.
2. The setup wizard opens on first launch. Enter your server address, username and password or private key (Ed25519, ECDSA or RSA without a passphrase), then tap **Save and test**. Before anything is sent, PocketDev shows the server's SHA-256 host-key fingerprint. Compare it with the output of `ssh-keygen -lf` for the server's `/etc/ssh/ssh_host_*_key.pub` files. The Forgejo step is optional. Every step can be skipped, and **More → Open setup wizard** reopens it.
3. The workspace shows a notice when a connection needs attention and what to do about it. **More** always shows the state of the servers and Forgejo. For SSH only, choose **Open SSH terminal** or use the command field. No Git account or project is required.
4. Optionally add a project in **More → Projects**. Enter its remote directory manually or import a GitHub repository by identifier or URL. Repository cloning requires appropriate Git access on the server.
5. Away from home, the server may be reachable only through a VPN. See [Reaching your server while away](docs/remote-access.md).
6. Choose an action profile and adjust the project commands to match your build environment. Use the command field or saved favorites for other tasks.
7. For Android projects, tap **Get APK**. It checks for changes, tests, builds and downloads, and skips what is still valid. See [Get APK](docs/get-apk.md). If multiple artifacts are discovered, select the intended file; PocketDev remembers the selection for the project and verifies its SHA-256 before installation.

For interactive CLI tools, use the SSH terminal. The command runner opens an Input dialog for recognized prompts; a command that waits silently needs the terminal.

PocketDev 1.x is maintained through GitHub issues. Features described here reflect the development branch and may be newer than the latest published APK.

## GitHub and self-hosted Forgejo

GitHub is the initial default. In **More → Git hosting**, enter the shared Forgejo base URL
(e.g. `https://forge.example.org:3443/git`) and Git SSH port. Save, then reopen
the page to choose Forgejo as the default. An optional access token with the
`read:user` permission lets PocketDev check the sign-in. It is stored encrypted,
sent only to that instance and removed when the base URL changes. **Projects** lets you override it for
each import or edit. Existing projects keep their provider. Removing Forgejo
disables its links and clones until you configure it again. Changing the shared
URL changes all Forgejo links. Editing a project never changes an existing Git
remote. Check that the selected directory points to the intended repository.

- **Phone.** For private HTTPS, compare the public certificate’s SHA-256
  fingerprint with the administrator over a separate trusted channel, then
  paste the verified leaf or private CA in PEM format. Never paste a private key.
  PocketDev checks TLS on save and before handing a link to the browser. After
  rotation verify a replacement independently. HTTP requires explicit consent
  and exposes authentication and draft content to network observers.
- **Browser.** Use a browser that trusts the instance independently. Install
  the verified CA there if needed. Do not bypass warnings. Review the destination
  and redacted draft before opening it. The URL can appear in history and logs.
  Submit only in the browser.
- **Development server.** Clones use SSH on the Forgejo hostname. Verify the
  fingerprint with the administrator before adding the host to known_hosts
  (for example via `ssh -T -p 2222 git@forge.example.org`). For existing HTTPS
  checkouts configure Git separately on that server, for example
  `git config --global http.https://forge.example.org:3443/git/.sslCAInfo /path/to/verified-ca.pem`.
  Keep certificate verification enabled. The phone never changes Git's trust store.

Quick import accepts an owner/name or the corresponding web URL. It checks
`~/Projects/name` and refuses a different origin. Use Advanced for a separate
path if two repositories share a name.

## Command shell environment

Command fields, favorites and project actions start a fresh SSH session for each command. The SSH profile's **Login shell** option is enabled by default and runs each command through `bash -lc`, loading login environment configuration (typically `~/.profile`) and allowing tools in `~/.local/bin` to be found on later commands. Updating `PATH` with `source ~/.bashrc` in a single command does not persist to the next command. Put permanent PATH exports in `~/.profile` or another login-shell startup file. On Ubuntu, `.bashrc` may return immediately in non-interactive shells.

With **fish** as the shell for typed commands and the terminal, these run in fish on that server, which must have it installed. The actions of a project (Test, Build, Pull main, Update server) and PocketDev's own scripts stay in Bash. The account may have fish as its login shell in both cases.

Disable **Login shell** in the SSH profile to use the previous non-login execution behavior. The PTY terminal is an interactive shell and may load a different set of startup files. An exit code of 127 displays a PATH diagnostic hint. Login shells use Bash and require `bash` on the remote host.

## Command output

The output panel and **Copy** retain the latest 16,384 characters and at most 200
newline separators, in the order stdout/stderr chunks arrive. Earlier output is
explicitly marked as omitted. Display updates are batched while stream processing
and protocol/prompt detection run independently. Command completion and Stop/Ctrl-C
keep their existing command ownership.

This bounded display tail survives normal activity recreation; each tab's saved
output stays bounded. Complete generic command output is not archived by PocketDev.
Redirect it to a server-side file when you need a full log. Codex JSON jobs keep
their existing server-side logs.

## Build and test

Building PocketDev itself requires JDK 17 and Android SDK API 37. The checked-in Gradle wrapper avoids a global Gradle installation. Use an Android device or emulator to install and test the app.

```bash
./gradlew testDebugUnitTest assembleDebug
```

For the clean unsigned release path used for F-Droid readiness checks:

```bash
./gradlew clean testDebugUnitTest assembleRelease
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install it with:

```bash
adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk
```

## Releases

PocketDev uses Semantic Versioning with immutable `vMAJOR.MINOR.PATCH` Git tags and a monotonically increasing Android `versionCode`. See `RELEASING.md` for the release checklist and versioning rules.

## F-Droid

PocketDev is prepared for submission to the official F-Droid repository. Store metadata is kept under `fastlane/metadata/android/`, and `fdroid/de.fgna.pocketdev.yml` contains the packaging template for the external `fdroiddata` merge request. See `docs/fdroid.md` for the readiness checklist and submission workflow.

## Architecture

```text
Jetpack Compose UI
        |
PocketDev state / project model
        |
SSH execution + artifact/file-transfer abstractions
        |
SSHJ
        |
Existing development server
```

PocketDev deliberately uses direct SSH and does not require a custom server daemon. Project-specific commands and paths stay separate from the SSH transport layer.

## Security model

PocketDev assumes the SSH server is infrastructure you already control. It is not a service for exposing a development machine directly to the public internet.

- SSH host keys are pinned; host verification must not be disabled.
- Credentials and private keys must never be logged or committed.
- Stored authentication secrets use Android-side protected storage rather than ordinary plaintext preferences.
- Diagnostic flows remain reviewable; PocketDev does not silently upload source, diffs, credentials or arbitrary logs.
- APK installation requires the downloaded file to match the server-side SHA-256 digest.

## Documentation

- `AGENTS.md` — product/architecture guidance for repository work.
- `RELEASING.md` — public versioning and release process.
- `docs/README.md` — documentation index.
- `docs/apk-signing.md` — APK signing notes.
- `docs/fdroid.md` — F-Droid readiness and submission workflow.
- `docs/git-key-agent.md` — persistent Git SSH-agent behavior.
- [Action profiles](docs/action-profiles.md) — configure, reuse and customize project buttons.
- [SSH browser authentication](docs/ssh-browser-auth.md) — tunnel controls and Codex login.
- [Reaching your server while away](docs/remote-access.md) — WireGuard, Tailscale and the server address.
- [Command input](docs/command-input.md) — replies to running commands.
- [Codex CLI from PocketDev](docs/codex-remote-tmux.md) — tmux-backed remote agent runs that survive mobile SSH disconnects.
- `docs/user-testing-apk-installer.md` — APK installer test notes.

## License

Copyright (C) 2026 fgna

PocketDev is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version (**GPL-3.0-or-later**). It comes without any warranty. See `LICENSE`.
