# Progress of Codex jobs

If a command contains `codex exec --json`, PocketDev shows its progress in readable form: what Codex does, how long it has been running and when it last sent something. Silence does not prove that a job is stuck. Other commands look as usual.

- The original JSON lines and error messages stay in the command output.
- PocketDev shows the path of the complete log on the server, below `~/.local/state/pocketdev/jobs/`. Only your account can read it.
- Every tab has its own job, timer, log and **Stop**.
- If Android ends PocketDev, a job that was running is shown as interrupted. Its log is still there.

For jobs that must survive a lost connection, see [Codex over SSH with tmux](codex-remote-tmux.md).
