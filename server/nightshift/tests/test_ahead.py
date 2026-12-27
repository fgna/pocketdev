"""While the tests of one item run, an agent begins the next one."""
import json
import os
import signal
import subprocess
import sys
import time

import pytest

from conftest import APPROVE, reject
from nightshift import cli, control, item, proc
from nightshift.board import Board

# The tests of the first item pass only if the agent of the second one works meanwhile.
MEET = "for i in $(seq 100); do [ -e {0} ] && exit 0; sleep 0.1; done; echo nobody came; exit 1"


def outcomes(world):
    return {r["number"]: r["outcome"] for r in cli.records(world.data)}


def test_the_next_item_is_written_during_the_tests_and_reviewed_once(world, tmp_path):
    world.repo = f"test = '''{MEET.format(tmp_path / 'here')}'''\n"
    for number in (7, 8, 9):
        world.gh.add(number, title=f"Task {number}")
    world.run(claude=[{"shell": "echo 7 > seven"}, {"shell": f"touch {tmp_path / 'here'}; echo 8 > eight"},
                      {"shell": "echo 9 > nine"}], codex=[APPROVE] * 3)
    assert outcomes(world) == {7: "merged", 8: "merged", 9: "merged"}, world.out
    assert [c["name"] for c in world.calls].count("codex") == 3 and len(world.calls) == 6
    assert [world.show(f"main:{name}") for name in ("seven", "eight", "nine")] == ["7", "8", "9"]
    assert any("meanwhile #8: claude is working" in line for line in world.out)
    # The second candidate was tested together with the first change, and only like that.
    assert "seven" not in next(c["prompt"] for c in world.calls if c["name"] == "codex" and "Task 8" in c["prompt"])
    assert sum("testing" in line for line in world.out) == 3


def test_what_names_the_current_item_waits_for_it(world):
    world.gh.add(7)
    world.gh.add(8, body="Depends on #7.")
    world.gh.add(9, body="Not on #77.")
    world.run(claude=[{"shell": f"echo x > {name}"} for name in "abc"], codex=[APPROVE] * 3)
    assert set(outcomes(world).values()) == {"merged"}
    meanwhile = [line for line in world.out if "meanwhile" in line and "issue" in line]
    assert "#9" in meanwhile[0] and "#8" in meanwhile[1], "8 may begin with 9, once 7 is merged"


@pytest.mark.parametrize("step, outcome, code", [
    ({"answer": "QUESTION: Red or blue?"}, "stopped", "question"), ({"fail": "boom"}, "stopped", "agent")])
def test_a_problem_of_the_next_item_stays_there(world, step, outcome, code):
    world.gh.add(7)
    world.gh.add(8)
    row = world.run(claude=[{"shell": "echo x > a"}, step], codex=[APPROVE])
    assert outcomes(world)[7] == "merged"
    assert (row["number"], row["outcome"], row["code"]) == (8, outcome, code)
    assert not [text for number, text in world.gh.said if number in (7, 100) and "stopped" in text]
    assert not list((world.data / "logs").glob("*/tree"))


def test_a_correction_goes_to_its_own_item(world):
    world.gh.add(7, title="Seven")
    world.gh.add(8, title="Eight")
    world.run(claude=[{"shell": "echo x > a"}, {"shell": "echo y > b; sleep 1"}, {"shell": "echo z > c"}],
              codex=[reject("a is odd"), APPROVE, APPROVE])
    assert set(outcomes(world).values()) == {"merged"}
    corrected = [c["prompt"] for c in world.calls if c["name"] == "claude" and "a is odd" in c["prompt"]]
    assert len(corrected) == 1 and "Seven" in corrected[0] and "Eight" not in corrected[0]


def test_an_item_that_is_closed_meanwhile_is_given_up(world, monkeypatch):
    world.gh.add(7)
    world.gh.add(8)
    merge = world.gh.merge

    def merge_and_close(*args):
        merge(*args)
        world.gh.items[8]["state"] = "closed"

    monkeypatch.setattr(world.gh, "merge", merge_and_close)
    began = time.monotonic()
    world.run(claude=[{"shell": "echo x > a"}, {"shell": "sleep 60"}], codex=[APPROVE])
    assert outcomes(world) == {7: "merged", 8: "withdrawn"} and time.monotonic() - began < 30
    assert not list((world.data / "logs").glob("*/tree"))


