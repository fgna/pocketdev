# Your development server. Your phone. Your next change.

**PocketDev is a Git-native Android control panel for AI-assisted software development.**

Move from an issue to a branch, an external coding agent, review, tests and a verified APK. Your code and tools stay on your existing development server. PocketDev connects directly over SSH.

[Start with installation and SSH setup](help/getting-started.html) · [Browse the help](help/index.html)

## Keep delivery practical from a phone

- **Know where you are.** Saved projects keep their server, working directory, branch and commands together.
- **Run and see the result.** Test, build and run commands with streaming output and an exit status. Use the SSH terminal for interactive tools.
- **Work with external agents.** Use Codex or Claude on your server with your own account. Review their changes on your Git host.
- **Retrieve and install.** Download Android builds over SSH, verify their SHA-256 against the server's digest and confirm installation on Android.
- **Move files both ways.** Exchange files between a folder on the server and one on the phone, also by sharing or drag and drop.
- **Look at your website.** Open a page from the server in the phone's browser without publishing it.

## See the workflow

<div class="screenshots">
<figure>
<a href="assets/1.png"><img src="assets/1.png" width="1078" height="2152" loading="lazy" alt="PocketDev overview: weather-app has new commits and recipe-box an app that is not installed yet, both offer Get APK. home-server has diverged from its main branch."></a>
<figcaption>The overview shows which projects need something.</figcaption>
</figure>
<figure>
<a href="assets/2.png"><img src="assets/2.png" width="1078" height="2152" loading="lazy" alt="Workspace of weather-app: the tests have passed. Below are the buttons Get APK, Pull main and Git status and the command field."></a>
<figcaption>Each project has its buttons and the output of its commands.</figcaption>
</figure>
<figure>
<a href="assets/3.png"><img src="assets/3.png" width="1078" height="2152" loading="lazy" alt="SSH terminal in the folder of weather-app with the last three commits and keys such as Ctrl-C and Tab."></a>
<figcaption>A terminal for everything else, also for coding agents.</figcaption>
</figure>
</div>

All projects, servers and results in the pictures are examples.

## From issue to installed app

1. **Define the issue.** Record the goal and acceptance criteria on GitHub or Forgejo.
2. **Implement on a branch.** Open a project terminal and run your external agent on the development server. Use tmux for a durable interactive session.
3. **Review and verify.** Review the pull request and run the repository's tests. PocketDev checks exactly what the merge would result in.
4. **Merge deliberately.** Keep the final decision and repository protections in your workflow.
5. **Build, verify and install.** Get the merged Android build, verify the downloaded APK and confirm the installer on the phone.

[Follow the complete workflow](help/workflows.html)

## What you need

Android 8.0 or later, a reachable SSH server and the development tools your projects use. GitHub PR features need an authenticated `gh` on that server; coding agents need their own installation and account. Ordinary SSH work needs no AI subscription. Non-Android projects can use their own action profiles.

SSH host-key verification stays enabled. Confirm a new fingerprint through a separate trusted channel. Diagnostic issues are drafts you review before sharing. [Set up a trusted connection](help/getting-started.html#verify-the-ssh-host-and-sign-in)

## Optional Nightshift — experimental

Nightshift lets agents on your server work through queued issues. PocketDev can install, update and control its board. It is disabled by default, remains experimental and is not required for projects, terminal, builds or Files. PocketDev runs no coding agent on Android. [Nightshift setup and operation](help/nightshift.html)

## Help when you need it

[Installation and projects](help/getting-started.html) · [Common workflows](help/workflows.html) · [Terminal](help/command-input.html) · [Get APK](help/get-apk.html) · [Files](help/file-exchange.html) · [Troubleshooting and FAQ](help/troubleshooting.html)

PocketDev is free software under GPL-3.0-or-later. [Source code](https://github.com/fgna/pocketdev) · [Report a problem](https://github.com/fgna/pocketdev/issues)
