"""What the owner does from the phone: start, stop, answer, merge, move up, add."""
import base64
import json
import os
import signal
import subprocess
import sys
import time

import pytest
from conftest import APPROVE, sh
from test_board import make, untagged
from test_quota import WRITE, limits

from nightshift import cli, config, control, proc, repos
from nightshift.config import ConfigError
from nightshift.quota import Quota


def test_unfinished_work_is_saved_and_completed_later(world):
    world.gh.add(7)
    world.run(claude=[{"shell": "echo half > new", "limits": limits(1, status="rejected", reset=90_000),
                       "answer": "limit"}])
    assert world.code == 1 and world.gh.labels(7) == ["nightshift"] and not world.gh.prs
    assert world.show("nightshift/issue-7:new") == "half"
    (world.data / "quota-claude.json").unlink()
    row = world.run(claude=[{"shell": "echo whole > new"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and world.show("main:new") == "whole"
    assert "earlier work" in world.calls[1]["prompt"]


def test_unfinished_work_with_a_credential_stays_local(world):
    world.gh.add(7)
    world.run(claude=[{"shell": f"echo ghp_{'a' * 36} > new", "limits": limits(1, status="rejected", reset=90_000)}])
    assert "issue-7" not in sh("git branch", world.remote)


@pytest.mark.parametrize("program", ["claude", "opencode"])
def test_stopping_a_run_saves_the_work_and_removes_the_worktree(world, tmp_path, program):
    if program == "opencode":
        world.settings += 'implementer = "local"\nreviewer = "codex"\n[local]\nmodel = "qwen"\nllama_url = "http://127.0.0.1:8080/v1"\n'
    world.gh.add(7)
    (world.state / f"{program}.json").write_text(json.dumps([{"shell": "echo half > new; touch ../started; sleep 60"}]))
    script = tmp_path / "go.py"
    script.write_text(f"""
import signal, sys
sys.path[:0] = {sys.path!r}
from conftest import FakeGitHub
from nightshift import cli, config
gh = FakeGitHub({str(world.remote)!r}); gh.add(7)
cli.GitHub = lambda: gh
sys.exit(cli.main(["run"]))
""")
    (tmp_path / "c.toml").write_text(world.settings + '[repos."o/r"]\n' + world.repo)
    env = {**os.environ, "NIGHTSHIFT_CONFIG": str(tmp_path / "c.toml"), "NIGHTSHIFT_DATA": str(world.data)}
    process = subprocess.Popen([sys.executable, str(script)], env=env)
    end = time.time() + 30
    while not list((world.data / "logs").glob("*/started")) and time.time() < end:
        time.sleep(0.1)
    process.send_signal(signal.SIGTERM)
    assert process.wait(30) == 130
    assert world.show("nightshift/issue-7:new") == "half"
    assert not list((world.data / "logs").glob("*/tree")) and not control.run_active(world.data)


def test_items_queued_during_a_run_are_included_and_next_comes_first(world, monkeypatch):
    for number in (7, 8):
        world.gh.add(number)
    world.gh.add_label("o/r", 8, "nightshift-next")
    merge = world.gh.merge

    def merge_and_queue(*args):
        merge(*args)
        world.gh.add(9)
        monkeypatch.setattr(world.gh, "merge", merge)

    monkeypatch.setattr(world.gh, "merge", merge_and_queue)
    world.run(claude=[{"shell": f"echo x > new{n}"} for n in range(3)], codex=[APPROVE] * 3)
    done = [r["number"] for r in cli.records(world.data) if r["outcome"] == "merged"]
    assert done == [8, 7, 9] and world.gh.labels(8) == ["nightshift-merged"]


def test_one_unreachable_repository_does_not_end_the_run(world, monkeypatch):
    world.gh.add(7)
    queue = world.gh.queue

    def broken(slug, label):
        if slug == "o/gone":
            raise cli.GitHubError("HTTP 404")
        return queue(slug, label)

    monkeypatch.setattr(world.gh, "queue", broken)
    world.settings += '[repos."o/gone"]\ntest = "true"\n'
    assert world.run(claude=[WRITE], codex=[APPROVE])["outcome"] == "merged"
    assert "o/gone: HTTP 404" in world.out


@pytest.mark.parametrize("late", [False, True])
def test_automatic_merging_can_be_turned_off_during_a_run(world, tmp_path, monkeypatch, late):
    path = tmp_path / "live.toml"
    path.write_text('[repos."o/r"]\n' + world.repo)
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    world.gh.add(7)
    pull = world.gh.pull
    if late:  # while it waits for GitHub
        monkeypatch.setattr(world.gh, "pull", lambda *args: (repos.automerge("o/r", False), pull(*args))[1])
    else:
        monkeypatch.setattr(world.gh, "create_pull", lambda *args, create=world.gh.create_pull: (repos.automerge("o/r", False), create(*args))[1])
    assert world.run(claude=[WRITE], codex=[APPROVE])["code"] == "manual" and not world.gh.merged
    assert make(world)[1].state()["manual"] == []


def test_ready_item_is_merged_from_the_board_but_only_the_reviewed_commit(world):
    world.gh.add(7)
    world.repo += "merge = false\n"
    assert world.run(claude=[WRITE], codex=[APPROVE])["code"] == "manual"
    _, found = make(world)
    state = found.state()
    card = next(c for c in state["cards"] if c["number"] == 7)
    assert card["ready"] and not world.gh.merged
    assert state["manual"] == [] and make(world, "merge = false\n")[1].state()["manual"] == ["o/r"]
    reviewed = sh("git rev-parse nightshift/issue-7", world.remote)
    world.push("nightshift/issue-7", "echo late > late")
    with pytest.raises(ValueError, match="changed since"):
        found.merge("o/r", 7)
    sh(f"git update-ref refs/heads/nightshift/issue-7 {reviewed}", world.remote)
    world.gh.prs[100]["title"] = "Task"
    world.gh.merge_state = "dirty"
    with pytest.raises(ValueError, match="dirty"):
        found.merge("o/r", 7)
    world.gh.merge_state = "clean"
    found.merge("o/r", 7)
    assert world.gh.merged == [(100, reviewed)] and world.gh.labels(7) == ["nightshift-merged"]
    with pytest.raises(ValueError, match="not ready"):
        found.merge("o/r", 7)


def steps(world):
    for number in (7, 8):  # GitHub closes what a merged pull request closes
        if number in world.gh.items and "nightshift-merged" in world.gh.labels(number):
            world.gh.items[number].update(state="closed", state_reason="completed", closed_at="2026-01-01T00:00:00Z")
    return make(world)[1].state(fresh=True)["steps"]


def test_steps_for_the_owner_stay_with_the_merged_change_until_they_are_done(world):
    for number in (7, 8):
        world.gh.add(number)
    before = set(world.gh.items)
    first = "Done.\n- **OWNER:** Register the app, see #3 and @someone\nOWNER: Add the key\nOWNER: Third\nOWNER: Fourth"
    world.run(claude=[{**WRITE, "answer": first}, {"shell": "echo b > other", "answer": "OWNER: Sign in"}], codex=[APPROVE] * 2)
    assert len(world.gh.merged) == 2 and set(world.gh.labels(7)) == {"nightshift-merged", "nightshift-left"}
    # Neither an acceptance register nor any other open issue is created, and nothing waits.
    seven, eight = steps(world)
    assert set(world.gh.items) == before and not world.gh.open_items("o/r")
    assert (seven["number"], seven["pull"], len(seven["steps"])) == (7, 100, 3)
    assert "Register the app" in seven["steps"][0] and "#3" not in seven["steps"][0] and "@someone" not in seven["steps"][0]
    assert eight == {"repo": "o/r", "number": 8, "pull": 101, "steps": ["Sign in"]}
    assert any("Left for you:" in text and "Add the key" in text for n, text in world.gh.said if n == 100)
    make(world)[1].dismiss("o/r", 7)
    assert steps(world) == [eight] and world.gh.labels(7) == ["nightshift-merged"] and world.gh.items[7]["state"] == "closed"
    with pytest.raises(ValueError, match="no longer stopped"):
        make(world)[1].dismiss("o/r", 7)


def test_no_step_is_lost_among_many_merges(world):
    for number in range(1, 41):
        world.gh.add(number)
        world.gh.items[number].update(state="closed", state_reason="completed", closed_at="2026-01-01T00:00:00Z")
        for label in ("nightshift-merged", "nightshift-left"):
            world.gh.add_label("o/r", number, label)
    assert [s["number"] for s in steps(world)] == list(range(1, 41))


def test_an_older_register_and_changes_without_steps_are_left_alone(world):
    world.gh.add(3, title="Acceptance: steps left for you", body="- [ ] Mine")
    world.gh.remove_label("o/r", 3, "nightshift")
    world.gh.add(7)
    world.run(claude=[WRITE], codex=[APPROVE])
    assert steps(world) == [] and world.gh.labels(7) == ["nightshift-merged"]
    assert world.gh.items[3]["body"] == "- [ ] Mine" and world.gh.items[3]["state"] == "open"


def test_steps_are_kept_until_the_owner_or_a_later_run_merges(world):
    world.repo += "merge = false\n"
    for number, shell in ((7, "echo a > one"), (8, "echo b > two")):
        world.gh.add(number)
        assert world.run(claude=[{"shell": shell, "answer": f"OWNER: Step {number}"}], codex=[APPROVE])["code"] == "manual"
    assert not steps(world)
    world.gh.prs[100]["title"] = "Task"
    make(world)[1].merge("o/r", 7)
    assert steps(world) == [{"repo": "o/r", "number": 7, "pull": 100, "steps": ["Step 7"]}]
    assert any("Left for you:\n- Step 7" in text for n, text in world.gh.said if n == 100)
    world.repo = world.repo.replace("merge = false\n", "")
    world.gh.add_label("o/r", 8, "nightshift")
    world.gh.remove_label("o/r", 8, "nightshift-stopped")
    assert world.run(claude=[], codex=[APPROVE] * 2)["outcome"] == "merged"
    assert [s["steps"] for s in steps(world)] == [["Step 7"], ["Step 8"]]


def test_stopped_item_that_was_not_approved_cannot_be_merged(world):
    world.gh.add(7)
    world.run(claude=[{"answer": "nothing"}])
    _, found = make(world)
    with pytest.raises(ValueError, match="not ready"):
        found.merge("o/r", 7)


def test_merge_waits_until_github_has_decided(world, monkeypatch):
    world.gh.add(7)
    world.repo += "merge = false\n"
    world.run(claude=[WRITE], codex=[APPROVE])
    world.gh.prs[100]["title"] = "Task"
    world.gh.merge_state = "unknown"
    monkeypatch.setattr("nightshift.board.time.sleep", lambda _: setattr(world.gh, "merge_state", "clean"))
    make(world)[1].merge("o/r", 7)
    assert len(world.gh.merged) == 1


def test_question_and_answer_reach_the_next_attempt(world):
    world.gh.add(7)
    world.run(claude=[{"answer": "QUESTION: Keep old data?"}])
    _, found = make(world)
    assert found.state()["cards"][0]["question"]
    found.queue("o/r", 7, True, answer="Yes, keep it.")
    assert world.run(claude=[WRITE], codex=[APPROVE])["outcome"] == "merged"
    prompt = world.calls[1]["prompt"]
    assert prompt.index("Keep old data?") < prompt.index("Yes, keep it.")


def test_start_and_stop_use_a_unit_of_their_own(world, monkeypatch):
    calls = []
    monkeypatch.setattr(proc, "run", lambda argv, **more: calls.append(argv) or proc.Result(0, ""))
    world.data.mkdir()
    control.start(world.data)
    assert calls[0][0] == "systemd-run" and "--unit=nightshift" in calls[0]
    assert "--property=KillMode=mixed" in calls[0] and "--property=OOMPolicy=continue" in calls[0]
    with pytest.raises(ValueError, match="No run"):
        control.stop(world.data)
    with cli.locked(world.data) as mine:
        assert mine
        with pytest.raises(ValueError, match="already"):
            control.start(world.data)
        control.stop(world.data)
    assert not control.spare(world.data)["on"]  # stopping does not turn it on
    assert calls[1][:3] == ["systemctl", "--user", "stop"]


def test_nightly_time_is_off_by_default_and_validated(world):
    world.data.mkdir()
    assert control.nightly(world.data) == ""
    control.set_nightly(world.data, "23:07")
    assert make(world)[1].state()["nightly"] == "23:07"
    for bad in ("24:00", "7:00", "x"):
        with pytest.raises(ValueError):
            control.set_nightly(world.data, bad)
    control.set_nightly(world.data, "")
    assert control.nightly(world.data) == ""


def test_the_clock_starts_one_run_in_the_chosen_minute(world, monkeypatch):
    world.data.mkdir()
    started = []
    monkeypatch.setattr(control, "start", started.append)
    ticks = iter(range(4))

    class Enough(BaseException):
        pass

    def sleep(_):
        if next(ticks) == 3:
            raise Enough
    monkeypatch.setattr(control.time, "sleep", sleep)
    monkeypatch.setattr(control.threading, "Thread", lambda target, daemon: type("T", (), {"start": lambda s: target()})())
    monkeypatch.setattr(control, "nightly", lambda data: f"{control.datetime.now():%H:%M}")
    with pytest.raises(Enough):
        control.watch_clock(world.data)
    assert started == [world.data]


def test_local_model_is_used_before_a_paid_one(world):
    world.settings += ('implementer = "claude"\nreviewer = ["openrouter", "local"]\n[local]\nmodel = "ollama/qwen"\n'
                       '[openrouter]\nmodel = "x/y"\n')
    world.gh.add(7)
    row = world.run(claude=[WRITE], opencode=[APPROVE])
    assert (row["outcome"], row["reviewer"]) == ("merged", "local")
    argv = world.calls[1]["argv"]
    assert argv[argv.index("--model") + 1] == "ollama/qwen"
    assert "local" not in Quota(config.parse('[repos."o/r"]\ntest="x"\n'), world.data).overview()


class Files:
    def __init__(self, **folders):
        self.folders = folders

    def contents(self, slug, path=""):
        if path == ".pocketdev/checks.json":
            return {"content": base64.b64encode(self.folders[path].encode())}
        if path == "package.json":
            return {"content": base64.b64encode(json.dumps({"scripts": {"test": "x", "build": "y"}}).encode())}
        return [{"name": name} for name in self.folders[path or "root"]]


@pytest.mark.parametrize("files,setup,test", [
    (Files(root=["gradlew", "app"]), "", "./gradlew testDebugUnitTest assembleDebug"),
    (Files(root=["android", "tests"], android=["gradlew"], tests=["test_a.py"]), "",
     "(cd android && ./gradlew testDebugUnitTest assembleDebug) && python3 -m unittest discover -s tests"),
    (Files(root=["package.json", "package-lock.json"]), "npm ci", "npm test && npm run build"),
])
def test_added_repository_gets_detected_commands(tmp_path, monkeypatch, files, setup, test):
    path = tmp_path / "new" / "config.toml"
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    repos.add(files, "o/r")
    repos.add(files, "o/second", 'echo "quoted" \\ done')
    found = config.load().repos
    assert (found["o/r"].setup, found["o/r"].test) == (setup, test)
    assert found["o/second"].test == 'echo "quoted" \\ done'
    before = path.read_text()
    for slug, command in (("o/r", "x"), ("bad", "x")):
        with pytest.raises(ConfigError):
            repos.add(files, slug, command)
    with pytest.raises(ConfigError, match="no known test"):
        repos.add(Files(root=["README.md"]), "o/third")
    assert path.read_text() == before


@pytest.mark.parametrize("root", [[".pocketdev"], [".pocketdev", "gradlew"]])
def test_add_uses_required_checks_and_setup(tmp_path, monkeypatch, root):
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(tmp_path / "config.toml"))
    files = Files(root=root, **{
        ".pocketdev": ["checks.json"], ".pocketdev/checks.json": json.dumps({
            "version": 1, "setup": "python3 scripts/setup.py", "checks": [
                {"id": "unit", "command": "python3 scripts/check.py", "required": True, "paths": ["src/**"]},
                {"id": "optional", "command": "false"},
                {"id": "game", "command": "godot --headless --script tests.gd", "required": True},
            ]})})
    repos.add(files, "example/island-game", merge=False)
    repo = config.load().repos["example/island-game"]
    assert repo.setup == "python3 scripts/setup.py"
    assert repo.test == "python3 scripts/check.py && godot --headless --script tests.gd"
    assert not repo.merge
    repos.add(files, "example/other-game", setup="custom setup")
    assert config.load().repos["example/other-game"].setup == "custom setup"


@pytest.mark.parametrize("text", ["{", '{"version": 2}', json.dumps({"version": 1, "checks": [
    {"id": "test", "command": "true", "required": "yes"}]})])
def test_add_names_invalid_checks_and_explicit_command_wins(tmp_path, monkeypatch, text):
    path = tmp_path / "config.toml"
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    files = Files(root=[".pocketdev", "gradlew"], **{
        ".pocketdev": ["checks.json"], ".pocketdev/checks.json": text})
    with pytest.raises(ConfigError, match=r"\.pocketdev/checks.json"):
        repos.add(files, "example/island-game")
    assert not path.exists()
    command = "printf '%s' \"quoted\" && python3 scripts/check.py\necho done"
    repos.add(files, "example/island-game", command, setup="prepare")
    repo = config.load().repos["example/island-game"]
    assert (repo.setup, repo.test) == ("prepare", command)


@pytest.mark.parametrize("root,folders", [([], {}), ([".pocketdev"], {".pocketdev": []}),
    ([".pocketdev"], {".pocketdev": ["checks.json"], ".pocketdev/checks.json": json.dumps({
        "version": 1, "setup": "ignored", "checks": [{"id": "optional", "command": "false", "required": False}]})})])
def test_add_falls_back_without_required_checks(tmp_path, monkeypatch, root, folders):
    path = tmp_path / "config.toml"
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    with pytest.raises(ConfigError, match="no known test setup"):
        repos.add(Files(root=root, **folders), "example/island-game")
    assert not path.exists()
    repos.add(Files(root=root + ["pyproject.toml"], **folders), "example/island-game")
    repo = config.load().repos["example/island-game"]
    assert repo.setup == "python3 -m venv .venv && .venv/bin/pip install -q -e . pytest"
    assert repo.test == ".venv/bin/python -m pytest"


def test_trying_the_tests_needs_no_agent(world):
    cfg = config.parse('[repos."o/r"]\n' + world.repo)
    assert cli.try_tests(cfg, world.gh, world.data, echo=world.out.append) == 0
    world.push("main", "echo bad > value")
    assert cli.try_tests(cfg, world.gh, world.data, echo=world.out.append) == 1
    assert "value is wrong" in world.out[-1] and not world.calls


def test_board_state_while_a_run_waits(world):
    untagged(world, 7)
    _, found = make(world)
    with cli.locked(world.data):
        (world.data / "status").write_text("waiting until 02:10")
        assert found.state()["run"] == {"active": True, "status": "waiting until 02:10", "id": "", "stop_after_pr": False}
    assert found.state()["run"]["status"] == "", "nothing is queued"
    world.gh.add_label("o/r", 7, "nightshift")
    for left, shown in (("waiting until 02:10", "Ended unexpectedly at: waiting until 02:10"),
                        ("Run ended: Stopped, or the server shut down.", "Stopped, or the server shut down."),
                        ("Time limit reached; 1 item(s) stay queued.", "Time limit reached; 1 item(s) stay queued."),
                        ("Finished. Nothing else is queued.", ""), ("", "")):  # queued only after the run
        (world.data / "status").write_text(left)
        assert found.state(fresh=True)["run"] == {"active": False, "status": shown, "id": "", "stop_after_pr": False}


def test_remove_keeps_everything_else(tmp_path, monkeypatch):
    path = tmp_path / "config.toml"
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    text = """corrections = 1

[repos."o/r"]
test = "make test"
agent_domains = [
  "a.example",
]

# The one that stays
[repos . 'o/second']
test = "true"

[claude]
model = "x"
"""
    path.write_text(text)
    repos.remove("o/second")
    cfg = config.load()
    assert list(cfg.repos) == ["o/r"] and cfg.corrections == 1 and cfg.claude.model == "x"
    assert path.with_suffix(".toml.bak").read_text() == text
    for slug, reason in (("o/second", "is not in"), ("o/r", "only repository")):
        with pytest.raises(ConfigError, match=reason):
            repos.remove(slug)
    assert cfg.repos["o/r"].agent_domains == ["a.example"]


def test_automatic_merging_changes_only_its_own_line(tmp_path, monkeypatch, capsys):
    path = tmp_path / "config.toml"
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    text = """corrections = 1

[repos."o/r"]  # the app
test = "make test"
agent_domains = [
  "a.example",
]

[repos . 'o/second']
test = "echo merge = true"
merge = true  # as agreed

[claude]
model = "x"
"""
    path.write_text(text)
    monkeypatch.setattr(cli.proc, "run", lambda *args, **kwargs: None)
    assert cli.main(["automerge", "--", "o/second", "off"]) == 0 and "left for you" in capsys.readouterr().out
    assert path.read_text() == text.replace("merge = true  #", "merge = false  #")
    repos.automerge("o/second", True)
    assert path.read_text() == text
    repos.automerge("o/r", False)
    assert path.read_text() == text.replace("# the app\n", "# the app\nmerge = false\n")
    assert [r.merge for r in config.load().repos.values()] == [False, True]
    with pytest.raises(ConfigError, match="is not in"):
        repos.automerge("o/gone", False)
    path.write_text(text := '[repos]\n"o/r" = { test = "true" }\n')
    with pytest.raises(ConfigError, match="Change it in"):
        repos.automerge("o/r", False)
    assert path.read_text() == text
    path.write_text('[repos."o/r"]\ntest = "true"')
    repos.automerge("o/r", False)
    assert not config.load().repos["o/r"].merge


def test_a_repository_can_be_added_without_automatic_merging(tmp_path, monkeypatch):
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(tmp_path / "config.toml"))
    monkeypatch.setattr(cli.proc, "run", lambda *args, **kwargs: None)
    assert cli.main(["add", "--no-merge", "--", "o/site", "true"]) == 0 == cli.main(["add", "o/r", "true"])
    assert [r.merge for r in config.load().repos.values()] == [False, True]