def test_the_same_change_twice_is_not_merged_again(world):
    world.gh.add(7)
    world.gh.add(8)
    row = world.run(claude=[{"shell": "echo x > a"}] * 2, codex=[APPROVE])
    assert (row["number"], row["code"]) == (8, "no-change") and "on main already" in row["reason"]
    assert len(world.gh.merged) == 1


def test_short_memory_ends_the_overlap(world, tmp_path, monkeypatch):
    """The tests are killed once. They are repeated only after the agent has finished, and the third item waits."""
    done, kills, seen, shell, pause = tmp_path / "done", [0], [], item.Item.shell, time.sleep

    def run(self, command, name):
        if self.number == 7 and command and not kills[0]:
            kills[0] = 1
            return proc.Result(137, "", "Killed")
        seen.append((self.number, done.exists()))
        return shell(self, command, name)

    monkeypatch.setattr(item.Item, "shell", run)
    monkeypatch.setattr(item.proc, "killed_for_memory", lambda: kills[0])
    monkeypatch.setattr(item.time, "sleep", lambda seconds: pause(min(seconds, 1)))
    for number in (7, 8, 9):
        world.gh.add(number)
    world.run(claude=[{"shell": "echo x > a"}, {"shell": f"sleep 1; echo y > b; touch {done}"}, {"shell": "echo z > c"}],
              codex=[APPROVE] * 3)
    assert set(outcomes(world).values()) == {"merged"} and seen[0] == (7, True)
    assert not any("meanwhile #9" in line for line in world.out)


def test_stopping_the_run_saves_both(world, tmp_path):
    (world.state / "claude.json").write_text(json.dumps([
        {"shell": "echo all > first"}, {"shell": f"echo half > second; touch {tmp_path / 'here'}; sleep 60"}]))
    script = tmp_path / "go.py"
    script.write_text(f"""
import sys
sys.path[:0] = {sys.path!r}
from conftest import FakeGitHub
from nightshift import cli
gh = FakeGitHub({str(world.remote)!r}); gh.add(7); gh.add(8)
cli.GitHub = lambda: gh
sys.exit(cli.main(["run"]))
""")
    (tmp_path / "c.toml").write_text(world.settings + '[repos."o/r"]\ntest = "sleep 60"\n')
    env = {**os.environ, "NIGHTSHIFT_CONFIG": str(tmp_path / "c.toml"), "NIGHTSHIFT_DATA": str(world.data)}
    process = subprocess.Popen([sys.executable, str(script)], env=env)
    end = time.time() + 30
    while not (tmp_path / "here").exists() and time.time() < end:
        time.sleep(0.1)
    for number in (7, 8):
        world.gh.add(number)
    with_both = [c["number"] for c in Board(cli.config_mod.parse(world.settings + '[repos."o/r"]\n' + world.repo),
                                            world.gh, world.data).state()["cards"] if c["column"] == "running"]
    process.send_signal(signal.SIGTERM)
    assert process.wait(30) == 130
    assert sorted(with_both) == [7, 8]
    assert world.show("nightshift/issue-7:first") == "all" and world.show("nightshift/issue-8:second") == "half"
    assert not list((world.data / "logs").glob("*/tree")) and not control.run_active(world.data)


@pytest.mark.parametrize("order", [[7, 8, 9], [7, 9, 8], [8, 7, 9]])
def test_ahead_follows_the_persisted_order_across_repositories(world, monkeypatch, order):
    for number in (7, 8, 9):
        world.gh.add(number)
    queue = world.gh.queue
    monkeypatch.setattr(world.gh, "queue", lambda slug, label: [
        i for i in queue(slug, label) if (i["number"] == 9) == (slug == "o/other")])
    world.repo += f'[repos."o/other"]\n{world.repo}'
    expected = [("o/other" if n == 9 else "o/r", n) for n in order]
    world.gh.write_order("o/r", "", expected)
    world.run(claude=[{"shell": f"echo x > {name}"} for name in "abc"], codex=[APPROVE] * 3)
    rows = list(cli.records(world.data))
    assert [(r["repo"], r["number"]) for r in rows if r["outcome"] == "started" and not r.get("writer")] == expected
    assert [(r["repo"], r["number"]) for r in rows if r["outcome"] == "merged"] == expected
