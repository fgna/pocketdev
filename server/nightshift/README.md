# Nightshift

Nightshift works through labelled GitHub issues and pull requests while you sleep. Each item ends as a merge or with one comment that names the reason it stopped.

It is the optional and still experimental server part of [PocketDev](../../README.md). PocketDev installs, shows and controls it, but works fully without it.

## How it works

You queue an issue or pull request on the board, or add the label `nightshift` in the GitHub app. For each item, Nightshift on your host then does the following:

1. **One agent** does the whole task in its own Git worktree. It plans a large task itself and works in steps, and if useful tests are missing, it writes them too. An issue needs no preparation for this. Nightshift pushes the result and opens a pull request.
2. **Your tests** run on the exact commit, in a clean worktree: one command, or [those that fit the change](#tests-that-fit-the-change).
3. **A different agent**, or the same one in a separate call if you allow it, reviews that commit once. Only serious problems block: the core of the task is missing, normal use fails, data is lost, security suffers, a test was removed or made useless, or no test covers the core of the change. Everything smaller becomes a note on the pull request.
4. If the tests fail, the agent works on them **until they are green**. It stops if two corrections in a row leave the same failure, or after five. For what the review finds, it gets **at most two corrections**. A correction continues the earlier session of the agent, so the project is not read again. Every correction is tested and reviewed again. That review concentrates on the open problems and the correction.
5. Nightshift **merges**, or it comments with one reason and changes the label to `nightshift-stopped`.

A pull request that is already finished goes straight to step 2. If `main` changed in the meantime, Nightshift merges it in and repeats steps 2 and 3.

If a task needs a decision only you can make, the agent stops with a question instead of guessing. To try a stopped item again, comment if you want to add something, and set the label `nightshift` again.

## Setup

You need Python 3.11+, `git`, and logged-in `gh`, `claude` and `codex`. On Linux, Claude's sandbox also needs `bubblewrap` and `socat`, and a host that allows user namespaces. Nightshift tries this before every run: if it says that Claude cannot run commands, agents still work, but cannot compile or test anything themselves.

In PocketDev, turn on **More → Nightshift**, tap **Install Nightshift** and choose the repositories. PocketDev brings the files along, checks them after the transfer and names what is still missing on the server. **Update Nightshift** appears when PocketDev brings another version. Without PocketDev, do the same from a checkout:

```bash
python3 server/nightshift/setup/nightshift-setup/install.py server/nightshift/src
nightshift add owner/name
```

| What | Where |
| --- | --- |
| Program, one folder for each version | `~/.local/lib/nightshift` |
| Command | `~/.local/bin/nightshift` |
| Service of the board | `nightshift-board` in your own systemd services |
| Settings | `~/.config/nightshift/config.toml` |
| Clones, logs and results | `~/.local/share/nightshift` |

An update changes nothing while a run is active. If the new version does not work or its board does not answer, the version before comes back. An installation from before Nightshift became part of PocketDev is taken over with its settings, queue and results; its old folder stays and can be deleted.

To remove Nightshift, run `systemctl --user disable --now nightshift-board` and delete these files.

The test command is detected for Android, Node and Python projects; otherwise add it as a second argument of `nightshift add`. Finished items are merged automatically. If you want to merge yourself, for example because a merge publishes something at once, turn this off in PocketDev under **More → Projects** or with `nightshift automerge owner/name off`. It also applies to a run that is active.

| Command | Purpose |
| --- | --- |
| `nightshift add owner/name` | Add another repository, optionally with `'TEST COMMAND'`, and with `--no-merge` to merge there yourself |
| `nightshift automerge owner/name off` | Leave the merge of finished items to you; `on` is the default |
| `nightshift remove owner/name` | Stop working on a repository. Its issues and branches stay |
| `nightshift test` | Run setup and tests on the default branch, without an agent or quota |
| `nightshift check` | Check tools, Git identity and repository access |
| `nightshift list` | Show the queue |
| `nightshift run` | Work through the queue once |
| `nightshift board` | Serve the board; `--url` prints its private link |
| `nightshift quota` | What is left of each subscription |
| `nightshift report --since 2027-01-01` | Merge rate, the reason for every item that was not merged, notes on merged ones, and the tokens for implementation, corrections and reviews. Input that comes from the cache is not counted |

[config.example.toml](config.example.toml) explains all settings. Run `nightshift test` once before the first real run: if the tests fail there, no agent can succeed.

## Issues solved another way

Nightshift skips closed issues in the queue. It also looks before each correction, each review and the merge. If the issue was closed meanwhile, it ends the work without a merge. A pull request it has already opened stays open, with a comment.

## The next item during the tests

While the tests of an item run, an agent already implements the next one in the queue that fits. It skips an issue that names the current item, because it probably builds on it. This one is tested only when the current item is done. It first takes in what was merged meanwhile, so it is tested and reviewed once. If both are from the same repository and change the same lines, the agent has to solve the conflict, which costs one more call. So alternate between repositories in the queue, or write `Depends on #12` into an issue that builds on another one.

Before each item, Nightshift requires at least 1 GiB free where temporary files, worktrees and its data live. If space is too low, the run ends with the folder and remaining space; items stay queued. An agent error with too little space also ends the run without a GitHub comment or stopped label. Unfinished work is saved to its branch when possible, and its local worktree is kept. Agents and tests share an item-owned temporary folder (`TMPDIR` and Java’s `java.io.tmpdir`), which is removed when the item ends, including after Stop. Nightshift deletes no other files to make room.

Tests and an agent at the same time need more memory. If Linux ends the tests for lack of it, they are repeated after the agent has finished, and this run works on one item at a time from then on.

**Stop after this PR**, in PocketDev or on the board, finishes the current item with its normal tests, independent review and merge gates. A blocked or failed item ends normally without waiting beyond the configured merge timeout. Nothing else is claimed after the request; an overlapping writer that already started saves its work and stays queued. With no current item, the run ends immediately, including while waiting for capacity. The board remembers **Stopping after current PR** after a refresh or reconnect. You can cancel the request until the runner commits to ending at the item boundary, or use **Stop** to interrupt immediately. The planned stop is recorded as the run's end reason, separately from item failures. Remaining queue labels, logs and PRs stay intact. Like Stop, it pauses starts with spare capacity for twelve hours; an explicitly started new run clears the request.

## Tests that fit the change

A repository can say itself which tests belong to which files. Put `.pocketdev/checks.json` on the default branch. PocketDev reads the same file:

```json
{
  "version": 1,
  "setup": "npm ci",
  "lowRisk": ["docs/**", "*.md"],
  "risky": ["package-lock.json"],
  "checks": [
    {"id": "unit", "name": "Unit tests", "command": "npm test"},
    {"id": "browser", "name": "Browser tests", "command": "bash scripts/test-ui.sh", "paths": ["web/**"]}
  ]
}
```

A check without `paths` runs for every change. If only `lowRisk` files change, no test runs. If a `risky` file or the rules change, every check runs. `*` stays in a folder, `**` crosses folders, and a pattern without `/` fits in any folder. These checks replace `test` from the configuration, and `setup` replaces its `setup`. Without the file nothing changes.

Tests can also be split: the fitting ones here, all of them on GitHub. PocketDev does that with `scripts/test-changed.sh`. If a check then fails on GitHub, but not on the default branch, the agent gets its log and corrects it, at most `corrections` times. Nightshift waits up to `merge_wait_minutes` (20) for GitHub. Without GitHub Actions, let the checks run every test.

Only one thing blocks: **a check fails because of the change.** The agent then corrects it, and the remaining checks wait until that is done. Before a merge, every fitting check has run on the exact commit. Everything else is merged and named in the merge comment and in `nightshift report`:

| What happens | Result |
| --- | --- |
| A check fails, then passes when repeated | merged with a note |
| A check fails on the default branch too, or cannot run on this machine | merged with a warning if another check passed. Failures that only the change has go back to the agent |
| The change edits the rules or a `.sh` script that a check starts | tested with the version from the default branch, then merged with a note |
| The reviewer finds something small, such as a rare edge case or a missing test for a detail | merged with a note |
| The rules cannot be read | the configured `test` runs, with a note |

If something is left that only you can do, such as registering the app with a service, Nightshift merges anyway. The step is in a comment of the pull request, and the merged item gets the label `nightshift-left`, so that PocketDev shows it on the Nightshift page until you tap **Done**. No issue is created for it. An older issue `Acceptance: steps left for you` stays as it is; close it once its steps are done.

If no check can pass on the default branch either, the item stops as before, because nothing would have been tested. `nightshift test` runs every check on the default branch and shows this beforehand.

To tell new failures from old ones, Nightshift compares the lines in which Gradle, pytest, Playwright, Jest, Go and similar tools name a failed test. If a tool names none, a check that is red on the default branch says nothing about the change. Keep the default branch green on this host, or the warning ⚠ in the merge comment and on the board stays.

### Agents and subscriptions

Claude, Codex, a local model and one OpenRouter model can implement or review. Choose them on the board, or leave both roles on **Automatic**. Nightshift then decides before every item:

- The subscription with the most to spare of its week implements, because that uses far more than a review. Spare means what is left compared to the time until the weekly reset, so capacity that would expire is used first. The 5-hour window only decides whether an item fits now.
- `reserve` (10 %) of each 5-hour and weekly window stays free for your own work. An item that has already started may use it. On the last day before the weekly reset, the reserve of the week shrinks to zero, because it would expire. That of the 5-hour window stays.
- An item starts only if what earlier ones took also fits: the median of the last merged items with the same agent and `effort:` label. If the next one does not fit, another queued one that does goes first. With 75 % left, any item may start. `nightshift quota` shows what an item takes.
- If a limit is hit, other allowed agents take over. If there are none, the run waits for the reset, provided it comes before `max_hours` is over. Otherwise the items stay queued.
- If Linux ends tests because the server runs out of memory, they run once more after a minute, without asking an agent. If that happens again, only this item stops.
- If a run ends although something is queued, the board and PocketDev say why.

Codex reports its limits on request. Claude reports them with each answer, so what the board shows for Claude is from its last call. What an agent uses on the next item during the tests is counted for the current one.

The reported time of the weekly reset can be wrong, for example after you have used a limit reset. In PocketDev, under **More > Nightshift**, you can set weekday and time for each subscription. Your time then counts everywhere, in the time zone of your phone, also when the clocks change. What is used still comes from the subscription. Nightshift never uses a limit reset itself.

To keep working while the other subscription is empty, an agent may review its own work, with another model or with the same one:

```toml
[claude]
model = "opus"
review_model = "sonnet"

[codex]
review_model = "same"    # its `model`, also if that is empty and means the default
```

PocketDev sets the same under **More → Nightshift** and lists the models Codex names. A model chosen there counts instead of the one in the file. This happens only if no other subscription is free. It comes before OpenRouter. Models of one provider tend to miss the same mistakes, and the same model even more so. It is a weaker check. The review is always a separate call that may only read and does not know the conversation of the writer.

The model can also fit the task. The label `effort: instant`, `effort: medium` or `effort: high` of the issue then decides who writes:

```toml
[claude]
models = { instant = "haiku", medium = "sonnet", high = "opus" }
```

If a correction does not help, the next one uses the stronger model. Without a label, `model` counts. If an effort is missing here, the next higher one is used. PocketDev sets these models under **More → Nightshift** too. `nightshift report` shows for each model how many items were merged, how many corrections they needed and about how much of the weekly limit they took. Your own use at the same time is included in that. It also compares the weeks, so you can see whether items become cheaper. PocketDev shows the same on its Nightshift page.

### Qwen on llama.cpp

Install [OpenCode](https://opencode.ai) on the development server and put it on the Nightshift service's PATH.
Start a tool-capable Qwen GGUF with its matching chat template, for example:

```sh
llama-server -m "$QWEN_GGUF" --alias qwen --host 127.0.0.1 --port 8080 --jinja
```

Edit the existing section of `~/.config/nightshift/config.toml` on that server. Use your actual port and alias.
Only a loopback URL is accepted. Do not put credentials in the URL. No separate OpenCode provider file is required.

```toml
[local]
llama_url = "http://127.0.0.1:8080/v1"
model = "qwen"
```

Run `nightshift check-local`. It asks OpenCode to read a random value from a temporary file with no project attached.
If this fails, check the alias, server and tool template. After it passes, restart the idle board with
`systemctl --user restart nightshift-board` and refresh PocketDev.

Leave the automatic role lists unchanged. In **Nightshift**, expand the roles, choose **OpenCode (local)** to
implement and explicitly choose a different reviewer. That review uses the selected provider's quota.
The selection applies to the whole queue and persists. For a first run, leave just one small issue queued,
disable scheduled starts and use `merge = false` for that repository before restarting the board.
Tap **Start now**, follow the status and use **Stop run** to cancel. Inspect the PR and checks.
If the local agent fails, choose another writer explicitly before requeuing. Restore the previous roles
and schedule when finished. Nightshift runs the repository tests separately from the model.

### Other OpenCode providers

A local model, for example Qwen in Ollama, also runs through [opencode](https://opencode.ai). Define its provider in `~/.config/opencode/opencode.json` and set its name:

```toml
reviewer = ["codex", "claude", "local"]   # in the first lines of the file

[local]
model = "ollama/qwen3.6:35b-a3b"
```

In automatic mode it is used only where you list it and no subscription is free, but before OpenRouter.

OpenRouter needs [opencode](https://opencode.ai) (`npm i -g opencode-ai`), one `opencode auth login` and a `model` under `[openrouter]`. It costs money per use: `max_usd` limits a run, and a credit limit on the key in OpenRouter is a good second barrier. In automatic mode it is used only if you add it to `implementer` or `reviewer`, and only when no subscription is free. Models that run through opencode get no shell, so they cannot run tests themselves.

### The board

The board shows all open issues and pull requests of the configured repositories in five columns: **Open**, **Queued**, **Running**, **Needs you** and **Merged**. One tap does the rest:

- **Queue** an item at the bottom, move it one place with the quiet up/down arrows, or remove it. Arrows use the whole queue, including repositories hidden by a filter, and leave running items alone. An open issue says if it lacks acceptance criteria, because an agent then often comes back with a question. The same goes for an issue that says "Depends on #17" while #17 is open. You can queue it anyway. Acceptance issues, goals and outcomes, such as `Acceptance: …` or `[Outcome] …`, are for you. Items queued during a run are still included.
- **Start now** and **Stop**, or a fixed time for a run **every night**. This is off until you set it. The host must be on at that time.
- **Start before capacity expires**: a run starts by itself at the end of the week of Claude or Codex, while something is queued. It starts so late that what is left just fits into the 5-hour windows before the weekly reset, for example 25 hours before it with 40 % left. How much of the week such a window takes comes from recorded items; before that, 10 % are assumed. Earlier in the week, only you start runs. This is checked again before every item. The board says when and why the next run starts. It never uses OpenRouter, it pauses for 12 hours if you stop a run, and it is off until you turn it on. Claude reports its limits only while it works, so your own use is noticed with the first item. On the last day of its week, one item is tried if the last report is more than a day old.
- **Answer** a question of an agent, or add a hint and try again. The text becomes a comment on the item.
- **Merge** an item that is tested and approved but was left for you. If the pull request has changed since, it is refused.
- See the current step, what is left of each subscription, and choose the agents. PocketDev can also choose their models.

The columns are GitHub labels, so changes in the GitHub app show up here too. Items you merge yourself after a stop also move to Merged.

The board is a systemd user service. By default it only listens on the host itself, which is all PocketDev needs. To open it in a browser on the phone, set the host's LAN or VPN address as the first line of `config.toml` and run `systemctl --user restart nightshift-board`:

```toml
board_host = "192.168.1.2"
```

Queue membership stays in GitHub labels. The shared order is stored in commit messages at `refs/nightshift/queue` in the first configured repository, without a queue file. Keep that repository first to keep using its order. Refreshes, server restarts and updates read it again. Concurrent GitHub ref updates must fast-forward; a conflicting change is reported so you can refresh and try again. On first use, the previous `nightshift-next`, PR and repository priorities are preserved; newly discovered items then append at the bottom. A repository that cannot be read keeps its places. If the order itself cannot be read, a run goes on without it.

`nightshift board --url` prints the private link. Open it once in the phone's browser, which then remembers the key. The link contains the key, and whoever has it can queue, start and merge work. The connection is plain HTTP, so use this only in your own network or VPN and never expose the board to the internet.

## What always holds

- Only a commit that passed the review and its tests is merged. The only exceptions are checks from the repository's rules that also fail without the change; they are named, and at least one other check has passed. Changes to `lowRisk` files alone need no test. GitHub refuses the merge if the branch has changed since.
- No agent reviews its own work unless you allow it with `review_model`. Even then the review is a separate, read-only call. Nightshift swaps the roles where needed, also for branches named `claude/…` or `codex/…`.
- Changes to workflows, agent instructions, `.env` files and your own `protected` paths are left for you to merge.
- Issues and comments from people outside the repository are not passed to an agent.
- Nightshift never force-pushes and never merges against GitHub's branch rules.

## Limits

- Agents and tests receive no GitHub token and no `gh` login through their environment. Global Git settings that they save stay in the folder of the item. Claude also runs in its sandbox. **Your test and setup commands, and Codex when reading files, are not isolated from the rest of your account.** Use a separate host user if that matters to you.
- The sandboxes of Claude and Codex block the network and writes outside the worktree. Use `setup` for downloads, and `agent_write` or `agent_domains` where the agent needs more. Codex also needs `agent_domains` to run Gradle, because only then its commands may open local connections. This uses the network filter of Codex, which is still experimental. A Codex version without it keeps the network closed.
- If an agent reaches its limit in the middle of an issue, or you stop the run, the unfinished edits are pushed to its branch and the next attempt continues there. In other pull requests they are discarded.
- Tests, reviews and merges run one after another. An agent works ahead on at most one more item. There is no dependency handling, except that an item whose text names the current one waits for it.

## When this project counts as a success

The goal is to merge at least 80 % of 20 or more items across several repositories without help. `nightshift report` gives two rates. The first includes all merges, even those finished by the owner on the board. The second counts merges without a recorded stop. A stop before `--since` still counts. Automatic corrections and quota waits do not count as stops. Both rates exclude withdrawn items, such as those closed while Nightshift worked on them. Items without a result, for example from an interrupted run or because no capacity was left, are named separately and not counted. The log cannot tell whether someone helped outside Nightshift.

No new features are added before that. If the goal is missed, the project ends.

## Development

```bash
cd server/nightshift && pip install pytest && python -m pytest
```

The tests use real Git repositories and scripted stand-ins for `claude`, `codex`, `opencode` and GitHub. Licensed under [Apache-2.0](LICENSE).
