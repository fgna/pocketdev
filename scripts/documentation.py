#!/usr/bin/env python3
"""Build/check the shared Markdown help. Requires Python 3 and Pandoc 3; no web dependencies."""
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
SEMVER = r'\d+\.\d+\.\d+'


def metadata(root):
    return json.loads((root / 'docs/site/release.json').read_text())


def sources(root):
    config = metadata(root)
    return sorted({root / 'docs' / name for name in config['pages']} | {
        root / 'docs/site/index.md', root / 'docs/site/template.html', root / 'docs/site/style.css',
        root / f"fastlane/metadata/android/en-US/changelogs/{config['version_code']}.txt",
    } | {root / 'docs/assets' / name for name in config['images']})


def review_digest(root):
    digest = hashlib.sha256()
    for path in sources(root):
        if not path.is_file():
            raise ValueError(f'missing documentation source: {path.relative_to(root)}')
        digest.update(path.relative_to(root).as_posix().encode() + b'\0' + path.read_bytes() + b'\0')
    return digest.hexdigest()


def validate_release(root, release=False):
    config = metadata(root)
    gradle = (root / 'app/build.gradle.kts').read_text()
    version = re.search(r'versionName\s*=\s*"([^"]+)"', gradle).group(1)
    code = int(re.search(r'versionCode\s*=\s*(\d+)', gradle).group(1))
    if (config['version'], config['version_code']) != (version, code):
        raise ValueError('site version/version code differs from app/build.gradle.kts')
    if not all(re.fullmatch(SEMVER, config[key]) for key in ('version', 'published_version')):
        raise ValueError('invalid version metadata')
    if config['status'] not in ('unreleased', 'released'):
        raise ValueError('status must be unreleased or released')
    if tuple(map(int, config['published_version'].split('.'))) > tuple(map(int, version.split('.'))):
        raise ValueError('published version is newer than the guide version')
    if config['reviewed_sha256'] != review_digest(root):
        raise ValueError('documentation/screenshot/changelog review is stale; follow docs/site/README.md')
    if release or config['status'] == 'released':
        if config['status'] != 'released':
            raise ValueError('guide is still unreleased')
        if config['published_version'] != version:
            raise ValueError('published version differs from the release guide')
        if config['apk_available'] is not True:
            raise ValueError('release APK availability must be confirmed')
    return config


class Page(HTMLParser):
    """Structural and local-link checks, including fragments on other pages."""
    VOID = {'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'param', 'source', 'track', 'wbr'}

    def __init__(self, content):
        super().__init__(convert_charrefs=True)
        self.ids, self.links, self.tags, self.stack, self.errors = [], [], set(), [], []
        self.feed(content)
        self.close()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        self.tags.add(tag)
        if tag not in self.VOID:
            self.stack.append(tag)
        if tag == 'html' and not attrs.get('lang'):
            self.errors.append('html without lang')
        if tag == 'img' and not attrs.get('alt'):
            self.errors.append('image without alt')
        if tag in ('script', 'iframe'):
            self.errors.append('unexpected script/iframe in static help')
        if 'id' in attrs:
            self.ids.append(attrs['id'])
        for key in ('href', 'src', 'poster'):
            if attrs.get(key):
                self.links.append(attrs[key])

    def handle_endtag(self, tag):
        if not self.stack or self.stack.pop() != tag:
            self.errors.append(f'unexpected closing tag: {tag}')

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)
        if tag not in self.VOID:
            self.handle_endtag(tag)


