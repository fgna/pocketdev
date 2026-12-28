# Your development server. Your phone. Your next change.

**PocketDev is a Git-native Android control panel for AI-assisted software development.**

Move from an issue to a branch, an external coding agent, review, tests and a verified APK. Your code and tools stay on your existing development server. PocketDev connects directly over SSH.

[Start with installation and SSH setup](help/getting-started.html) · [Browse the help](help/index.html)

## Keep delivery practical from a phone

- **Know where you are.** Saved projects keep their server, working directory, branch and commands together.
- **Run and see the result.** Test, build and run commands with streaming output and an exit status. Use the SSH terminal for interactive tools.
- **Work with external agents.** Use Codex or Claude on your server with your own account. Review their changes on your Git host.
- **Retrieve and install.** Download Android builds over SSH, verify their SHA-256 against the server's digest and confirm installation on Android.
- **Move files both ways.** Use a separate Files page with a server folder and an Android folder you choose.

The linked source guide also covers the current development workflow for project overview, checks before merge and optional Nightshift. Check its version notice against your installed APK. The [verified delivery outcome](https://github.com/fgna/pocketdev/issues/198) tracks further improvements separately.

## See the workflow

<div class="screenshots">
<figure>
<a href="assets/site-overview.png"><img src="assets/site-overview.png" width="1078" height="2257" loading="lazy" alt="Current PocketDev overview with synthetic projects: Get APK for trail-map and weather, an unreachable example project, and three projects already up to date."></a>
<figcaption>Build and install the projects that need it. Open the screenshot at full size.</figcaption>
</figure>
<figure>
<a href="assets/site-branches.png"><img src="assets/site-branches.png" width="1078" height="2257" loading="lazy" alt="Current PocketDev overview with synthetic branches: Check branch for trail-map, Push branch for weather, Pull main for notes, and a conflict in the example radio project."></a>
<figcaption>Follow a branch through checks, push and merge. Open the screenshot at full size.</figcaption>
</figure>
</div>

Screenshots are rendered from the current source with synthetic test data. All project names and states are examples; no personal server, repository or credentials are shown.

## From issue to installed app

1. **Define the issue.** Record the goal and acceptance criteria on GitHub or Forgejo.
2. **Implement on a branch.** Open a project terminal and run your external agent on the development server. Use tmux for a durable interactive session.
3. **Review and verify.** Review the pull request and run the repository's tests. The source guide explains checks of the candidate merge and GitHub's protected merge flow.
4. **Merge deliberately.** Keep the final decision and repository protections in your workflow.
5. **Build, verify and install.** Get the merged Android build, verify the downloaded APK and confirm the installer on the phone.

[Follow the complete workflow](help/workflows.html)

## What you need

Android 8.0 or later, a reachable SSH server and the development tools your projects use. GitHub PR features need an authenticated `gh` on that server; coding agents need their own installation and account. Ordinary SSH work needs no AI subscription. Non-Android projects can use their own action profiles.

SSH host-key verification stays enabled. Confirm a new fingerprint through a separate trusted channel. Diagnostic issues are drafts you review before sharing. [Set up a trusted connection](help/getting-started.html#verify-the-ssh-host-and-sign-in)

## Optional Nightshift — experimental

Nightshift lets agents on your server work through queued issues. PocketDev can install, update and control its board. It is disabled by default, remains experimental and is not required for projects, terminal, builds or Files. PocketDev runs no coding agent on Android. [Nightshift setup and operation](help/nightshift.html)

## Help when you need it

[Installation and projects](help/getting-started.html) · [Common workflows](help/workflows.html) · [Terminal](help/command-input.html) · [Get APK](help/get-apk.html) · [Files](help/files.html) · [Troubleshooting and FAQ](help/troubleshooting.html)

PocketDev is free software under GPL-3.0-or-later. [Source code](https://github.com/fgna/pocketdev) · [Report a problem](https://github.com/fgna/pocketdev/issues)
