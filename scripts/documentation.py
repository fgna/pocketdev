#!/usr/bin/env python3
"""Builds the product and help website from the guides in docs/. See docs/site/README.md. Needs Pandoc 3."""
import argparse
import hashlib
from html import escape
from html.parser import HTMLParser
import json
from pathlib import Path
import posixpath
import re
import shutil
import subprocess
import tempfile
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = 'https://github.com/fgna/pocketdev'
PICTURES = 'fastlane/metadata/android/en-US/images/phoneScreenshots'
REPOSITORY_ONLY = '<!-- not on the website -->'


def release(root):
    """What release.json says, together with the version of the app."""
    config = json.loads((root / 'docs/site/release.json').read_text())
    gradle = (root / 'app/build.gradle.kts').read_text()
    config['version'] = re.search(r'versionName\s*=\s*"([^"]+)"', gradle)[1]
    config['version_code'] = int(re.search(r'versionCode\s*=\s*(\d+)', gradle)[1])
    config['released'] = config['published_version'] == config['version']
    return config


def digest(root):
    """Names one state of everything a reader sees."""
    config = release(root)
    paths = [root / 'docs' / page for page in config['pages']] + [root / 'docs/site' / name for name in ('index.md', 'template.html', 'style.css')]
    paths += (root / PICTURES).glob('*.png')
    paths.append(root / f"fastlane/metadata/android/en-US/changelogs/{config['version_code']}.txt")
    result = hashlib.sha256()
    for path in sorted(paths):
        result.update(path.relative_to(root).as_posix().encode() + b'\0' + hashlib.sha256(path.read_bytes()).digest())
    return result.hexdigest()


def require_release(root):
    config = release(root)
    if not config['released']:
        raise ValueError(f"version {config['version']} is not published, release.json names {config['published_version']}")
    if config['apk_available'] is not True:
        raise ValueError('the APK of the release is not confirmed in release.json')
    if config['reviewed_sha256'] != digest(root):
        raise ValueError('guides, pictures or changelog changed since they were read for this release')


