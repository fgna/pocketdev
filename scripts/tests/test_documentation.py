"""python3 -m unittest discover -s scripts/tests. Needs Pandoc, so it belongs to the release and not to the unit tests of the app."""
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
import documentation as site


class DocumentationTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name) / 'repository'
        shutil.copytree(ROOT, self.root, ignore=shutil.ignore_patterns('.git', '.gradle', 'build', 'src'))
        (self.root / 'app').mkdir(exist_ok=True)
        (self.root / 'app/build.gradle.kts').write_text('versionCode = 6\nversionName = "1.3.0"\n')
        self.output = Path(temporary.name) / 'pocketdev'
        self.config(published_version='1.2.0', apk_available=False, reviewed_sha256='')

    def config(self, **changes):
        path = self.root / 'docs/site/release.json'
        path.write_text(json.dumps(json.loads(path.read_text()) | changes))

    def test_guides_become_linked_pages_that_name_their_version(self):
        site.build(self.root, self.output)
        product, help_page = ((self.output / name).read_text() for name in ('index.html', 'help/index.html'))
        self.assertIn('1.3.0, which is not released yet', product)
        self.assertNotIn('releases/download', product)
        self.assertTrue((self.output / 'assets/1.png').is_file())
        self.assertIn('href="checks-before-merge.html"', help_page)
        self.assertIn('https://github.com/fgna/pocketdev/blob/main/RELEASING.md', help_page)
        self.assertNotIn('acceptance walkthrough', (self.output / 'help/file-exchange.html').read_text())

    def test_broken_links_are_found(self):
        guide = self.root / 'docs/servers.md'
        text = guide.read_text()
        for link, reason in (('[a](lost.md)', 'target'), ('[b](get-apk.md#lost)', 'section')):
            with self.subTest(link=link):
                guide.write_text(f'{text}\n{link}\n')
                with self.assertRaisesRegex(ValueError, f'missing {reason}'):
                    site.build(self.root, self.output)
                shutil.rmtree(self.output, ignore_errors=True)

    def test_a_release_needs_its_version_its_apk_and_a_reading(self):
        for changes, reason in (({}, 'not published'), ({'published_version': '1.3.0'}, 'APK'), ({'apk_available': True}, 'changed since')):
            self.config(**changes)
            with self.assertRaisesRegex(ValueError, reason):
                site.require_release(self.root)
        self.config(reviewed_sha256=site.digest(self.root))
        site.require_release(self.root)
        with (self.root / 'docs/servers.md').open('a') as guide:
            guide.write('\nOne more line.\n')
        with self.assertRaisesRegex(ValueError, 'changed since'):
            site.require_release(self.root)


if __name__ == '__main__':
    unittest.main()
