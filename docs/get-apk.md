# Get APK

**Get APK** brings the current state of an Android project to the phone with one tap. It runs four stages and shows the state of each:

1. **Check changes** fetches from the upstream of the current branch and fast-forwards if that is safe. It never switches branches and never overwrites local edits. If the branch has diverged, a merge is unfinished, local edits are in the way or the remote cannot be reached, the workflow stops here and says why. Without Git, an upstream or a checked-out branch, the files are used as they are.
2. **Tests** runs the project's Test command. Without one, the stage is skipped.
3. **Build** runs the project's Build command.
4. **Retrieve APK** downloads the APK that belongs to this build and verifies its SHA-256. Only then is the APK offered for installation.

Tap **Output** next to a stage to see what it printed. **Stop** ends the running stage. The next Get APK continues with what is still valid. The single steps remain available under **More**, where **Download existing APK** fetches what is on the server without checking or building.

## When a stage is not repeated

Tests show *Already passed* and Build shows *Cached* only if the same command succeeded before with the same inputs. PocketDev compares:

- commit, branch, local edits and untracked files,
- ignored files such as `local.properties`, except build outputs and folders named `.cache`,
- environment variables, Java version, installed Android SDK packages and the user's Gradle settings,
- for Build also the SHA-256 of the APK on the server.

File contents count, not timestamps. The phone stores only hashes and the commands, separately for each project, server, account and folder.

A stage runs every time, and says so, if PocketDev cannot be sure: no Git checkout, submodules, files hidden from Git with `skip-worktree` or `assume-unchanged`, names with special characters, very large ignored folders, or dependencies that can change without a new version (`SNAPSHOT`, `mavenLocal`, dynamic versions, included builds outside the project).

If sources change while tests or a build run, the result does not count and the stage fails.

## Limits

- Services, databases or files outside the project that tests use are not compared. Use **More → Test** or **More → Build** to run a step in any case.
- An APK path in the project settings must name a file that the Build command creates.
- The stage list is kept while the app runs. After a restart the list is empty, but earlier results still count.
