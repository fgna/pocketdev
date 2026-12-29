# Nightshift

Nightshift lets coding agents work through queued issues and pull requests on your server. PocketDev can show its board and control it.

It is optional and still experimental, and PocketDev works fully without it. Its [code](../server/nightshift) and [description](../server/nightshift/README.md) are part of this repository.

Open **More → Nightshift** and turn on **Show Nightshift at the top**. With several servers, choose the one it runs on. **Install Nightshift** then puts it there: PocketDev brings the files along and transfers them over your SSH connection, and the server checks them before it uses them. Administrator rights are not needed. The server needs Python 3.11, `git`, a signed-in `gh`, and Claude Code or Codex; PocketDev names what is missing. Then choose the repositories.

After an update of PocketDev, **Update Nightshift** appears if the version on the server differs. Settings, queue and results stay. Nothing is changed during a run, and if the new version does not work, the one before comes back. An earlier installation from a repository of its own is taken over in the same way; do not run its `scripts/setup.sh` afterwards, because that would bring the old version back.

The page starts with a compact **Run** card, then who works and when a run starts by itself, **Run settings** and the tabs with the lists of issues and pull requests. **Needs you** follows the lists, and **History and limits** is at the end. A line with an arrow opens what belongs to it with one tap; settings and history start closed. The header only names the page.

| Part | What you can do |
|---|---|
| **Run** | Start or stop a run, see the next start or why capacity is missing, open steps left for you, and **Queue issues**. A scarce limit stays visible here; a missing-capacity explanation replaces the scheduled-start note so the same reset time is shown once. During a run, the title counts the issues, the line below says what the run is doing right now, and every issue has its repository, number, title and its own step: writing the change, testing, being reviewed or merging. It also says when a change is being prepared or waiting for tests. Tap an issue to open its PR, or the issue itself until a PR exists. **Stop after this PR** keeps the immediate stop available. A run belongs to the server and goes on without PocketDev. An item starts only if it probably fits into what is left, judging by earlier ones; otherwise another queued one that fits goes first. If a chosen agent has used up its limit, PocketDev says until when and suggests another one. It also says if an agent has to log in again on the server. |
| **Agents and automatic start** | Right below the run: choose who implements and who reviews, or leave it to Nightshift with **Automatic**. The switch **Start before capacity expires** says by which rules a run starts by itself: it uses what is left at the end of the week of Claude or Codex in the last 5-hour windows, if something is queued; the run card says when. Earlier in the week, only you start runs. |
| **Run settings** | Turn **Start every night** on or off, open **Model settings** and choose repositories, which the repository filter below also leads to with **Add or remove…**. Times use the server's time zone. If a subscription reports the wrong time for its weekly reset, set it under **More → Nightshift**. |
| **History and limits** | Open all agent limits, the merges and stops of the last 24 hours and the results of the last weeks. **Models**, **Projects** and the log of the last runs open with one more tap. Results show how much was merged, how many corrections it needed and about how much of the weekly limit it took. |
| **Nightshift merges automatically** | Under **More → Projects**, open the project. It is on by default. Turn it off where a merge has effects at once, such as a website that publishes itself: finished work then waits for your **Merge**. It also applies to a run that is active. |
| **Models** | Open **Nightshift → Run settings → Model settings** (or **More → Nightshift**) to choose the models of Claude and Codex. Back returns to the board when opened from it. Opening settings changes nothing. The review provider is selected in Run settings and uses its configured model for independent-provider review; the same-provider review model is a separate fallback. Provider-role changes apply from the next item and model changes from the next run. The list for Codex comes from Codex on your server. You can allow an agent to review its own work if no other subscription is free, with a second model or with the same one, also with the default. The labels `effort: instant`, `effort: medium` and `effort: high` of an issue can each have their own model for writing. |
| **Repositories** | Under **Run settings**, choose from the GitHub projects in PocketDev what Nightshift works on. Nightshift finds the test command of Android, Node and Python projects itself. Removing a repository leaves its issues, branches and folders alone. |
| **Needs you** | Answer a question, give a hint and try again, or merge what is tested and approved. Merging asks for confirmation. |
| **Left for you** | Steps that only you can do after a merge, such as registering the app with a service. They are also in a comment of the merged pull request. Tap to read them, and **Done** once you have done them. They block nothing and create no issue. |
| **Queue issues** | Choose several open issues and queue them at once. An issue is ready if it has acceptance criteria. An `effort:` label is optional. The others are listed with what they lack or which open issues they wait for ("Depends on #17"); tap one to complete it on GitHub. Acceptance issues, goals and outcomes are for you. |
| **Queued, Open** | Queue an item. **Open** leaves out issues that are for you, such as acceptance, goal and outcome issues; you find them under **Queue issues**. Queued items have quiet up/down arrows that move them one place in the whole queue, including repositories hidden by the filter. The first up arrow and last down arrow are disabled. New items join at the bottom; the menu removes an item. |

Overview also names every issue in progress with its own step; tap the summary to open Nightshift.

An answer or hint becomes a comment on GitHub, and queueing changes labels there. Queue order also stays on GitHub and survives refreshes and server restarts; conflicting moves ask you to refresh. PocketDev sends each action once and never repeats it by itself.

### When a limit is reached

**Copy task** prepares an issue for a chat or an agent outside Nightshift: goal, revision, state so far, and what to report back. You see the text with its approximate size and can change it before it is copied. Recognizable secrets are removed. What such chats use cannot be attributed to an issue, but it counts towards the limits that PocketDev shows.

## How it works

PocketDev asks the board from the server itself, through your SSH connection. The board can stay on its loopback address, and its private key never leaves the server. The page is read when you open it, and every 15 seconds while a run is active and the page is visible.

When a run has ended, an Android notification says what came of it. For this, PocketDev also looks at the board about every 15 minutes while it is closed, but only while a run is active or runs can start by themselves. Android decides when exactly: if the phone lies still for a while, the notification can come much later. PocketDev must have been open since the start of the run, or an automatic start must be on, and after a restart of the phone open PocketDev once. A run that starts and ends between two looks can go unnoticed. Turn it off under **More → Nightshift**.

If the board does not answer, run `systemctl --user restart nightshift-board` on the server. If Nightshift finds no test command for a repository, add it on the server with `nightshift add owner/name 'TEST COMMAND'`. For all other settings, use Nightshift's configuration file.
