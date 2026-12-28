# Troubleshooting and FAQ

Check **More → About PocketDev** for the version/build you are using. The website's version notice identifies which source version its instructions describe.

## Cannot connect to the server

Check the address, SSH port and username under **More → Servers**, then test again. A timeout often means the server is asleep, a firewall blocks SSH, or the phone cannot reach the server's network. Start the VPN if needed; see [Remote access](remote-access.md). An authentication error means you reached SSH but the password or key was not accepted. Test the same account through a trusted SSH client and check the server logs.

A changed host fingerprint is different: verify the change through a trusted independent route before accepting a replacement. A server reinstall can change keys, but so can an unintended destination. Never turn verification off.

## Git works on a computer but not in PocketDev

Git runs as the SSH user on the development server. Set up that account's Git key through **More → Git hosting**, add its public key to the intended hosting account, then **Check**. Unlock the server's Git key again after a restart. A Git SSH key and the phone's SSH login key serve different connections. Issue and PR details also need `gh auth login` on that server. See [Git hosting](git-hosting.md) and [Git key](git-key-agent.md).

## Command not found, wrong folder, or Gradle fails

Check the displayed server, working directory and branch first. Action buttons start in the configured project directory; arbitrary commands use the remembered directory. Match the Test/Build commands to the repository layout, including an `android` subdirectory when required.

Check the server's JDK and Android SDK, executable permission on `gradlew`, and the [login shell and PATH](shell-and-output.md). For Android actions, PocketDev reports a missing SDK before Gradle starts. A custom command runs as written. See [action profiles](action-profiles.md).

## A command waits or the terminal disconnected

The command's **Input** dialog sends a line to that execution. Silent prompts and terminal menus may require the **Terminal**, with live input. Use hidden input for secrets; the remote program still decides whether it echoes them. Cancel dismisses an input dialog without stopping the command. **Stop · Ctrl-C** stops the execution it owns.

Terminal **Reconnect** starts a fresh shell in the remembered folder; use tmux for durable interactive work. Get APK has a separate reconnect flow for its server jobs while PocketDev remains running. Foreground protection helps ordinary app switching and screen-off, but force-stop, process death, reboot and server sleep have no general continuity guarantee. See [Command input](command-input.md) and [Get APK limits](get-apk.md#limits).

## Merge is unavailable

Read the reason in **Checks before merge**. Re-run checks if the PR or target branch changed; pass every required check and resolve a draft, missing review or repository protection on GitHub. Results apply only to their recorded commits and rules. Fork PRs are not offered. Forgejo uses the branch workflow and its own web interface. See [Checks before merge](checks-before-merge.md).

## APK download failed or hash differs

Get APK discovers the remote file, calculates its SHA-256, downloads a fresh local copy and compares its SHA-256 before offering installation. Transient SSH/SFTP failures can be retried with fresh connections. A digest mismatch is a failed retrieval, never permission to install the file anyway. Check that the build is no longer replacing the APK, select the intended artifact and retry from PocketDev. Read the failed stage before repeating tests/builds.

## Android refuses the APK

Confirm the selected module, Android version and installer message. Allow PocketDev to install apps when Android asks. An update signed by a different key cannot replace the installed app, and Android normally rejects a lower version code. Use a correctly signed newer APK when possible. Uninstalling first can remove the app's local data and configuration; do it only deliberately after considering that loss. A download or opened installer alone does not mean installation completed.

## Files cannot open the phone folder

Choose the folder again in Android's folder picker and grant access. The old permission may have been revoked or its storage removed. Check the chosen server and write permission for the destination directory. Transfers use the Files page's folders, not the current project's directory. See [Files](files.md).

## Nightshift does not start or its board is unavailable

Nightshift is optional and experimental. Read the missing prerequisite, login or capacity explanation in its Run card. The server needs Python 3.11, Git, authenticated `gh` and the selected agent CLI. If the board does not answer, the [Nightshift guide](nightshift.md#how-it-works) gives the user-service restart command. After updating PocketDev, use **Update Nightshift** when offered. Do not run a separate older installer over it.

## FAQ

### Does PocketDev run an AI agent on Android?

No. Codex, Claude and Nightshift run on your server. Their subscriptions and permissions belong to those tools. Ordinary PocketDev SSH work needs no AI subscription.

### Is Nightshift required?

No. Projects, commands, terminal, Get APK and Files work without it. It is disabled by default and remains experimental.

### Can I use non-Android projects or Forgejo?

Yes. Choose a General or Docker Compose action profile, or configure your own commands. Forgejo supports repository import and issue drafts; GitHub-specific PR merge and `gh` features have the limits described in [Git hosting](git-hosting.md) and [Checks before merge](checks-before-merge.md).

### Does PocketDev upload my project for diagnostics?

The Git Issue flow prepares a reviewable draft. You decide what to submit in the browser. Always review it; do not share credentials, private keys or unrelated source and logs.

### Where are downloads, release notes and planned work?

Use [GitHub Releases](https://github.com/fgna/pocketdev/releases) for published notes and attached APKs. A source guide marked unreleased is not a promise of an available APK. [GitHub issues](https://github.com/fgna/pocketdev/issues) track planned work separately from the available implementation.
