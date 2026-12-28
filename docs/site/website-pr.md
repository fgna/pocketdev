# PocketDev product and shared help at /pocketdev/

PocketDev previously linked only to its source repository from the portfolio. Add a dedicated, mobile-first product page and navigable help at `/pocketdev/`, linked from both the German and English portfolio sections.

The static files are generated from the PocketDev implementation revision's `docs/*.md` using `scripts/documentation.py`; the app links to that same help source. The directory's `release.json` records its version and reviewed source digest. Replace the whole directory on each release, rather than editing generated pages. No JavaScript, remote fonts, analytics or GitHub Actions are added. Screenshots are captured from current-source UI tests with synthetic projects. Nightshift stays explicitly experimental and optional.

Linked delivery: [PocketDev #376](https://github.com/fgna/pocketdev/issues/376). Before opening this PR, add the actual PocketDev implementation/release PR link and exact source commit here, and place the reciprocal website PR link in the PocketDev PR. Do not mark the issue complete until coordination and approved deployment are finished.

Validation evidence to record before requesting deployment approval:

- Source/release version and commit; generated directory matches `documentation.py --check --website-root …` (and the final `--release` gate for a published release).
- Website's local `scripts/check.py` result and rendered 360px/1440px previews, keyboard navigation, 200% zoom, code/table scrolling and both portfolio links.
- Release notes and confirmed signed APK destination; reviewed screenshot source and experimental/version notices.

Public deployment requires owner approval of this concrete PR. Creating a PR or passing local checks does not authorize creating a website deployment release. This handoff is a prepared description, not evidence that a PR exists or that the site was published.