def check_links(output):
    pages = {path.resolve(): Page(path.read_text()) for path in output.rglob('*.html')}
    if not pages:
        raise ValueError('missing HTML output')
    for path, page in pages.items():
        label = path.relative_to(output.resolve())
        if page.errors or page.stack:
            raise ValueError(f'{label}: {page.errors or page.stack}')
        if not {'html', 'title', 'main', 'h1'} <= page.tags:
            raise ValueError(f'{label}: missing document landmarks/title')
        if len(page.ids) != len(set(page.ids)):
            raise ValueError(f'{label}: duplicate id')
        for link in page.links:
            url = urlsplit(link)
            if url.scheme or url.netloc:
                if url.scheme not in ('https', 'http', 'mailto'):
                    raise ValueError(f'{label}: unexpected link scheme {link}')
                continue
            target = (path.parent / unquote(url.path)).resolve() if url.path else path
            if target.is_dir():
                target /= 'index.html'
            if not target.is_relative_to(output.resolve()) or not target.is_file():
                raise ValueError(f'{label}: missing local link {link}')
            if url.fragment and (target not in pages or unquote(url.fragment) not in pages[target].ids):
                raise ValueError(f'{label}: missing fragment {link}')


def pandoc(text, source_format, target_format):
    try:
        result = subprocess.run(['pandoc', '--from', source_format, '--to', target_format, '--wrap=none', '--no-highlight'],
                                input=text, text=True, capture_output=True, check=True)
    except FileNotFoundError as error:
        raise ValueError('Install Pandoc 3 to build the site (see docs/site/README.md)') from error
    except subprocess.CalledProcessError as error:
        raise ValueError(error.stderr) from error
    return result.stdout


def release_notice(config):
    version, published = config['version'], config['published_version']
    notes = f'{REPOSITORY}/releases/tag/v{published}'
    if config['status'] == 'unreleased':
        text = f'<strong>Source guide {version} — unreleased.</strong> These instructions and screenshots describe development source; features may be absent from the published APK.'
    else:
        text = f'<strong>PocketDev {version}</strong> · Android version code {config["version_code"]}. These guides match this release.'
    text += f' <a href="{notes}">Published release {published}: notes</a>.'
    if config['apk_available']:
        text += f' <a href="{REPOSITORY}/releases/download/v{published}/PocketDev-{published}.apk">Download APK {published}</a>.'
    else:
        text += ' No APK asset is confirmed for that release. <a href="https://github.com/fgna/pocketdev/releases">Check releases for downloads</a>.'
    return f'<p>{text}</p>'


