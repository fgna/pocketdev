# PocketDev documentation

The [README](../README.md) gives the overview and shows the way [from an issue to verified delivery](../README.md#from-issue-to-verified-delivery). The guides below explain the single steps.

These Markdown files are the shared help source: PocketDev's **About → Help and workflows** opens this index, and the static product/help site is generated from the same guides. This branch describes development source; check the website's version notice or the installed version under **More → About PocketDev** against the published release notes.

Start with [installation, SSH host verification and projects](getting-started.md), follow the [common workflows](workflows.md), or open [troubleshooting and FAQ](troubleshooting.md).

## Using PocketDev

| Topic | |
|---|---|
| [Overview](overview.md) | Which projects need something, and what their status means |
| [Get APK](get-apk.md) | Check, test, build, download and install in one tap |
| [Command input](command-input.md) | Terminal, keyboard and replies to running commands |
| [Command favorites](command-favorites.md) | Commands you use often |
| [Action profiles](action-profiles.md) | The buttons of a project |
| [Servers](servers.md) | Several SSH servers |
| [Files](files.md) | Transfer files between a server folder and an Android folder |
| [Shell and output](shell-and-output.md) | Login shell, fish, `PATH` and how much output is kept |
| [Reaching your server while away](remote-access.md) | VPN and server address |
| [GitHub and Forgejo](git-hosting.md) | SSH keys for GitHub, and a self-hosted Forgejo |
| [Git key](git-key-agent.md) | Unlock the Git SSH key on the server |
| [Signing in Codex and Claude](agent-sign-in.md) | With a link and a code |

## Tests and coding agents

| Topic | |
|---|---|
| [Checks before merge](checks-before-merge.md) | Merge a pull request only with proof for its commits |
| [Owner checks](owner-checks.md) | Go through acceptance issues on the phone |
| [Emulator tests](emulator-tests.md) | Run Android emulator tests, also those of PocketDev |
| [Nightshift](nightshift.md) | Follow and control coding agents (optional) |
| [Progress of Codex jobs](codex-progress.md) | What `codex exec --json` shows |
| [Codex over SSH with tmux](codex-remote-tmux.md) | Long jobs that survive a lost connection |

## Releasing

| Topic | |
|---|---|
| [Releasing](../RELEASING.md) | Versions and the release checklist |
| [Release signing](release-signing.md) | The release key and reproducible builds |
| [Debug signing](apk-signing.md) | One debug key for all build machines |
| [F-Droid](fdroid.md) | Submission to F-Droid |
| [Website synchronization](site/README.md) | Shared source, local preview and mandatory release gate |

Planned work is tracked in [GitHub issues](https://github.com/fgna/pocketdev/issues).
