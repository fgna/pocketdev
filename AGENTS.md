# PocketDev repository guidance

## Product purpose

PocketDev is a Git-native, mobile-first workflow tool for AI-assisted software development. From an Android phone it controls Git-based delivery, external coding agents and verification on an existing development server. Keep the way from an issue over branch, agent, review, tests and merge to the installed app practical from a phone, without becoming a desktop IDE or embedding a coding agent.

The app connects directly over SSH, manages saved remote projects, runs commands with streaming output, retrieves and installs APKs, transfers files, and prepares reviewable GitHub issue diagnostics after failures.

## Current product state

PocketDev 1.x has completed its original end-to-end milestone. The next product milestone is phone-first verified delivery (issue #198). Concrete work remains tracked through GitHub issues; distinguish shipped capabilities from roadmap work.

Current accepted capabilities include:

- pinned-host SSH profile and protected secret storage;
- multiple project configurations and project switching;
- remembered remote working directory and current Git branch display;
- predefined Pull / Test / Build actions and arbitrary multi-line commands;
- streaming stdout/stderr and exit status;
- Stop/Ctrl-C and interactive sudo support;
- persistent remote `ssh-agent` integration for GitHub SSH keys;
- missing-project bootstrap/clone flow;
- SHA-256-verified APK retrieval and PackageInstaller flow;
- foreground protection for long-running commands and transfers;
- APK retrieval retry after transient SSH/SFTP failures;
- project-independent two-way Files transfer page;
- reviewable `Git Issue` diagnostic flow for failed commands;
- optional and experimental Nightshift: it lets coding agents on the server work through issues. PocketDev installs it, updates it and shows and controls its board. PocketDev itself runs no agents.

## Architecture

Keep the architecture direct and testable:

```text
Jetpack Compose UI
        |
ViewModel / project and execution state
        |
SSH, artifact and file-transfer abstractions
        |
SSHJ
        |
Existing development server
```

Do not introduce a required server daemon unless a concrete limitation of direct SSH justifies it.

`server/nightshift` holds the optional server part in Python, with [its own rules](server/nightshift/AGENTS.md). It is packed into the app as plain files and belongs to the same version. Everything else in PocketDev must work without it.

UI code should not own SSH implementation details. Project configuration should remain separate from transport code so non-Android remote projects can still be controlled.

## UX principles

PocketDev is a task-oriented mobile control panel. Preserve these priorities:

- minimize keyboard use;
- keep common actions one tap away;
- make project identity, branch and working directory clear;
- keep command output readable on a narrow display;
- preserve command state across normal interruptions;
- make failure actions obvious without overwhelming successful runs;
- follow the dark cockpit principle: when everything is in order, nothing stands out. The accent color belongs to the one action that makes sense now in a project (the overview shows it for every project that needs one), the error color to real problems. Use `SuggestedButton` and `QuietButton`; do not color what is merely available, selected or passed;
- keep destructive actions explicit;
- use symmetric, predictable UI patterns where two concepts are equivalent (for example server/phone transfer directories).

The arbitrary command field is an important power-user surface, but the app should not drift into being a full terminal emulator or source editor.

## SSH and background execution

Security and execution reliability are non-negotiable:

- never disable host-key verification;
- use the persisted pinned host fingerprint;
- never log secrets or put passphrases into command lines;
- keep Git SSH passphrases ephemeral and send them only through command stdin;
- preserve exact command IDs for cancellation;
- foreground-service notifications must correspond to real active work;
- Stop actions must not claim to cancel work they do not own;
- transfers and long-running commands should survive ordinary app switching/screen-off when Android permits it.

Do not claim guarantees across force-stop, reboot or process death unless specifically implemented and tested.

## APK handling

APK retrieval must keep the integrity chain intact:

1. discover the remote APK;
2. calculate the remote SHA-256;
3. download to a fresh local file;
4. calculate and compare the local SHA-256;
5. only then hand the verified APK to Android's installer.

Transient SSH/SFTP failures may be retried with fresh connections, but retries must never bypass integrity verification.

## File transfer

The Files page is project-independent. It uses the same trusted SSH profile but its own transfer directories.

- server transfer path is configurable;
- Android folder access uses the Storage Access Framework and persisted URI permission;
- do not request broad storage permissions merely for convenience;
- transfers should expose progress and clear success/error state;
- filenames and remote paths must remain safely handled/quoted.

## GitHub diagnostics

`Git Issue` means preparing a reviewable issue flow, not silently publishing data. Diagnostic content must avoid credentials, private keys, environment secrets and arbitrary source/diff uploads.

The user should be able to see what is being shared before leaving PocketDev for GitHub.

## Repository workflow

Use GitHub issues for concrete backlog work, and create the issue before the work starts. Keep focused branches and PRs.

Tests verify, the owner validates. Required checks must be green before a merge, and then the implementation issue is closed. Only a big new feature asks the owner one question, whether it meets the intended use: as the only `- [ ]` line under `## Owner question` in the description of its pull request, see [Owner checks](docs/owner-checks.md). Open issues are only work that someone can do. Do not create or reopen an issue to collect questions, outcomes or checks. An approval or action that work needs from the owner stays in its open issue as an explicit blocker. The owner gets no device checklists and no regression checks; a missing test is work for the author of the change. If code, security, tests or a required review remain unresolved, the implementation issue stays open.

This repository is public. Do not name or link private repositories, hosts, accounts or paths in code, tests, documents or pictures. Use sample names such as `example/weather-app`.

Before claiming a build succeeded, use an actual build result. Do not infer CI/build success from code inspection.

Many small tests, few large ones. While you work, run only the tests that fit the change. GitHub runs all of them once before the merge, so do not repeat the complete run on the development server. Only the [emulator tests](docs/emulator-tests.md) wait until a release.

```bash
bash scripts/test-changed.sh          # the unit tests that fit the change, all of them in doubt
./gradlew assembleDebug
adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk
```

Keep the tests few and fast:

- Test at the lowest level that shows the behaviour. Rules, parsing and generated commands need no screen and no SSH server.
- Extend or adjust an existing test before you add one. Start a whole screen or an SSH server only for what cannot be seen without it, and check one flow there, not every special case.
- A fixed bug gets one test that fails without the fix.
- Never remove a test of host keys, secrets, the APK integrity chain or Stop without one that covers the same.

For changes in `server/nightshift`, run `python -m pytest` there. `NightshiftTest` installs the real files, so changes of the installation or of the board need both.

When repository changes are documentation-only, device validation is generally unnecessary, but syntax/build-affecting maintenance still needs an appropriate local check.

## Non-goals

Unless a new issue explicitly establishes the need, avoid expanding PocketDev into:

- a full source-code editor or desktop IDE replacement;
- an embedded AI coding agent;
- a general-purpose CI/CD platform;
- a full Git GUI;
- a mandatory custom remote daemon;
- multi-user/team administration;
- complex deployment orchestration.

Keep new work tied to demonstrated friction in the existing phone-to-development-server workflow.
