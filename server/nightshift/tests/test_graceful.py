"""A planned run stop is independent of the current item's result and GitHub queue."""
import threading

import pytest

from conftest import APPROVE, reject
from nightshift import cli, config, control
from nightshift.board import Board


def request(world, wanted=True):
    with control.run_state(world.data) as state:
        run_id = state["id"]
    control.stop_after(world.data, run_id, wanted)
    return run_id


def on_stage(world, monkeypatch, stage, action):
    original = getattr(cli.Item, stage)

    def wrapped(item, *args):
        if item.number == 7:
            action()
        return original(item, *args)

    monkeypatch.setattr(cli.Item, stage, wrapped)


@pytest.mark.parametrize("outcome", ["merged", "tests", "review", "manual", "github"])
def test_current_pr_finishes_normally_and_remaining_queue_stays(world, monkeypatch, outcome):
    world.gh.add(7)
    world.gh.add(8)
    world.gh.add_label("o/r", 8, "nightshift-next")
    world.gh.add_label("o/r", 7, "nightshift-next")
    if outcome == "manual":
        world.repo += "merge = false\n"
    if outcome == "github":
        world.gh.merge_state = "blocked"
    on_stage(world, monkeypatch, "begin", lambda: request(world))
    writes = [{"shell": "echo bad > value; echo x > new"}] if outcome == "tests" else [{"shell": "echo x > new"}]
    reviews = [reject("new is wrong")] * 3 if outcome == "review" else [APPROVE]
    row = world.run(claude=writes * 3, codex=reviews)
    assert row["outcome"] == ("merged" if outcome == "merged" else "stopped")
    assert row["code"] == ("" if outcome == "merged" else outcome)
    assert world.gh.labels(8) == ["nightshift", "nightshift-next"]
    assert not any(r["number"] == 8 and r["outcome"] == "started" for r in cli.records(world.data))
    assert world.code == 0 and world.out[-1] == "Run ended: Stopped after current PR."
    assert not list((world.data / "logs").glob("*/tree"))
    assert (world.data / "status").read_text() == world.out[-1]
    assert world.show(("main" if outcome == "merged" else "nightshift/issue-7") + ":new") == "x"
    if outcome in ("merged", "manual", "github"):
        assert [c["name"] for c in world.calls] == ["claude", "codex"]
    assert Board(world.cfg, world.gh, world.data).state()["run"]["status"] == "Stopped after current PR."
    assert control.spare(world.data)["after"] > control.time.time()
    if outcome == "merged":
        with control.run_state(world.data) as state:
            previous = state["id"]
        world.run(claude=[{"shell": "echo y > later"}], codex=[APPROVE])
        with control.run_state(world.data) as state:
            assert state["id"] != previous and not state["stop_after_pr"]
        assert len(world.gh.merged) == 2 and world.gh.labels(8) == ["nightshift-merged"]


def test_cancellation_allows_the_next_item_and_a_new_run_clears_the_request(world, monkeypatch):
    for number in (7, 8):
        world.gh.add(number)
    ids = []

    def cancel():
        ids.append(request(world))
        request(world, False)

    begin = cli.Item.begin
    on_stage(world, monkeypatch, "begin", cancel)
    world.run(claude=[{"shell": "echo x > a"}, {"shell": "echo y > b"}], codex=[APPROVE] * 2)
    assert len(world.gh.merged) == 2
    assert control.spare(world.data)["after"] == 0
    monkeypatch.setattr(cli.Item, "begin", begin)
    world.gh.add(9)
    # A previous run's request cannot be inherited, even if it ended unexpectedly.
    with control.run_state(world.data) as state:
        state["stop_after_pr"] = True
    world.run(claude=[{"shell": "echo z > c"}], codex=[APPROVE])
    with control.run_state(world.data) as state:
        assert state["id"] != ids[0] and not state["stop_after_pr"]
    assert len(world.gh.merged) == 3


def test_idle_request_wins_against_claiming_an_item(world, monkeypatch):
    world.gh.add(7)
    refresh = cli.Quota.refresh
    once = []

    def stop_before_claim(quota, *args):
        if not once:
            once.append(request(world))
        return refresh(quota, *args)

    monkeypatch.setattr(cli.Quota, "refresh", stop_before_claim)
    cfg = config.parse(world.settings + '[repos."o/r"]\n' + world.repo)
    assert cli.run(cfg, world.gh, world.data, echo=world.out.append) == 0
    assert not control.run_active(world.data) and not world.calls and not world.gh.prs
    assert world.gh.labels(7) == ["nightshift"]
    assert not [r for r in cli.records(world.data) if r["outcome"] == "started"]


