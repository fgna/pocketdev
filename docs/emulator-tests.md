# Emulator tests

These tests use PocketDev on an Android emulator like a person would: they read the screen, tap and type. The server side is a real, throwaway SSH server on the same machine. They exist so that nobody has to repeat old checks by hand.

| Test | What must hold |
|---|---|
| `update` | After an update from the last release, the project, the credentials and the trusted server are still there. |
| `setup` | A new user connects over SSH and adds a project through the optional first-project step. Both work after a restart of the app. |
| `apk` | **Get APK** tests, builds and downloads, and Android's installer installs exactly the file from the server. |
| `background` | A build goes on with the screen off and while the connection is silent for 20 seconds. The notification ends with the work. |
| `stop` | **Stop** ends the command on the server and nothing is built afterwards. |
| `android_delivery` | Required checks run on the candidate tree before merging. The candidate runs a real Gradle unit test and Android build; the merged APK is transferred, installed, checked by hash and version, and its changed UI is verified. |
| `web_delivery` | Missing, failed and stale checks block merging. Actual unit, HTTP and Chromium checks verify the candidate tree, owner results persist, and documentation-only checks may be skipped. |
| `files` | Files go from a folder chosen in Android's own dialog to the server and back, and arrive complete. |

## Run them

```bash
bash scripts/emulator-test.sh
# Focus on delivery after initial setup:
bash scripts/emulator-test.sh --delivery-only
```

In PocketDev, choose **Android emulator** in the test list of the project. The machine needs:

- Linux with `/dev/kvm`, that is, hardware virtualization. Many rented virtual servers do not offer it.
- `python3`, `git`, a JDK and the OpenSSH server program. No SSH service has to run.
- Python Playwright with Chromium installed. Use the dedicated virtual environment below; no activation is needed when running from PocketDev.
- About 3 GB for the emulator and its system image. If they are missing, the script prints the command that installs them.

Install Playwright once on the test host:

```bash
VENV="${XDG_CACHE_HOME:-$HOME/.cache}/pocketdev/emulator-venv"
python3 -m venv "$VENV"
"$VENV/bin/python" -m pip install playwright==1.62.0
"$VENV/bin/python" -m playwright install chromium
```

The script prefers `POCKETDEV_TEST_PYTHON` if set, then this dedicated environment, then `python3` on PATH. It launches Chromium as a preflight before building or starting the emulator.

The script starts its own emulator and SSH server and ends both, also when it is stopped. It uses no other device and none of your keys. The first run also builds the last release for the update test and keeps it in `~/.cache/pocketdev/emulator`.

Android 15 is used unless `POCKETDEV_TEST_API` names another version, for example `POCKETDEV_TEST_API=26` for Android 8, the oldest supported one. There `update` is left out, because version 1.2.0 could not connect on Android 8.

On GitHub, the workflow **Emulator tests** does the same on both. It can be started by hand, runs when a release is published, and for pull requests that change these tests.

Delivery uses synthetic local Git origins and a local, fail-closed GitHub CLI double; no GitHub credentials or deployment are involved. Android uses a minimal Java Android app with the same pinned Gradle wrapper and Android plugin as PocketDev, an actual JUnit check, and an isolated debug signing key. Locally its Gradle home is isolated; public CI explicitly reuses its own Gradle cache. The JSON reports record merged revisions, checked trees, APK hash, measured elapsed run time, the tested PocketDev checkout revision and (in PR CI) the PR head. Zero manual minutes and interventions describe the unattended scenario by design; setup and human review time are not measured. See [fixture details](../emulator-tests/delivery/README.md). Live GitHub and real production-project verification remain outside the synthetic test scope.

After a failure, `build/emulator-tests` contains the screen, its texts and Android's log. The workflow keeps them for 7 days.

After a release, set `OLD_RELEASE` in `emulator-tests/run.py` to it and adapt the first half of `update` to its screens.
