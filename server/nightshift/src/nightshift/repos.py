"""Add a repository to the configuration and find out how it is tested."""
from __future__ import annotations

import base64
import json
import os
import re
from pathlib import Path

from nightshift import checks, config as config_mod
from nightshift.config import ConfigError
from nightshift.github import GitHubError

GRADLE = ('agent_write = ["~/.gradle"]\n'
          'agent_domains = ["services.gradle.org", "plugins.gradle.org", "repo.maven.apache.org", "dl.google.com"]\n')


def _names(gh, slug: str, folder: str = "") -> set[str]:
    return {entry["name"] for entry in gh.contents(slug, folder)}


def detect(gh, slug: str) -> tuple[list[str], list[str]]:
    """Setup and test commands, guessed from the files on the default branch."""
    root, setup, test = _names(gh, slug), [], []
    if ".pocketdev" in root and "checks.json" in _names(gh, slug, ".pocketdev"):
        try:
            rules = checks.parse(base64.b64decode(gh.contents(slug, checks.FILE)["content"]))
        except (ValueError, KeyError) as exc:
            raise ConfigError(f"{checks.FILE} in {slug} is invalid: {exc}") from None
        if required := [c.command for c in rules.checks if c.required]:
            return [rules.setup] if rules.setup else [], required
    if "gradlew" in root:
        test.append("./gradlew testDebugUnitTest assembleDebug" if "app" in root else "./gradlew test")
    elif "android" in root and "gradlew" in _names(gh, slug, "android"):
        test.append("(cd android && ./gradlew testDebugUnitTest assembleDebug)")
    if "package.json" in root:
        text = base64.b64decode(gh.contents(slug, "package.json")["content"])
        scripts = json.loads(text).get("scripts") or {}
        commands = [c for name, c in (("test", "npm test"), ("build", "npm run build")) if name in scripts]
        if commands:
            setup.append("npm ci" if "package-lock.json" in root else "npm install")
            test += commands
    if "pyproject.toml" in root:
        setup.append("python3 -m venv .venv && .venv/bin/pip install -q -e . pytest")
        test.append(".venv/bin/python -m pytest")
    elif "tests" in root and any(name.endswith(".py") for name in _names(gh, slug, "tests")):
        test.append("python3 -m unittest discover -s tests")
    return setup, test


def add(gh, slug: str, test: str = "", setup: str = "", merge: bool = True) -> str:
    """Append the repository to the configuration file and say what was added."""
    path: Path = config_mod.path()
    text = path.read_text() if path.exists() else ""
    if text and slug in config_mod.parse(text).repos:
        raise ConfigError(f"{slug} is already in {path}")
    if not test:
        try:
            found, tests = detect(gh, slug)
        except (GitHubError, ValueError, KeyError) as exc:
            raise ConfigError(f"could not look at {slug}: {exc}") from None
        if not tests:
            raise ConfigError(f"no known test setup in {slug}. Add the test command: "
                              f"nightshift add {slug} 'COMMAND'")
        setup, test = setup or " && ".join(found), " && ".join(tests)
    block = f"[repos.{json.dumps(slug)}]\n"
    block += f"setup = {json.dumps(setup)}\n" if setup else ""
    block += f"test = {json.dumps(test)}\n" + (GRADLE if "gradlew" in test else "")
    block += "" if merge else "merge = false\n"
    _write(path, f"{text.rstrip()}\n\n{block}".lstrip())
    return f"{block}Added to {path}. Next: nightshift test --repo {slug}"


def _write(path: Path, new: str) -> None:
    config_mod.parse(new)  # never write a file the next run cannot read
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(f".{os.getpid()}")
    temporary.write_text(new)
    temporary.replace(path)


def _section(slug: str) -> str:
    """Matches the head and the lines of a repository in the configuration file."""
    return rf"""(?m)(^\[\s*repos\s*\.\s*["']{re.escape(slug)}["']\s*\].*\n?)((?:(?!\[).*\n?)*)"""


def automerge(slug: str, on: bool) -> str:
    """Whether finished items of the repository are merged without the owner. Nothing else in the file changes."""
    path: Path = config_mod.path()
    text = path.read_text() if path.exists() else ""
    if not text or slug not in (known := config_mod.parse(text).repos):
        raise ConfigError(f"{slug} is not in {path}")
    value = str(on).lower()

    def change(section: re.Match) -> str:
        lines, found = re.subn(r"(?m)^(\s*merge\s*=\s*)(?:true|false)\b", rf"\g<1>{value}", section[2])
        return section[1].rstrip("\n") + "\n" + (lines if found else f"merge = {value}\n{lines}")

    new = re.sub(_section(slug), change, text)
    known[slug].merge = on
    try:
        changed = config_mod.parse(new).repos == known
    except ConfigError:
        changed = False
    if not changed:
        raise ConfigError(f"merge could not be set for {slug}. Change it in {path}")
    _write(path, new)
    return f"{slug}: finished items are {'merged automatically' if on else 'left for you to merge'}."


def remove(slug: str) -> str:
    """Delete the repository from the configuration file. The previous file stays as a backup."""
    path: Path = config_mod.path()
    text = path.read_text() if path.exists() else ""
    if not text or slug not in (known := config_mod.parse(text).repos):
        raise ConfigError(f"{slug} is not in {path}")
    if len(known) == 1:
        raise ConfigError(f"{slug} is the only repository. Add another one first")
    new = re.sub(_section(slug), "", text)
    if list(config_mod.parse(new).repos) != [name for name in known if name != slug]:
        raise ConfigError(f"{slug} could not be removed. Delete it in {path}")
    path.with_suffix(".toml.bak").write_text(text)
    _write(path, new)
    return f"Removed {slug}. The previous file is {path}.bak"
