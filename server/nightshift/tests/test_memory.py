"""Linux may end a process of a run if the server runs out of memory."""
import pytest

from conftest import APPROVE
from nightshift import cli, item, proc
from nightshift.github import GitHub, GitHubError


@pytest.fixture
def killed(world, monkeypatch):
    """The tests are killed as often as the list says; `waits` are the pauses before another try."""
    world.waits, times = [], []
    count = [0]
    shell, pause = item.Item.shell, item.time.sleep

    def run(self, command, name):
        if name.startswith("setup") or not times:
            return shell(self, command, name)
        times.pop()
        count[0] += 1
        return proc.Result(137, "", "Killed")

    monkeypatch.setattr(item.Item, "shell", run)
    monkeypatch.setattr(item.proc, "killed_for_memory", lambda: count[0])
    monkeypatch.setattr(item.time, "sleep", lambda seconds: world.waits.append(seconds) if seconds == 60 else pause(seconds))
    return times


def test_killed_tests_are_repeated_without_an_agent(world, killed):
    world.gh.add(7)
    killed.append(1)
    row = world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["corrections"] == 0 and world.waits == [60]


def test_only_the_item_stops_if_memory_stays_short(world, killed):
    world.gh.add(7)
    world.gh.add(8)
    killed += [1, 1]
    world.run(claude=[{"shell": "echo x > new"}, {"shell": "echo y > other"}], codex=[APPROVE])
    rows = {r["number"]: r for r in cli.records(world.data)}
    assert rows[7]["code"] == "memory" and "ran out of memory twice" in rows[7]["reason"]
    assert rows[8]["outcome"] == "merged"


def test_the_kills_of_the_system_are_counted(tmp_path, monkeypatch):
    texts = {"/proc/self/cgroup": "0::/user.slice/nightshift.service\n",
             "/sys/fs/cgroup/user.slice/nightshift.service/memory.events": "low 0\noom 3\noom_kill 2\noom_group_kill 0\n"}

    def read(path):
        try:
            return texts[str(path)]
        except KeyError:
            raise FileNotFoundError(path) from None

    monkeypatch.setattr(proc.Path, "read_text", read)
    assert proc.killed_for_memory() == 2
    texts.popitem()
    assert proc.killed_for_memory() == 0, "the system does not tell"
    texts["/proc/self/cgroup"] = "1:cpu:/\n"
    assert proc.killed_for_memory() == 0, "an older kind of groups"


def test_a_stopped_run_says_so(world, monkeypatch):
    def interrupted(*args):
        raise KeyboardInterrupt

    monkeypatch.setattr(cli, "work", interrupted)
    with pytest.raises(KeyboardInterrupt):
        cli.run(None, world.gh, world.data)
    assert (world.data / "status").read_text() == "Run ended: Stopped, or the server shut down."


def test_a_branch_that_is_already_gone_counts_as_deleted(monkeypatch):
    answers = ["DELETE x: gh: Reference does not exist (HTTP 422)", "DELETE x: gh: Forbidden (HTTP 403)"]

    def api(self, *args):
        raise GitHubError(answers.pop(0))

    monkeypatch.setattr(GitHub, "api", api)
    GitHub().delete_branch("o/r", "nightshift/issue-1")
    with pytest.raises(GitHubError, match="Forbidden"):
        GitHub().delete_branch("o/r", "nightshift/issue-1")
