"""Offline release/site regression tests; run with python3 -m unittest discover -s scripts/tests."""
import importlib.util
import json
from pathlib import Path
import shutil
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location('documentation', Path(__file__).parents[1] / 'documentation.py')
site = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(site)
ROOT = Path(__file__).resolve().parents[2]


class DocumentationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        shutil.copytree(ROOT / 'docs', self.root / 'docs')
        for name in ('app/build.gradle.kts', 'fastlane/metadata/android/en-US/changelogs/6.txt', 'RELEASING.md', 'README.md', 'LICENSE', 'server/nightshift/README.md'):
            target = self.root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, target)
        (self.root / 'app/build.gradle.kts').write_text('versionName = "1.3.0"\nversionCode = 6\n')
        self.config(version='1.3.0', version_code=6, status='unreleased', published_version='1.2.0', apk_available=False)
        self.reviewed()
        self.output = self.root / 'output'

    def config(self, **changes):
        path = self.root / 'docs/site/release.json'
        data = json.loads(path.read_text())
        data.update(changes)
        path.write_text(json.dumps(data))
        return data

    def reviewed(self):
        self.config(reviewed_sha256=site.review_digest(self.root))

    def test_build_real_guides_and_check_every_local_link_and_fragment(self):
        site.build(self.root, self.output)
        site.check_links(self.output)
        product = (self.output / 'index.html').read_text()
        self.assertIn('1.3.0', product)
        self.assertIn('unreleased', product)
        self.assertIn('1.2.0', product)
        self.assertNotIn('releases/download/v1.3.0', product)
        self.assertNotIn('<script', product)
        self.assertTrue((self.output / 'help/files.html').is_file())
        self.assertTrue((self.output / 'assets/site-overview.png').is_file())
        self.assertTrue((self.output / 'assets/site-branches.png').is_file())
        help_page = (self.output / 'help/index.html').read_text()
        self.assertIn('checks-before-merge.html', help_page)
        self.assertNotIn('href="checks-before-merge.md', help_page)
        self.assertIn('https://github.com/fgna/pocketdev/blob/main/RELEASING.md', help_page)
        checks = (self.output / 'help/checks-before-merge.html').read_text()
        self.assertIn('"required"', checks.replace('&quot;', '"'))
        self.assertIn('<table', checks if '<table' in checks else help_page)

    def test_stale_version_name_and_code_are_rejected(self):
        for old, new in [('1.3.0', '1.3.1'), ('versionCode = 6', 'versionCode = 7')]:
            with self.subTest(value=new):
                path = self.root / 'app/build.gradle.kts'
                original = path.read_text()
                path.write_text(original.replace(old, new))
                with self.assertRaisesRegex(ValueError, 'version'):
                    site.validate_release(self.root)
                path.write_text(original)

    def test_doc_screenshot_and_changelog_changes_require_new_review(self):
        for name in ('docs/get-apk.md', 'docs/assets/site-overview.png', 'fastlane/metadata/android/en-US/changelogs/6.txt'):
            with self.subTest(path=name):
                path = self.root / name
                original = path.read_bytes()
                path.write_bytes(original + b' changed')
                with self.assertRaisesRegex(ValueError, 'review'):
                    site.validate_release(self.root)
                path.write_bytes(original)

    def test_missing_source_and_wrong_cross_page_fragment_fail(self):
        path = self.root / 'docs/getting-started.md'
        original = path.read_text()
        for link in ('[missing](missing.md)', '[bad heading](get-apk.md#there-is-no-such-heading)'):
            with self.subTest(link=link):
                path.write_text(original + '\n' + link + '\n')
                self.reviewed()
                with self.assertRaisesRegex(ValueError, 'missing|fragment'):
                    site.build(self.root, self.output)

    def test_release_gate_requires_published_version_asset_and_website_copy(self):
        with self.assertRaisesRegex(ValueError, 'unreleased'):
            site.validate_release(self.root, release=True)
        self.config(status='released')
        with self.assertRaisesRegex(ValueError, 'published'):
            site.validate_release(self.root, release=True)
        self.config(published_version='1.3.0')
        with self.assertRaisesRegex(ValueError, 'APK'):
            site.validate_release(self.root, release=True)
        self.config(apk_available=True)
        site.validate_release(self.root, release=True)
        site.build(self.root, self.output)
        website = self.root / 'website'
        shutil.copytree(self.output, website / 'pocketdev')
        for language in ('de', 'en'):
            page = website / language / 'index.html'
            page.parent.mkdir()
            page.write_text('<a href="../pocketdev/">PocketDev</a>')
        site.verify_website(self.output, website)
        (website / 'pocketdev/help/get-apk.html').write_text('old release')
        with self.assertRaisesRegex(ValueError, 'synchron'):
            site.verify_website(self.output, website)
        shutil.copyfile(self.output / 'help/get-apk.html', website / 'pocketdev/help/get-apk.html')
        (website / 'en/index.html').write_text('<a href="https://github.com/fgna/pocketdev">Source</a>')
        with self.assertRaisesRegex(ValueError, 'portfolio'):
            site.verify_website(self.output, website)

    def test_html_validator_catches_missing_asset_duplicate_id_and_inaccessible_image(self):
        self.output.mkdir()
        for body, message in [('<a href="lost.css">Link</a>', 'missing'), ('<h2 id="a">A</h2><p id="a">B</p>', 'duplicate'), ('<img src="image.webp">', 'alt')]:
            with self.subTest(body=body):
                (self.output / 'index.html').write_text('<html lang="en"><head><title>Test</title></head><body><main><h1>Test</h1>' + body + '</main></body></html>')
                with self.assertRaisesRegex(ValueError, message):
                    site.check_links(self.output)


if __name__ == '__main__':
    unittest.main()
