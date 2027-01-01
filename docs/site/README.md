# Product and help website

The website has a product page and the help. The help is made from the same guides in `docs/` that the app opens, so there is no second copy to maintain. Nothing here publishes anything.

- `index.md` is the product page, `template.html` and `style.css` are its look. It needs no JavaScript, remote fonts or analytics.
- `release.json` lists the guides that belong to the website. A new guide for users goes there and into [the index](../README.md). Links to all other documents lead to the repository.
- The pictures are the store pictures in `fastlane/metadata/android/en-US/images/phoneScreenshots`.
- What follows the line `<!-- not on the website -->` in a guide stays in the repository.

## Build and look at it

This needs Python 3 and Pandoc 3 (`apt install pandoc`). Neither the app nor its unit tests need them.

```sh
python3 scripts/documentation.py
python3 -m http.server 8080 --bind 127.0.0.1 --directory build/site
```

Then open `http://127.0.0.1:8080/pocketdev/`. The script stops at missing files, broken links between the pages, pictures without a description and broken HTML. It does not try links to other websites. Its own tests run with `python3 -m unittest discover -s scripts/tests`.

As long as the version in `app/build.gradle.kts` is not published, every page says so.

## For every release

Do this after the release and its signed APK are published:

1. Read the guides, the product page and the pictures against the released app. Describe only what it can do.
2. In `release.json`, set `published_version` to the release, and `apk_available` to `true` once the APK is attached to it.
3. Run `python3 scripts/documentation.py --digest` and enter the result as `reviewed_sha256`. It says that exactly this text and these pictures were read.
4. Run `python3 scripts/documentation.py --release`. It fails if the version is not published, the APK is missing or something changed after it was read.
5. Look at the pages at the width of a phone and of a desktop.
6. Replace the directory `pocketdev` of the website with `build/site/pocketdev`, compare both with `diff -r` and ask the owner before it goes online.

Changing a guide between releases needs none of this.
