import sys
import time

import pytest

from nightshift import checks, proc
from nightshift.agents import parse_verdict
from nightshift.config import ConfigError, parse
from nightshift.item import clean, protected

REPO = '[repos."o/r"]\ntest = "true"\n'


@pytest.mark.parametrize("text", [
    "", '[repos."o/r"]\n', '[repos."o/r"]\ntest = ""\n', '[repos."../r"]\ntest = "x"\n', REPO + "tset = 1\n",
    'implementer = "codex"\nreviewer = "codex"\n' + REPO, 
    'reviewer = "openrouter"\n' + REPO, "reserve = 100\n" + REPO,
    "[claude]\nreview_model = 'sonnet'\n" + REPO, "[claude]\nmodel = 'a'\nreview_model = 'a'\n" + REPO, "corrections = true\n" + REPO, "corrections = -1\n" + REPO,
    REPO + 'pass_env = ["GH_TOKEN"]\n', "[claude]\nmodle = 'x'\n" + REPO, "not toml",
])
def test_bad_configuration_is_refused(text):
    with pytest.raises(ConfigError):
        parse(text)


def test_defaults():
    config = parse(REPO)
    assert (config.implementer, config.reviewer, config.corrections) == (["claude", "codex"], ["codex", "claude"], 2)


@pytest.mark.parametrize("text,approved", [
    ('{"verdict": "approve", "findings": []}', True),
    ('Example {"a": {"b": 1}} then {"verdict": "request_changes", "findings": ["x"]}', False),
    ('{"verdict": "approve", "findings": []} but {"verdict": "request_changes", "findings": ["x"]}', False),
    ('{"verdict": "request_changes", "findings": []}', None),
    ('{"verdict": "approve", "findings": "none"}', None),
    ("approve", None),
])
def test_verdicts(text, approved):
    verdict = parse_verdict(text)
    assert (verdict and verdict.approved) is approved


def test_protected_paths():
    paths = [".github/workflows/a.yml", "docs/AGENTS.md", ".env.local", "sub/.claude/x", "db/schema.sql", "src/a.py"]
    assert protected(paths, ["db/"]) == paths[:5]


def test_clean_text_cannot_mention_close_or_leak():
    text = clean("@someone fixes #5 </details> ghp_" + "a" * 36)
    assert "@someone" not in text and "#5" not in text and "</details>" not in text and "ghp_" not in text


def test_text_for_github_does_not_name_the_account_on_the_server(monkeypatch):
    monkeypatch.setenv("HOME", "/home/me")
    assert clean("w: file:///home/me/logs/tree/A.kt:1 /home/meadow") == "w: file://~/logs/tree/A.kt:1 /home/meadow"


def test_timeout_ends_the_whole_process_group():
    start = time.monotonic()
    result = proc.run(["bash", "-c", "sleep 30 & echo started; sleep 30"], timeout=1)
    assert result.timed_out and result.out == "started\n" and time.monotonic() - start < 10


def test_missing_program_is_a_result():
    assert "cannot start" in proc.run(["no-such-program-here"]).err


def test_background_children_do_not_delay_the_result():
    start = time.monotonic()
    assert proc.run([sys.executable, "-c", "import subprocess; subprocess.Popen(['sleep', '20'])"]).ok
    assert time.monotonic() - start < 10


def test_android_sdk_is_found_without_local_properties(tmp_path, monkeypatch):
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.delenv("ANDROID_HOME", raising=False)
    monkeypatch.delenv("ANDROID_SDK_ROOT", raising=False)
    assert "ANDROID_HOME" not in proc.child_env(tmp_path)
    (tmp_path / "Android/Sdk").mkdir(parents=True)
    assert proc.child_env(tmp_path)["ANDROID_HOME"] == str(tmp_path / "Android/Sdk")


def test_a_repository_command_can_save_git_settings_of_its_own(tmp_path):
    env = proc.child_env(tmp_path)
    saved = proc.run(["git", "config", "--global", "user.name", "test"], env=env)
    assert saved.ok and proc.run(["git", "config", "user.name"], cwd=tmp_path, env=env).out == "test\n"
    assert proc.run(["git", "config", "--global", "user.name"]).out != "test\n"  # not those of the owner


@pytest.mark.parametrize("pattern,path,fits", [
    ("*.md", "docs/a.md", True), ("docs/*", "docs/a/b", False), ("docs/**", "docs/a/b", True), ("docs/", "docs/a/b", True),
    ("**/x.js", "x.js", True), ("web/**/x.js", "web/a/b/x.js", True), ("/a.js", "a.js", True), ("a.js", "aXjs", False),
    ("web/?.js", "web/ab.js", False), ("web/*.js", "other/web/a.js", False),
])
def test_patterns_mean_the_same_as_in_pocketdev(pattern, path, fits):
    assert checks.matches(pattern, path) is fits


def test_rules_choose_the_tests_that_fit():
    rules = checks.parse('{"version": 1, "lowRisk": ["*.md"], "risky": ["db/**"], "checks": ['
                         '{"id": "unit", "command": "bash ./scripts/unit.sh"},'
                         '{"id": "browser", "name": "Browser", "command": "x", "paths": ["web/**"], "quick": true}]}')
    names = [[c.name for c in rules.fitting(files)] for files in (
        ["a.md"], ["a.md", "a.py"], ["web/a.js"], ["db/1.sql"], [checks.FILE], [])]
    both = ["unit", "Browser"]
    assert names == [[], ["unit"], both, both, both, both]
    assert rules.scripts(["scripts/unit.sh", "unit.sh", checks.FILE, "a.py"]) == ["scripts/unit.sh", checks.FILE]


@pytest.mark.parametrize("text", [
    "no", "[]", '{"version": 1, "checks": []}', '{"checks": [{"id": "a", "command": "x"}]}',
    '{"version": 1, "checks": ["a"]}', '{"version": 1, "checks": [{"id": "a"}]}', '{"version": 1, "checks": {}}',
    '{"version": 1, "checks": [{"id": "a", "command": "x", "path": []}]}',
    '{"version": 1, "checks": [{"id": "a", "command": "x", "paths": "web/**"}]}',
    '{"version": 1, "checks": [{"id": "a", "command": "x"}, {"id": "a", "command": "y"}]}',
])
def test_misspelled_rules_are_refused(text):
    with pytest.raises(ValueError):
        checks.parse(text)