def build(root, output):
    config = validate_release(root)
    output.mkdir(parents=True, exist_ok=True)
    pages = {root / 'docs' / name: Path('help') / ('index.html' if name == 'README.md' else Path(name).with_suffix('.html')) for name in config['pages']}
    pages[root / 'docs/site/index.md'] = Path('index.html')
    template = (root / 'docs/site/template.html').read_text()
    ref = f"v{config['version']}" if config['status'] == 'released' else 'main'
    for source, destination in pages.items():
        tree = json.loads(pandoc(source.read_text(), 'gfm', 'json'))
        headings = []

        def rewrite(node):
            if isinstance(node, dict):
                kind, content = node.get('t'), node.get('c')
                if kind in ('Link', 'Image'):
                    url = urlsplit(content[-1][0])
                    if not url.scheme and not url.netloc and url.path and source.name != 'index.md':
                        target = (source.parent / unquote(url.path)).resolve()
                        if not target.is_relative_to(root.resolve()) or not target.exists():
                            raise ValueError(f'{source.name}: missing source link {url.path}')
                        if target in pages:
                            link = posixpath.relpath(pages[target], destination.parent)
                        elif target.is_relative_to(root / 'docs/assets'):
                            link = posixpath.relpath(Path('assets') / target.name, destination.parent)
                        else:
                            section = 'tree' if target.is_dir() else 'blob'
                            link = f'{REPOSITORY}/{section}/{ref}/{target.relative_to(root).as_posix()}'
                        content[-1][0] = link + ('#' + url.fragment if url.fragment else '')
                if kind == 'Header' and content[0] == 2:
                    title = ''.join(part['c'] if part['t'] in ('Str', 'Code') and isinstance(part['c'], str) else ' ' for part in content[2]).strip()
                    headings.append((content[1][0], title))
                for value in node.values():
                    rewrite(value)
            elif isinstance(node, list):
                for value in node:
                    rewrite(value)

        rewrite(tree)
        body = pandoc(json.dumps(tree), 'json', 'html5')
        # Tables and code blocks stay usable on narrow displays and with a keyboard.
        body = body.replace('<table>', '<div class="table-scroll" tabindex="0" role="region" aria-label="Reference table"><table>').replace('</table>', '</table></div>')
        body = re.sub(r'<pre(\s[^>]*)?>', lambda m: '<pre tabindex="0"' + (m[1] or '') + '>', body)
        title = 'PocketDev' if source.name == 'index.md' else source.read_text().splitlines()[0].lstrip('# ')
        toc = ''
        if destination != Path('index.html') and headings:
            links = ''.join(f'<li><a href="#{escape(anchor, quote=True)}">{escape(title)}</a></li>' for anchor, title in headings)
            toc = f'<details class="toc" open><summary>On this page</summary><ul>{links}</ul></details>'
        prefix = '../' if destination.parent == Path('help') else ''
        replacements = {'TITLE': escape(title), 'PREFIX': prefix, 'RELEASE': release_notice(config), 'TOC': toc, 'BODY': body}
        html = re.sub(r'@@(TITLE|PREFIX|RELEASE|TOC|BODY)@@', lambda m: replacements[m[1]], template)
        path = output / destination
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(html)
    (output / 'assets').mkdir(exist_ok=True)
    for name in config['images']:
        shutil.copyfile(root / 'docs/assets' / name, output / 'assets' / name)
    shutil.copyfile(root / 'docs/site/style.css', output / 'style.css')
    (output / 'release.json').write_text(json.dumps({key: config[key] for key in ('version', 'version_code', 'status', 'published_version', 'reviewed_sha256')}, indent=2) + '\n')
    check_links(output)


def files(directory):
    return {path.relative_to(directory): path.read_bytes() for path in directory.rglob('*') if path.is_file()}


def verify_website(output, website):
    if files(output) != files(website / 'pocketdev'):
        raise ValueError('website /pocketdev/ is not synchronized with this source; regenerate and replace it')
    for language in ('de', 'en'):
        path = website / language / 'index.html'
        if not path.is_file() or not any(link in ('../pocketdev/', '/pocketdev/', '../pocketdev/index.html') for link in Page(path.read_text()).links):
            raise ValueError(f'missing {language} portfolio link to /pocketdev/')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='build and validate in a temporary directory')
    parser.add_argument('--review-digest', action='store_true', help='print digest after reviewing guides, screenshots and release notes')
    parser.add_argument('--output', type=Path, default=ROOT / 'build/pocketdev-site/pocketdev')
    parser.add_argument('--release', action='store_true', help='require published release metadata and synchronized website')
    parser.add_argument('--website-root', type=Path, help='local website sites/ directory to compare, never modify')
    args = parser.parse_args()
    try:
        if args.review_digest:
            print(review_digest(ROOT))
            return
        validate_release(ROOT, release=args.release)
        if args.release and not args.website_root:
            raise ValueError('--release requires --website-root for website/portfolio synchronization')
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary) / 'pocketdev'
            build(ROOT, output)
            if args.website_root:
                verify_website(output, args.website_root)
            if not args.check:
                # Replace only after a successful build, so removed pages cannot survive a release.
                if args.output.exists():
                    if args.output.is_symlink() or not (args.output / 'release.json').is_file():
                        raise ValueError('output directory is not a generated PocketDev site; choose an empty destination')
                    shutil.rmtree(args.output)
                shutil.copytree(output, args.output)
    except (ValueError, KeyError, OSError) as error:
        parser.exit(1, f'Documentation check failed: {error}\n')


if __name__ == '__main__':
    main()
