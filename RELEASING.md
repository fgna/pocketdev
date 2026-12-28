# Releasing PocketDev

PocketDev uses a simple Semantic Versioning release process. The public repository is self-contained: release rules, build instructions, tags and F-Droid metadata need nothing outside it.

## Version format

Use `MAJOR.MINOR.PATCH` for `versionName`:

- `PATCH` for bug fixes and small maintenance changes.
- `MINOR` for backwards-compatible user-visible features.
- `MAJOR` for incompatible changes or a major product reset.

Android `versionCode` is a monotonically increasing integer. Every published build gets a new value and values are never reused.

Example:

```kotlin
versionCode = 4
versionName = "1.1.0"
```

## Release source of truth

A release is identified by the exact commit tagged `v<versionName>`, for example `v1.1.0`.

The following must agree for every release:

1. `app/build.gradle.kts` `versionName`
2. `app/build.gradle.kts` `versionCode`
3. Git tag `v<versionName>`
4. GitHub Release version
5. `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`
6. F-Droid metadata
7. `docs/site/release.json`, the reviewed shared help/screenshots and the generated website's `pocketdev/release.json`

Published tags are immutable. Never move or replace an existing release tag. Fix a bad release with a new PATCH version.

## Release checklist

1. Confirm all intended issues/PRs are merged and the tree is clean.
2. Choose the next version and increment `versionCode`.
3. Update the Fastlane changelog for the new `versionCode`. Review and synchronize the shared help, common workflows, troubleshooting, screenshots and website metadata for **every** release, including patch releases, following [the website release steps](docs/site/README.md#what-to-edit-for-every-release). Record the reviewed source digest and run the offline documentation gate before merging:

```bash
python3 scripts/documentation.py --check
python3 -m unittest discover -s scripts/tests
```

   Python 3 and Pandoc 3 are required for these checks. `DocumentationTest` also runs them with the existing unit-test gate. Prepare the coordinated website PR with reciprocal links to the PocketDev release/implementation PR; see [website handoff](docs/site/README.md#website-handoff-and-release-gate). Keep the guide marked unreleased until the matching public release and APK exist.
4. Run the release validation build:

```bash
./gradlew clean testDebugUnitTest assembleRelease
```

5. Merge the version/changelog change to `main`.
6. Tag that exact `main` commit and push the tag:

```bash
git checkout main
git pull --ff-only
git tag -a v1.1.0 -m "PocketDev 1.1.0"
git push origin v1.1.0
```

7. Create the GitHub Release from the same tag and use the changelog as the release notes basis.
8. Publishing the GitHub Release triggers `.github/workflows/publish-signed-release.yml`, which builds, signs and attaches `PocketDev-<version>.apk`. Confirm that workflow succeeds before treating the release as complete. A release created by a workflow with `GITHUB_TOKEN` does not emit a `release` event; such workflows must dispatch it explicitly (`gh workflow run publish-signed-release.yml -f tag=v<version>`), which can also be done manually from the Actions tab.
9. Verify that the release APK certificate fingerprint matches the expected long-lived PocketDev release key.
10. For F-Droid, ensure the corresponding metadata points to that immutable tag and version code. For reproducible-build publishing, the versioned `Binaries` URL and `AllowedAPKSigningKeys` fingerprint must match the published developer-signed APK.
11. Confirm the published notes and signed APK destination, mark the matching guide released, regenerate the website directory and update the linked website PR. Run `python3 scripts/documentation.py --check --release --website-root /path/to/website/sites` against its prepared tree. Run the website's local link check and inspect the rendered mobile/desktop pages and portfolio links. Record the results and source revision in both PRs. Request owner approval for public deployment only after these checks pass. No documentation GitHub Actions are used. A release is not complete until its website/help synchronization is verified and the approved website change is published; keep unresolved delivery work open.

The one-time key setup and GitHub secret names are documented in [docs/release-signing.md](docs/release-signing.md). Never rotate the release key as routine maintenance; key loss or unintended replacement breaks the Android signing lineage.

## Release cadence

PocketDev does not use a fixed calendar release cycle. Create a release when a coherent, tested set of changes is worth distributing. Routine development merges do not need a release.

## Current baseline

The current release baseline is defined by the highest published immutable SemVer tag together with the matching `versionName` and monotonically increasing `versionCode`. Never reuse or move an existing release tag; every new public build gets a new version and version code.
