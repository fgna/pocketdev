# F-Droid submission

PocketDev is prepared for submission to the official F-Droid repository.

## Readiness

- Public source repository: `https://github.com/fgna/pocketdev`
- Application ID: `de.fgna.pocketdev`
- License: GPL-3.0-or-later, full text in `LICENSE`
- Build system: Gradle wrapper, JDK 17
- First intended F-Droid version: `versionName 1.3.0`, `versionCode 6`
- Store metadata with icon and screenshots: `fastlane/metadata/android/en-US/`
- Native code: `app/src/main/cpp`, built from source with NDK 28.2.13676358 (r28c) and CMake 3.22.1. It contains an unchanged part of [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT); the commit is in `app/src/main/cpp/llama/COMMIT`, and `scripts/update-llama.sh` updates it. No model is included or downloaded.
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

1. Complete the one-time signing setup in [release-signing.md](release-signing.md), including a backup of the key. Do this before creating the GitHub release, because the release starts the signing workflow.
2. Follow the checklist in `RELEASING.md` for 1.3.0. Confirm that `v1.3.0` points to a commit containing versionName 1.3.0 and versionCode 6, and that `PocketDev-1.3.0.apk` is attached to the GitHub release.
3. Compare the published APK with a local build as described under "Reproducibility check" in [release-signing.md](release-signing.md).
4. Complete the YAML for fdroiddata:
   - Replace `commit: v1.3.0` with the full commit hash, printed by `git rev-parse 'v1.3.0^{commit}'`.
   - Add `Binaries` and `AllowedAPKSigningKeys` as described in [release-signing.md](release-signing.md). F-Droid then publishes the developer-signed APK, so users can switch between both sources without reinstalling. **This cannot be changed after the first F-Droid release.**
5. Run `fdroid rewritemeta`, `fdroid lint` and `fdroid build` for `de.fgna.pocketdev` in a checkout of fdroiddata if the packaging toolchain is available. The merge request pipeline runs them too.
6. Update the YAML on the branch of the merge request, reopen it, and answer the reviewer: reproducible builds are set up, and the signing key is backed up. Tick "Enable Reproducible Builds" and replace the version named in the description.

If F-Droid flags a transitive dependency, inspect the dependency tree with `./gradlew :app:dependencies` and document or remove the dependency before submission.
