# F-Droid submission

PocketDev is prepared for submission to the official F-Droid repository.

## Readiness

- Public source repository: `https://github.com/fgna/pocketdev`
- Application ID: `de.fgna.pocketdev`
- License: GPL-3.0-or-later, full text in `LICENSE`
- Build system: Gradle wrapper, JDK 17
- First intended F-Droid version: `versionName 1.3.0`, `versionCode 6`
- Store metadata with icon and screenshots: `fastlane/metadata/android/en-US/`
- fdroiddata template: `fdroid/de.fgna.pocketdev.yml`

The Android dependencies are AndroidX/Jetpack Compose, Kotlin coroutines and SSHJ. No Firebase, Google Play Services, Crashlytics, advertising SDK or analytics SDK is intentionally included. SSHJ (Apache-2.0) and Bouncy Castle come from Maven Central. The encrypted dependency list that the Android Gradle plugin adds for Google Play is switched off, because F-Droid rejects APKs containing it.

## Local verification

Run the same command-line release path expected by F-Droid before submitting:

```bash
./gradlew clean testDebugUnitTest assembleRelease
```

The unsigned release APK should be produced under `app/build/outputs/apk/release/`.

## Release convention

Every public release must have a unique monotonically increasing `versionCode`. Create an annotated or lightweight Git tag matching `v<versionName>` only after the release commit contains the matching `versionName` and `versionCode`.

Fastlane changelogs use the Android version code as filename, for example `fastlane/metadata/android/en-US/changelogs/6.txt`.

The screenshots show the real screens with sample data. Replace them when the interface changes, and never publish captures containing private host names, addresses or projects.

## Official submission

`fdroid/de.fgna.pocketdev.yml` is the source for the `fdroiddata` merge request, where it is added as `metadata/de.fgna.pocketdev.yml`. It lists only the version to be built first; F-Droid picks up later tags by itself.

An earlier merge request, [fdroiddata !47713](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/47713), was closed for inactivity and can be reopened.

1. Complete the one-time signing setup in [release-signing.md](release-signing.md), then follow the checklist in `RELEASING.md` for 1.3.0.
2. Confirm that `v1.3.0` points to a commit containing versionName 1.3.0 and versionCode 6, and that the signed APK is attached to the GitHub release.
3. Add `Binaries` and `AllowedAPKSigningKeys` as described in [release-signing.md](release-signing.md). F-Droid then publishes the developer-signed APK, so users can switch between both sources without reinstalling. **This cannot be changed after the first F-Droid release.**
4. Run `fdroid lint` and `fdroid build` locally if the packaging toolchain is available.
5. Update the merge request with the YAML.

If F-Droid flags a transitive dependency, inspect the dependency tree with `./gradlew :app:dependencies` and document or remove the dependency before submission.
