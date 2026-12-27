# Project action profiles

Open **More → Projects → Edit** or create a new project. Enter an absolute remote project
directory and optionally a GitHub `owner/name`. A GitHub repository is not required
for an existing directory.

Choose Android / Gradle, Docker Compose, General project, or one of your saved
profiles. Selecting a different profile replaces the action list in the editor;
save the project to apply it.

The built-in Android / Gradle profile defaults to `(cd android && ./gradlew test)`
for Test and `(cd android && ./gradlew assembleDebug)` for Build. Both
commands can be edited independently for each repository. For projects with
`gradlew` in the repository root, use `./gradlew test` and
`./gradlew assembleDebug` instead. Existing saved commands are retained.

Importing a repository selects Android / Gradle only if it contains Gradle files; every other
repository becomes a General project. If an Android project has no Gradle wrapper, Get APK, Test and
Build with their default commands do not start, and PocketDev offers to turn it into a General project.

If `gradlew` is not executable, the default commands start it with `sh ./gradlew`. Your own commands stay
as written and then fail with exit 126. In both cases, **Make it executable** in the workspace fixes the
project with one tap: it commits only this permission and pushes it to the current branch.

Test and Build of an Android project look for the Android SDK on the server: `sdk.dir` in
`local.properties`, `ANDROID_HOME` or `ANDROID_SDK_ROOT` (also from the login shell), then the usual
folders such as `~/Android/Sdk`. The SDK is passed to Gradle as an environment variable; no file is
changed. If none is found, or `sdk.dir` names a missing folder, Gradle does not start and the output
shows the command that sets the right folder. Commands you type yourself run unchanged.

For each action, use **Edit** to change its button label, multiline shell command,
and confirmation setting. Use the checkbox to hide/show the button and **Up/Down**
to reorder it. Additional actions can be removed. Inherited actions can be disabled.
New actions request confirmation by default. Built-in Docker Stop also requests
confirmation; cancelling that dialog executes nothing.

**Save project** stores project-specific edits and closes the editor after a
successful save. Editing an existing project keeps its identity and other projects'
settings; the changes remain after reopening the editor or restarting PocketDev.
Invalid settings or a failed save keep the editor open with validation or an error
beside **Save project**. Wait for this project's commands and downloads to finish
before saving.

**Save as new profile** creates a
reusable copy of the current action list, including order, disabled actions, and
confirmation flags. Select that profile in another project to reuse it. **Update
shared profile** updates an existing custom profile after confirmation. Projects
using it receive those changes, while their explicit local action overrides remain
in place. Saving a shared profile is immediate, even if the project editor is later
cancelled. Built-in templates cannot be overwritten.

Action buttons start in the project's configured remote directory, including when
an earlier manual command changed the remembered cwd. Arbitrary commands in the
Command field continue to use their remembered directory. Output, exit status,
stdin Input, sudo, Stop/Ctrl-C and background protection use the existing SSH flow.

Docker Compose provides `ps`, `up -d`, `stop`, `build`, and bounded `logs --tail=100`.
It requires Docker Compose on the SSH server. APK controls appear for Android
profiles and their copies. Existing Android projects retain their stored test and
build commands. Older six-field project records and the earlier profile format
migrate when next saved; no manual conversion is needed.
