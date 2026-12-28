# Common workflows

These steps describe the source version of the guide. Check the version notice before following them with an older published APK. PocketDev controls tools on your server; the repository, compiler and coding agents stay there.

## Issue to reviewed change to installed app

1. Create a GitHub or Forgejo issue with the intended result and acceptance criteria. The project's issue count opens the hosting site's list in your phone browser.
2. Open the project's **Terminal**. Check `git status --short --branch`, then deliberately create or select a task branch in the correct checkout. Keep existing edits safe.
3. Start your external coding agent there, for example `codex` or `claude`. Ask it to read the repository instructions, work on the issue, run the relevant tests and prepare a reviewable change. Review its proposed commands and changes. PocketDev supplies the terminal; the agent uses your server account and its own authentication.
4. Review the diff and pull request on the hosting site. For GitHub, sign `gh` in on the server first. Open **⋮ → Checks before merge** in PocketDev and select the PR or branch.
5. Run the required checks. They test the candidate merge in a separate checkout using the repository's rules. A stale result, failed check, missing review or branch protection prevents a GitHub merge. If a branch has no PR, **Create pull request** is offered after its checks pass.
6. Merge only after your review and the checks are satisfactory. Forgejo review/merge continues in its web interface; PocketDev's protected PR merge flow is for GitHub.
7. Return to the project. **Pull main** or **Get APK** gets the merged changes when safe. Get APK runs selected tests and Build, downloads the selected APK and compares its SHA-256 with the server's digest. Confirm installation in Android, then open the app.

See [Checks before merge](checks-before-merge.md) for exact-commit evidence and limits, and [Get APK](get-apk.md) for caching, reconnecting and multiple app modules. The broader [phone-first verified delivery outcome](https://github.com/fgna/pocketdev/issues/198) tracks further work; it is not a promise that every desired workflow is implemented.

## Work with Codex or Claude from the phone

1. Install the chosen CLI on your development server using its official instructions and check that it is available in your login shell.
2. Follow [Signing in Codex and Claude](agent-sign-in.md). Sign in on the server with the phone browser's link/code flow. Keep login codes and tokens out of issues and screenshots.
3. Open the project terminal, check the directory and branch, and start `codex` or `claude`. Use live typing for interactive menus; **Use text field** lets you compose a whole reply before sending it when supported.
4. Give one focused issue to the agent. Review its changes and test evidence before merging. An agent's success message alone is not proof of a successful test or build.
5. For a job that must survive losing the phone connection, start or attach a server-side tmux session, for example `tmux new -As weather-work`, then start the agent inside it. Detach with Ctrl-B then D and reattach with the same command. See the [durable Codex workflow](codex-remote-tmux.md) for logs and noninteractive jobs.

Reconnecting a PocketDev terminal starts a new shell; it does not resume a program from the lost shell. tmux does not survive a server reboot. [Nightshift](nightshift.md) is a separate, optional and experimental way to queue agent work.

## Fix a failed command and prepare an issue

1. Read the exit status and the final relevant output. Stop a command that still owns the execution with **Stop · Ctrl-C** if necessary.
2. Correct the command or server prerequisite and retry deliberately. Use [shell troubleshooting](shell-and-output.md) for missing tools and `PATH`.
3. If you need to report the problem, tap **Git Issue** after the failed command. Check the destination repository and edit the prepared title and diagnostics.
4. Review every field. Remove secrets and unrelated personal output. PocketDev does not silently submit the issue; open GitHub or Forgejo and submit it yourself in the browser.

Do not attach private source code, diffs, credentials or arbitrary logs to a public issue. See [troubleshooting](troubleshooting.md) for common failures.

## Transfer a file

1. Open **More → Files**. Choose the server and server folder independently of the current project.
2. Choose a phone folder with Android's folder picker and grant access. PocketDev remembers the folder permission; you do not need broad storage access.
3. Select the file in the source side and start the transfer to the other side. Follow progress and wait for success before using the destination file.
4. If the connection or folder permission fails, correct it and retry. See [Files](files.md) for the controls and limits.
