# Product site and shared help

Issue [#376](https://github.com/fgna/pocketdev/issues/376) prepares `/pocketdev/` on fgna.de. The help source is `docs/*.md`, used both by **More → About PocketDev → Help and workflows** (the repository index) and by the generated website. There is no separate copy to edit in the app. Keep that working repository help link until public deployment of the website is approved; it explicitly identifies development documentation.

When adding a user guide, link it from `docs/README.md` and add it to `release.json`'s `pages` list. Maintainer-only documents stay linked to their repository source. [Initial local verification](verification.md) records the current delivery's evidence and outstanding publication work.

## Build and preview

Use Python 3 and Pandoc 3 (`apt install pandoc` on Debian/Ubuntu). No package manager, JavaScript, framework, remote font or analytics is used by the generated site.

```sh
python3 scripts/documentation.py --check
python3 -m unittest discover -s scripts/tests
python3 scripts/documentation.py
python3 -m http.server 8080 --bind 127.0.0.1 --directory build/pocketdev-site
```

Open `http://127.0.0.1:8080/pocketdev/`. The build is ignored by Git. It contains a complete static directory, with relative links that work at `/pocketdev/` and local previews. The release checker also resolves cross-page heading fragments, verifies image alt text, page landmarks, duplicate IDs and balanced HTML, and compares version/code to Gradle. External links require a release review; the offline checker does not claim to verify their availability.

## What to edit for every release

1. Review every user-visible change against `docs/*.md` and `docs/site/index.md`: controls, setup, permissions, workflow steps, limits, troubleshooting and FAQ. Describe implemented behavior only. Keep Nightshift explicitly optional and experimental; link planned work as such. Set `release.json`'s version/code to Gradle and keep `status: unreleased` until the release is available.
2. Review `docs/assets/site-overview.png` and `site-branches.png` against the relevant UI. They were captured on 2026-12-28 from the UI at base commit `6e73382` using the existing `OverviewSummaryTest.whatIsNewComesFirstWithItsNextStepHighlighted` and `openBranchesOfferTheirNextStep` fixtures. To regenerate, set `POCKETDEV_SCREENSHOTS` to an empty output directory and run only those two tests with `./gradlew testDebugUnitTest --tests …`, then copy `overview-new.png` and `overview-branches.png` to these source filenames. Regenerate from this synthetic environment when controls or layout change; never use personal repositories, hosts, paths, accounts, credentials or login codes. Check every visible label and the alt text. A screenshot review is required even if its bytes remain unchanged.
3. Review the Fastlane changelog for this version code; it is the release-note basis. Confirm download and note destinations. This delivery observed published `1.2.0` with no attached APK, while the source is `1.3.0`. Do not present development features as available in that APK. The global unreleased notice makes this distinction on every page.
4. After the above review, run `python3 scripts/documentation.py --review-digest` and put its output in `docs/site/release.json` as `reviewed_sha256`. Commit it with the reviewed content. Changes to included guides, screenshots, site template/style or the current changelog invalidate the review. New versions invalidate the version check even when prose is unchanged.
5. Run the checks above. Preview at 360px and 1440px widths, with keyboard navigation and 200% zoom. Verify navigation, on-page contents, long code/table scrolling, screenshot readability/full-size link, download destination and experimental/version notices. Record the results in the implementation PR; these are author checks, not owner device work.

## Website handoff and release gate

The public website uses static pages under `sites/`, English and German portfolio pages, navy/system-font studio styling and a turquoise PocketDev section. This site follows those conventions. Use the existing site's imprint/privacy pages; do not invent legal details.

`portfolio.patch` adds a product/help link to the PocketDev section in both portfolio languages. It is based on the website source snapshot `39a5e0e` reviewed for this task; check the context if the portfolio changed. `website-pr.md` is the companion PR description. These handoff files contain only the PocketDev changes; website repository identities and infrastructure stay out of this public repository.

For the coordinated website PR:

1. Build from the exact PocketDev release/source revision. Replace `sites/pocketdev/` in the website checkout with the entire generated `build/pocketdev-site/pocketdev/` directory, including `release.json`. Do not hand-edit generated files. Apply `portfolio.patch` from the website repository root (`git apply --check` first). Run the website's own `python3 scripts/check.py` and preview its pages locally with the new portfolio links.
2. Compare the prepared website tree with this source using `python3 scripts/documentation.py --check --website-root /path/to/website/sites`. The command is read-only for that tree. It detects any missing, stale or extra generated file and missing portfolio links in either language.
3. Open a companion website PR using the prepared description and link it to PocketDev issue #376 and the PocketDev implementation/release PR. Put the reciprocal links and author verification evidence in both PRs. Keep #376 open until this coordination and the approved deployment are complete. No PR was opened by this unattended task.
4. After publishing the matching release and verifying its signed `PocketDev-<version>.apk` asset exists, set `status: released`, `published_version` to the guide's version and `apk_available: true`. Rebuild and update the companion website PR. Never invent an unavailable asset URL. This is the final documentation synchronization step of **every** release, including patch releases.
5. Run the mandatory final gate from the PocketDev release checkout:

   ```sh
   python3 scripts/documentation.py --check --release --website-root /path/to/website/sites
   ```

   It must pass before declaring the release complete or requesting public deployment approval. It rejects unreleased/mismatched version metadata, unconfirmed APK availability, stale documentation review, broken local links/fragments, stale website files and missing portfolio links. The availability flag records the author's external check; it is not an online availability probe.
6. Request owner approval for the concrete website PR only after the release gate and both local site previews pass. The website has a release-based deployment process; do not create its deployment release or run deployment commands without that approval. No GitHub Actions are added for documentation or synchronization.

Initial public publication is deliberately pending: this checkout is an unreleased source guide, and the current task prohibits pushes and PR creation. A local preview is not a deployed product site.
