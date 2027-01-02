# Get APK

**Get APK** brings the current state of an Android project to the phone with one tap. It runs four stages and shows the state of each:

1. **Check changes** fetches from the upstream of the current branch and fast-forwards if that is safe. It never switches branches and never overwrites local edits. If the branch has diverged, a merge is unfinished, local edits are in the way or the remote cannot be reached, the workflow stops here and says why. Local files that already have the new contents are not in the way. Without Git, an upstream or a checked-out branch, the files are used as they are.
2. **Tests** run one after another and stop at the first failure. Which ones is your choice, see below.
3. **Build** runs the project's Build command.
4. **Retrieve APK** downloads the APK that belongs to this build and verifies its SHA-256. Only then is the APK offered for installation.

Below the stages, **Install** shows whether exactly this APK is already installed on the phone. PocketDev compares the SHA-256 of the installed app, also after you return from Android's installer. If the phone has a different build, it says "Not installed yet, tap Open APK". The path, SHA-256 and size of the APK are under the project name; tap it to see them.

If Android would refuse the APK, PocketDev says why and what helps, for example when the installed app was signed with another key or has a higher version number.

Tap **Output** next to a stage to see what it printed. **Stop · Ctrl-C** ends the running stage. The next Get APK continues with what is still valid. The single steps remain available in the **⋮** menu, where **Download existing APK** fetches what is on the server without checking or building.

PocketDev looks for an Android app when a project is added. If the app comes later, for example with a pull, the workspace offers **Set up Get APK**. One tap adds Get APK, Test and Build; nothing runs by itself.

Some projects build their app with a script or in an embedded project and have no Gradle wrapper of their own. Get APK then skips the project tests and Build and fetches the APK that is already on the server. The Build stage says when it was written. To build it as well, tap **Set up Get APK** in the workspace. PocketDev offers this if exactly one shell script in the repository calls `gradlew` with an `assemble` task and names an `.apk` file. The script becomes the Build command, and a `test.sh` in the same folder the Test command. Otherwise enter the script yourself under **Projects → Edit**.

For a Godot game, PocketDev offers the same. The repository needs an export preset for Android and a shell script that calls Godot with `--export-release` or `--export-debug` for an `.apk` file. The script becomes the Build command, and a `test.sh` in the same folder the Test command. The script itself has to bring Godot, its export templates and the signing key.

## Choose the tests

**⋮ → Tests before the build** opens the list of tests this project has:

- **Project tests**: the project's Test command. Only this one is on at first.
- The checks from `.pocketdev/checks.json`, see [Checks before merge](checks-before-merge.md).
- **npm test**, also with pnpm or yarn, for each `package.json` with a `test` script, if there is no `.pocketdev/checks.json`.
- **Playwright**, if there is a Playwright configuration and no `.pocketdev/checks.json`.
- **Android emulator**, if the repository has a script `scripts/emulator-test.sh`.

Switch each on or off. PocketDev remembers the choice for each project. **Run now** runs the chosen tests without building an APK.

## Several apps in one project

If the repository contains several apps, each in its own Gradle module, PocketDev finds them once they are built. The project then shows a button for each app above its status, and Get APK, Open APK and the status belong to the selected one. The normal Build command builds all of them, so getting the second app usually only downloads it.

An app is named after its module. The usual module `app` gets the name of the project. If a branch does not contain an app, its old APK is not offered.

## When a stage is not repeated

Tests show *Already passed* and Build shows *Cached* only if the same command succeeded before with the same inputs. PocketDev compares:

- commit, branch, local edits and untracked files,
- ignored files such as `local.properties`, except build outputs and folders named `.cache`,
- environment variables, Java version, installed Android SDK packages and the user's Gradle settings,
- for Build also the SHA-256 of the APK on the server.

File contents count, not timestamps. The phone stores only hashes and the commands, separately for each project, server, account and folder.

A stage runs every time, and says so, if PocketDev cannot be sure: no Git checkout, submodules, files hidden from Git with `skip-worktree` or `assume-unchanged`, names with special characters, very large ignored folders, or dependencies that can change without a new version (`SNAPSHOT`, `mavenLocal`, dynamic versions, included builds outside the project).

If sources change while tests or a build run, the result does not count and the stage fails.

## When the connection drops

Tests and builds keep running on the server when the phone loses its connection, for example after changing networks. PocketDev tries to connect again for up to 30 minutes, shows the latest output and continues with the result. A command never starts twice. **Stop** also works meanwhile: PocketDev then connects again to end the command and says so if it cannot reach the server. The short checks between the stages are repeated a few times.

The output is kept in `~/.cache/pocketdev/jobs` on the server, readable only for your account, and removed by a later Get APK after an hour. Input such as a sudo password is passed on but not written there.

This needs `setsid` from util-linux, which Linux servers normally have. Without it, commands run as before and end or fail with the connection. A server that ends all processes of a user at logout (`KillUserProcesses=yes` in systemd) also ends these commands.

## After Android reclaims PocketDev

If Android ends PocketDev during a detached Test or Build stage, the project overview and workspace offer **Reconnect Get APK**. This attaches to the same job, replays its latest output and uses its completion once. It does not start a replacement command or update the checkout while the old job is running. The remaining stages continue only if the commands, selected tests, project, account and exact source/tool inputs still match. APK download still requires SHA-256 verification.

The phone saves only the stage/job identity, hashes of the configuration and inputs, APK hashes needed by the build, and the number of answered prompts. It does not save interactive passwords or stage output in the recovery record. Enter any still-needed password again after reconnecting.

Missing or expired server jobs are reported as unavailable. If local metadata is unreadable or settings changed, **Dismiss recovery** removes the recovery offer; it does not stop the original server command, which may still be running. Reconnecting is an explicit action. Recovery across force-stop or phone/server reboot is not guaranteed.

## Limits

- Services, databases or files outside the project that tests use are not compared. Use **⋮ → Test** or **⋮ → Build** to run a step in any case.
- All apps are compared with the same main branch. An app that lives on a branch of its own needs its own project folder.
- An APK path in the project settings must name a file that the Build command creates.
- Only detached Test and Build stages of Get APK are recoverable after process restart. Short checks, downloads and standalone commands are not resumed; earlier verified results still count.