def test_request_at_the_terminal_boundary_prevents_the_next_claim(world, monkeypatch):
    for number in (7, 8):
        world.gh.add(number)
    # Dependencies prevent overlap; the request arrives inside the last GitHub update.
    world.gh.items[8]["body"] = "Depends on #7"
    remove = world.gh.remove_label

    def at_boundary(slug, number, label):
        if number == 7 and label == "nightshift":
            request(world)
        remove(slug, number, label)

    monkeypatch.setattr(world.gh, "remove_label", at_boundary)
    world.run(claude=[{"shell": "echo x > a"}], codex=[APPROVE])
    assert len(world.gh.merged) == 1 and world.gh.labels(8) == ["nightshift"]
    assert not any(r["number"] == 8 and r["outcome"] == "started" for r in cli.records(world.data))


def test_an_already_started_next_item_is_saved_and_stays_queued(world, monkeypatch, tmp_path):
    started = tmp_path / "started"
    world.gh.add(7)
    world.gh.add(8)
    original = cli.Item.review

    def review(item, *args):
        assert started.exists()
        request(world)
        return original(item, *args)

    monkeypatch.setattr(cli.Item, "review", review)
    world.repo = f"test = '''for i in $(seq 100); do [ -e {started} ] && exit 0; sleep 0.1; done; exit 1'''\n"
    row = world.run(claude=[{"shell": "echo all > a"}, {"shell": f"echo half > b; touch {started}; sleep 60"}], codex=[APPROVE])
    assert row["number"] == 7 and row["outcome"] == "merged"
    assert world.show("nightshift/issue-8:b") == "half" and world.gh.labels(8) == ["nightshift"]
    assert not list((world.data / "logs").glob("*/tree"))
    assert (world.data / "status").read_text() == "Run ended: Stopped after current PR."


def test_no_capacity_wait_after_a_stop_request(world, monkeypatch):
    world.settings = "max_hours = 1\n"
    world.gh.add(7)
    world.gh.add(8)
    on_stage(world, monkeypatch, "begin", lambda: request(world))
    monkeypatch.setattr(cli, "wait", lambda *a, **k: pytest.fail("must not wait for quota"))
    row = world.run(claude=[{"fail": "You've hit your usage limit"}])
    assert row["outcome"] == "unavailable" and world.code == 0
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"]


def test_quota_wait_is_woken_by_an_idle_stop(world, monkeypatch):
    world.data.mkdir()
    with control.run_state(world.data) as state:
        state.update(id="waiting", stop_after_pr=False)
    with cli.locked(world.data):
        slept = []

        def sleep(seconds):
            slept.append(seconds)
            control.stop_after(world.data, "waiting", True)

        monkeypatch.setattr(cli.time, "sleep", sleep)
        cli.wait(cli.time.time() + 3600, lambda: control.stopping(world.data))
        assert slept == [1]


def test_claim_and_owner_request_are_serialized(world, monkeypatch):
    world.gh.add(7)
    world.gh.add(8, body="Depends on #7")
    prepare = cli.prepare
    requesting, accepted = threading.Event(), threading.Event()
    threads = []

    def claim(*args):
        def stop():
            requesting.set()
            request(world)
            accepted.set()

        thread = threading.Thread(target=stop)
        threads.append(thread)
        thread.start()
        assert requesting.wait(5)
        assert not accepted.wait(0.05), "a request must wait until the current claim commits"
        return prepare(*args)

    begin = cli.Item.begin

    def begin_after_request(item):
        assert accepted.wait(5)
        return begin(item)

    monkeypatch.setattr(cli, "prepare", claim)
    monkeypatch.setattr(cli.Item, "begin", begin_after_request)
    row = world.run(claude=[{"shell": "echo all > a"}], codex=[APPROVE])
    for thread in threads:
        thread.join(5)
    assert row["outcome"] == "merged" and len(threads) == 1
    assert world.gh.labels(8) == ["nightshift"]


def test_a_runner_error_is_not_reported_as_a_planned_stop(world, monkeypatch):
    world.gh.add(7)

    def fail(*args):
        request(world)
        raise ValueError("quota could not be read")

    monkeypatch.setattr(cli.Quota, "refresh", fail)
    cfg = config.parse(world.settings + '[repos."o/r"]\n' + world.repo)
    with pytest.raises(ValueError, match="quota could not be read"):
        cli.run(cfg, world.gh, world.data, echo=world.out.append)
    assert "Stopped after current PR" not in (world.data / "status").read_text()
    assert world.gh.labels(7) == ["nightshift"] and not control.run_active(world.data)
