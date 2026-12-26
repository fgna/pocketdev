# Nightshift

Nightshift lets coding agents work through queued issues and pull requests on your server. PocketDev can show its board and control it.

It is optional, and PocketDev works fully without it. Nightshift is still in development and not public yet.

Install Nightshift on the server first. Then open **More → Nightshift** and turn on **Show Nightshift at the top**. With several servers, choose the one it runs on.

What needs you comes first on the page, then the run, then the lists of issues and pull requests. A line with an arrow opens what belongs to it.

| Part | What you can do |
|---|---|
| **Run** | See the current step and the log, start or stop a run, and set a time for every night. With **Start before capacity expires**, a run also starts by itself while something is queued and Claude or Codex has more of its week left than time until the reset; PocketDev says when and why. A run belongs to the server and goes on without PocketDev. If a chosen agent has used up its limit, PocketDev says until when and suggests another one. It also says if an agent has to log in again on the server. |
| **Agents** | Choose who implements and who reviews, or leave it to Nightshift. The line below names the limits that are running out; tap it to see all. **Results** compares weeks and models: how much was merged, how many corrections it needed and about how much of the weekly limit it took. |
| **Models** | Under **More → Nightshift**, choose the models of Claude and Codex. With a second model, an agent may review its own work if no other subscription is free. The labels `effort: instant`, `effort: medium` and `effort: high` of an issue can each have their own model for writing. |
| **Repositories** | Choose from the GitHub projects in PocketDev what Nightshift works on. Nightshift finds the test command of Android, Node and Python projects itself. Removing a repository leaves its issues, branches and folders alone. |
| **Needs you** | Answer a question, give a hint and try again, or merge what is tested and approved. Merging asks for confirmation. |
| **Queue issues** | Choose several open issues and queue them at once. An issue is ready if it has acceptance criteria and an `effort:` label. The others are listed with what they lack; tap one to complete it on GitHub. |
| **Queued, Open** | Queue an item. The menu of a queued one moves it up or removes it. |

If the installed Nightshift is too old for models or for removing a repository, PocketDev offers **Update Nightshift** there. It pulls the folder from which Nightshift was installed and runs its `scripts/setup.sh` again. Nothing is changed if that folder has local changes or another branch, or while a run is active.

An answer or hint becomes a comment on GitHub, and queueing changes labels there. PocketDev sends each action once and never repeats it by itself.

## How it works

PocketDev asks the board from the server itself, through your SSH connection. The board can stay on its loopback address, and its private key never leaves the server. The page is read when you open it, and every 15 seconds while a run is active and the page is visible.

When a run has ended, an Android notification says what came of it. For this, PocketDev also looks at the board about every 15 minutes while it is closed, but only while a run is active or runs can start by themselves. Android decides when exactly: if the phone lies still for a while, the notification can come much later. PocketDev must have been open since the start of the run, or an automatic start must be on, and after a restart of the phone open PocketDev once. A run that starts and ends between two looks can go unnoticed. Turn it off under **More → Nightshift**.

If the board does not answer, run `systemctl --user restart nightshift-board` on the server. If Nightshift finds no test command for a repository, add it on the server with `nightshift add owner/name 'TEST COMMAND'`. For all other settings, use Nightshift's configuration file.