class Page(HTMLParser):
    VOID = {'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'source', 'track', 'wbr'}

    def __init__(self, content):
        super().__init__()
        self.ids, self.links, self.stack, self.errors = [], [], [], []
        self.feed(content)
        self.close()
        if self.stack:
            self.errors.append(f'not closed: {self.stack}')
        if len(self.ids) != len(set(self.ids)):
            self.errors.append('duplicate id')

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag not in self.VOID:
            self.stack.append(tag)
        if tag == 'img' and not attrs.get('alt'):
            self.errors.append('picture without description')
        if tag in ('script', 'iframe'):
            self.errors.append(f'unexpected {tag}')
        if 'id' in attrs:
            self.ids.append(attrs['id'])
        self.links += [attrs[key] for key in ('href', 'src') if attrs.get(key)]

    def handle_endtag(self, tag):
        if not self.stack or self.stack.pop() != tag:
            self.errors.append(f'unexpected closing tag: {tag}')


def check(output):
    output = output.resolve()
    pages = {path: Page(path.read_text()) for path in output.rglob('*.html')}
    for path, page in pages.items():
        errors = list(page.errors)
        for link in page.links:
            url = urlsplit(link)
            if url.scheme or url.netloc:
                if url.scheme not in ('https', 'http', 'mailto'):
                    errors.append(f'unexpected link {link}')
                continue
            target = (path.parent / unquote(url.path)).resolve() if url.path else path
            if not target.is_relative_to(output) or not target.is_file():
                errors.append(f'missing target of {link}')
            elif url.fragment and (target not in pages or unquote(url.fragment) not in pages[target].ids):
                errors.append(f'missing section of {link}')
        if errors:
            raise ValueError(f"{path.relative_to(output)}: {', '.join(errors)}")


def pandoc(text, source, target):
    try:
        return subprocess.run(['pandoc', '--from', source, '--to', target, '--wrap=none', '--no-highlight'],
                              input=text, text=True, capture_output=True, check=True).stdout
    except FileNotFoundError as error:
        raise ValueError('Pandoc 3 is needed to build the website, see docs/site/README.md') from error
    except subprocess.CalledProcessError as error:
        raise ValueError(error.stderr) from error


def notice(config):
    version, published = config['version'], config['published_version']
    if config['released']:
        text = f'<strong>PocketDev {version}.</strong>'
    else:
        text = f'<strong>These pages describe PocketDev {version}, which is not released yet.</strong> Some of it may be missing in {published}, the latest release.'
    text += f' <a href="{REPOSITORY}/releases/tag/v{published}">What is new in {published}</a>'
    if config['apk_available']:
        text += f' · <a href="{REPOSITORY}/releases/download/v{published}/PocketDev-{published}.apk">Download {published}</a>'
    return f'<p>{text}</p>'


def build(root, output):
    config = release(root)
    pages = {root / 'docs' / name: 'help/index.html' if name == 'README.md' else f'help/{Path(name).stem}.html' for name in config['pages']}
    pages[root / 'docs/site/index.md'] = 'index.html'
    template = (root / 'docs/site/template.html').read_text()
    branch = f"v{config['version']}" if config['released'] else 'main'
    (output / 'help').mkdir(parents=True)

    for source, destination in pages.items():
        product = destination == 'index.html'
        headings = []

        def address(link):
            """Guides link to each other, everything else in the repository is shown there."""
            url = urlsplit(link)
            if product or url.scheme or url.netloc or not url.path:
                return link
            target = (source.parent / unquote(url.path)).resolve()
            if not target.is_relative_to(root.resolve()) or not target.exists():
                raise ValueError(f'{source.name}: missing target of {link}')
            if target in pages:
                path = posixpath.relpath(pages[target], posixpath.dirname(destination))
            else:
                path = f"{REPOSITORY}/{'tree' if target.is_dir() else 'blob'}/{branch}/{target.relative_to(root.resolve()).as_posix()}"
            return path + (f'#{url.fragment}' if url.fragment else '')

        def visit(node):
            if isinstance(node, dict):
                kind, content = node.get('t'), node.get('c')
                if kind == 'Link':
                    content[-1][0] = address(content[-1][0])
                if kind == 'Header' and content[0] == 2:
                    words = ''.join(part['c'] if part['t'] == 'Str' else part['c'][1] if part['t'] == 'Code' else ' ' for part in content[2])
                    headings.append((content[1][0], words))
                visit(content)
            elif isinstance(node, list):
                for child in node:
                    visit(child)

        text = source.read_text().split(REPOSITORY_ONLY)[0]
        tree = json.loads(pandoc(text, 'gfm', 'json'))
        visit(tree['blocks'])
        body = pandoc(json.dumps(tree), 'json', 'html5')
        # Wide tables and code scroll on a phone, also with a keyboard.
        body = body.replace('<table>', '<div class="table-scroll" tabindex="0" role="region" aria-label="Table"><table>').replace('</table>', '</table></div>')
        body = re.sub(r'<pre(?=[\s>])', '<pre tabindex="0"', body)
        contents = ''
        if not product and headings:
            items = ''.join(f'<li><a href="#{escape(anchor)}">{escape(words)}</a></li>' for anchor, words in headings)
            contents = f'<details class="toc" open><summary>On this page</summary><ul>{items}</ul></details>'
        values = {
            'TITLE': 'PocketDev · fgna labs' if product else escape(text.splitlines()[0].lstrip('# ')) + ' · PocketDev',
            'PREFIX': '' if product else '../', 'RELEASE': notice(config), 'TOC': contents, 'BODY': body,
        }
        (output / destination).write_text(re.sub(r'@@([A-Z]+)@@', lambda match: values[match[1]], template))

    shutil.copyfile(root / 'docs/site/style.css', output / 'style.css')
    (output / 'assets').mkdir()
    for name in set(re.findall(r'assets/([\w.-]+)', (root / 'docs/site/index.md').read_text())):
        shutil.copyfile(root / PICTURES / name, output / 'assets' / name)
    check(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--digest', action='store_true', help='only name the state of guides and pictures, for release.json')
    parser.add_argument('--release', action='store_true', help='fail unless the pages were read for the published version')
    arguments = parser.parse_args()
    try:
        if arguments.digest:
            return print(digest(ROOT))
        if arguments.release:
            require_release(ROOT)
        with tempfile.TemporaryDirectory() as temporary:
            build(ROOT, Path(temporary) / 'pocketdev')
            output = ROOT / 'build/site/pocketdev'
            # Only after everything worked, and without pages from before.
            shutil.rmtree(output, ignore_errors=True)
            shutil.copytree(Path(temporary) / 'pocketdev', output)
        print(f'The website is in {output.relative_to(ROOT)}')
    except (ValueError, KeyError, OSError) as error:
        parser.exit(1, f'The website is not ready: {error}\n')


if __name__ == '__main__':
    main()
