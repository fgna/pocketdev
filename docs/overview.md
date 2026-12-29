# Overview

PocketDev starts with the **Overview**, and one tap at the top returns to it. It shows which projects have changes on main that are not yet on the server, built or installed. The check already runs when you open PocketDev, or return to it after more than five minutes, and again when you open the page or tap **Refresh**. Each project appears as soon as it is done. Nothing is checked while PocketDev is closed.

Projects with something new come first, each with its reason. If there are none, one sentence says **Everything is up to date**. The next step of each one stands out. While something runs in a project, its row says what, for example **Getting APK: Build**, and offers no action. Projects whose state is unclear follow. Those that are up to date share one line; tap it to see them.

The arrow next to a project shows everything that is known about it: server, stages, several apps, pull requests and issues.

Tap a project to open its tab, and use Back to return. Tabs stay open until PocketDev is restarted. A bold name means that something finished there since you last looked. **Get APK** opens the project and starts the [Get APK](get-apk.md) workflow. Installing always needs your confirmation. If a Test or Build command asks for confirmation, start it in the project.

Without a project, the page offers **Add a project**, or **Set up a server** if there is none yet.

**Search** at the top right finds a project by its name or repository, also among those that are up to date. It only looks through what is already known and starts no check. The cross or Back closes it and restores the page.

The project says the same in one sentence below its name, for example **Latest APK is installed** or **2 new commits on main**. While something runs or after a failure, it says that instead. Tap it to see the server, the branch, the stages, the APK and **Refresh**. If the project is blocked or its status is unknown, the stages are shown without that.

The output fills the page. What is used often is at the bottom, together with the command field: **Get APK**, **Pull main**, **Git status**, the project's own buttons and favorites. Swipe them sideways if there are more. The rest is in the **⋮** menu. Only the next useful action stands out: **Get APK**, **Open APK**, **Update server**, **Check branch**, **Push branch** or **Pull main**. If everything is current, none does.

The status is checked again after each command, download or Get APK in that project, when you tap **Refresh** there, and when you change the project after more than five minutes.

## What is checked

| Stage | Meaning |
|---|---|
| **Sync** | Compares the checkout on the server with `origin/main`, or with the default branch if there is no main. Shows missing and own commits, the branch and local edits. |
| **Build** | Shows from which commit the APK on the server was built. |
| **Install** | Shows from which commit the app on this phone was built. |

A check downloads new commits of main without changing `origin/main`. It never pulls, switches branches or changes files.

Projects without an Android app show this under **APK** and have only the Sync stage. **Get APK** appears once a check has found an Android app: its Gradle files use the Android plugin, an APK exists, or the project has its own Build command. An app that was never built shows **No APK built yet**. The project itself also hides its **Get APK** button then; it stays available under **More**.

If a project has [several apps](get-apk.md#several-apps-in-one-project), the overview names the one that matters most. The arrow lists each with its own state and its own **Get APK**. An app that you never downloaded with PocketDev says **Not on this phone yet** and does not affect the status of the project.

## An open branch

If the checkout is on another branch and main has new commits in the meantime, the overview and the project offer the next step:

| Shown | Next step |
|---|---|
| **not pushed yet** | **Push branch** sends its commits to origin. |
| **not merged yet** | **Check branch** opens the [checks](checks-before-merge.md) of this branch. They test it together with the current main; then you can merge it there. |
| **already in origin/main** | **Pull main** switches back to main. The branch stays. A squash merge is recognized too. |
| **conflicts with origin/main** | Names the files. Resolve this on the server, for example with a coding agent. |

Only conflicts, an unfinished merge, own commits directly on main and local edits in the way are red. Conflicts are found in advance with Git 2.38 or newer, otherwise by the checks. Local edits stay as they are.

## Local edits in the way

If local edits touch files that new commits of main change differently, a pull would overwrite them. The overview then names the files and offers **Resolve** instead of **Get APK**. **Set edits aside and pull** prepares a command in a new terminal that moves all local edits into the Git stash and gets the new commits. `git stash pop` brings the edits back. You can also ask an agent. Edits in other files stay where they are.

While **Get APK** or **Update server** runs, the overview shows its current step instead of a button. The next button appears once the project has been checked again. If the last run in an open project failed, the overview says at which step.

## Projects with a part on the server

Some projects have a part that runs on the server, for example a game or a website, and maybe an app that only shows it. Put the commands that update and restart this part into the script `.pocketdev/server-update.sh` on main. Then **Update server** appears by itself, also for everybody else who uses this repository:

```bash
#!/usr/bin/env bash
set -euo pipefail
systemctl --user restart weather-web.service
```

The script runs with Bash in the project folder, after the new commits are there, and only after a tap. It should fail if the update did not work. Without such a script, enter a **Server update command** in the project settings, for example `bash scripts/update-server.sh`. A command entered there takes precedence.

- **Update server** gets the new commits of main, if that is safe, and then runs the script or command in the project folder. If it fails, the line below **Run update** says why, taken from its output. Let the script print its reason as the last line, and end it with `exit 75` if something else is still busy: PocketDev then says to try again later. Nothing else is started instead.
- **Restart server** is in the menu of the project if the checkout has a script `.pocketdev/server-restart.sh`. It asks first, then runs this script in the project folder without getting new commits. Use it if the service hangs or did not come back.
- The stage **Server** shows which commit runs there and how many newer ones main has. PocketDev remembers the commit when the command succeeds. An update without PocketDev is not noticed.

If the project also has an app, enter its folder as **App folder**, for example `android`. Then only changes in this folder make the APK outdated, and new commits elsewhere do not ask for a new one. If the app is built from more than this folder, leave the field empty.

## A missing project folder

If the folder of a project does not exist on the server, the overview and the project offer two ways out. **Clone repository** creates it from the configured repository after you confirm the path; an existing folder is never overwritten. **Change folder** opens the project settings, for example if the path has a typo or the folder was moved. Without a configured repository, only this is offered. **Pull main** and **Get APK** return once the folder exists.

## When the state is unknown

PocketDev recognizes an APK by its SHA-256 and remembers the commit when **Get APK** builds it. For installed apps it reads the installed file itself. A download or an opened installer does not count as installed.

If another app on the phone installed the current version, for example an automatic update by an app store, the project says so: **Installed by Example Store · 5 minutes ago**. PocketDev notices such an installation at once while it is open, otherwise when you return. Android names the installing app, but not whether you confirmed the update yourself.

The state stays unclear if the APK was built or installed in another way, or was never downloaded with PocketDev. Local edits in the checkout are fine as long as the APK was built with exactly the same ones; the Sync line names an edited file. Results from before this function are unknown as well. Run Get APK once and install the result.

If a check fails, the last known values stay visible and are marked as such, but the project counts as unknown. An app without a launcher icon is reported as not found on the phone, because Android hides it from other apps.

## Pull requests and issues

Drafts are counted, and pull requests are not counted as issues. Tap a number to open the list in the browser. A question mark means that the number could not be read.

- **GitHub:** needs the command line tool `gh`, signed in on the server (`gh auth login`).
- **Forgejo:** uses the access token from the settings. Public repositories may work without one.

## Order

The project with the newest commit on main comes first. The menu at the top right also sorts by status, name, pull requests and issues. Choose the same entry again to reverse the order. What has something new always comes before the rest. Unknown values are always last.
