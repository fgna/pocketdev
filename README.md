# PocketDev

PocketDev is a mobile-first Android control surface for a remote development server. It is designed for common development workflows from a phone without trying to turn the phone into a full IDE.

PocketDev connects directly to an existing development machine over SSH. It can manage multiple projects, run remote commands with streaming output, keep long-running work alive in the background, retrieve and install APK artifacts, transfer files between phone and server, and prepare a reviewable GitHub or Forgejo issue draft from failed commands.

<p align="center">
  <img src="docs/assets/pocketdev.webp" alt="PocketDev Android app showing project controls and remote build output" width="420">
</p>

## Why PocketDev

PocketDev is useful when the real development environment already lives on a workstation or server, but you want to handle routine development loops from a phone: pull, test, build, inspect failures, retrieve an APK, move a file, or stop a command without opening a laptop or using a general-purpose mobile SSH client.

The project deliberately stays a control surface rather than becoming a miniature IDE. Source editing and heavy development tooling remain on the remote machine.

## Current state

PocketDev 1.x is functionally complete for its intended core workflow and is maintained through issues found during normal use. Future work is tracked through GitHub issues.

## Main capabilities

- pinned-host SSH connection with stored credentials;
- multiple saved remote projects and fast project switching;
- remembered working directory and current Git branch display;
- predefined Pull / Test / Build actions plus arbitrary multi-line commands;
- reusable Android, Docker Compose and custom action profiles with editable, sortable project buttons;
- streaming stdout/stderr, exit status, Copy, Stop/Ctrl-C and interactive sudo handling;
- an Input dialog for replies to running commands, with optional hidden input;
- persistent remote `ssh-agent` support for Git SSH keys;
- opt-in loopback-only SSH TCP forwarding for remote CLI browser authentication;
- automatic project bootstrap for missing remote folders;
- SHA-256-verified APK retrieval and Android package installation;
- retry and foreground keep-alive protection for APK/file transfers;
- project-independent Files page with selectable phone/server transfer directories and two-way multi-file transfer;
- reviewable `Git Issue` diagnostic flow after failed commands.

## Requirements

- JDK 17
- Android SDK with API 37 available
- Android device or emulator for installation/device testing

The Gradle wrapper is checked into the repository, so no global Gradle installation is required.

## GitHub and self-hosted Forgejo

GitHub is the initial default. In **Settings**, enter the shared Forgejo base URL
(e.g. `https://forge.example.org:3443/git`) and Git SSH port. Save, then reopen
Settings to choose Forgejo as the default. **Projects** lets you override it for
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

For device acceptance of #149, run bounded synthetic output first, for example:

```bash
python3 -u - <<'PY'
import sys, time
for i in range(4096):
    print(f"synthetic stdout {i}: " + "x" * 256)
    if i % 16 == 0:
        print(f"synthetic stderr {i}", file=sys.stderr, flush=True)
print('{"synthetic":"' + 'x' * 1048576 + '"}', flush=True)
for i in range(60):
    print(f"synthetic cancellable {i}", flush=True)
    time.sleep(1)
PY
```

Verify truncation, tab switching and a responsive **Stop · Ctrl-C** during the
timed phase. Separately run `read -r -p 'Enter reply: ' reply; printf '%s\n' "$reply"`
for ordinary input, plus the existing sudo flow. After merge, record device/model,
Android version, app revision, PR/build evidence and the observed results in
[acceptance register #141](https://github.com/fgna/pocketdev/issues/141). Only then
repeat the original read-only diagnostic if needed; do not share its contents or
credentials.

## Build and test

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
- [SSH browser authentication](docs/ssh-browser-auth.md) — tunnel controls, Codex login and physical-device acceptance.
- [Command input](docs/command-input.md) — replies to running commands and device acceptance checks.
- [Codex CLI from PocketDev](docs/codex-remote-tmux.md) — tmux-backed remote agent runs that survive mobile SSH disconnects.
- `docs/user-testing-apk-installer.md` — APK installer test notes.

## License

PocketDev is licensed under **GPL-3.0-or-later**. See `LICENSE`.
