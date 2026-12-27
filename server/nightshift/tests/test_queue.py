"""Queue order is shared by the board and worker, and stored only on GitHub."""
import fcntl

import pytest
from conftest import APPROVE, sh

from nightshift import board, cli, config, control
from nightshift.github import GitHubError
from nightshift.records import record


def make(world):
    world.data.mkdir(exist_ok=True)
    cfg = config.parse('[repos."o/r"]\ntest = "true"\n')
    return cfg, board.Board(cfg, world.gh, world.data)


def snapshot(found):
    state = found.state(fresh=True)
    return [c["number"] for c in state["cards"] if c["column"] == "queued"], state["queue_revision"]


def move(found, number, direction):
    found.move("o/r", number, direction, snapshot(found)[1])


def test_moves_boundaries_append_and_restart(world):
    for number in (7, 8, 9):
        world.gh.add(number)
    cfg, found = make(world)
    assert snapshot(found)[0] == [7, 8, 9]
    move(found, 9, -1)
    assert snapshot(found)[0] == [7, 9, 8]
    move(found, 7, 1)
    assert snapshot(found)[0] == [9, 7, 8]
    for number, direction in ((9, -1), (8, 1)):
        with pytest.raises(ValueError, match="end"):
            move(found, number, direction)
    world.gh.add(1, pull="feature")
    world.gh.remove_label("o/r", 1, "nightshift")
    found.queue("o/r", 1, True)
    assert snapshot(found)[0] == [9, 7, 8, 1]
    found.queue("o/r", 7, False)
    found.queue("o/r", 7, True)
    assert snapshot(board.Board(cfg, world.gh, world.data))[0] == [9, 8, 1, 7]
    assert [i["number"] for _, i in cli.queue(cfg, world.gh)] == [9, 8, 1, 7]


def test_stale_move_and_concurrent_git_update_are_rejected(world, monkeypatch):
    for number in (7, 8, 9):
        world.gh.add(number)
    _, found = make(world)
    _, old = snapshot(found)
    move(found, 9, -1)
    with pytest.raises(ValueError, match="changed"):
        found.move("o/r", 7, 1, old)
    write = world.gh.write_order

    def concurrent(slug, revision, order):
        write(slug, revision, list(reversed(order)))
        write(slug, revision, order)

    monkeypatch.setattr(world.gh, "write_order", concurrent)
    with pytest.raises(GitHubError, match="queue changed on GitHub"):
        move(found, 7, 1)
    monkeypatch.setattr(world.gh, "write_order", write)
    assert snapshot(found)[0] == [8, 7, 9]


def test_running_item_is_untouched_and_hidden_repository_slots_are_preserved(world):
    for number in (7, 8, 9, 10):
        world.gh.add(number)
    cfg = config.parse('[repos."o/r"]\ntest = "true"\n[repos."o/other"]\ntest = "true"\n')
    # The fixture shares one remote; expose different issue memberships per slug.
    opened = world.gh.open_items
    world.gh.open_items = lambda slug: [i for i in opened(slug) if (i["number"] == 9) == (slug == "o/other")]
    world.data.mkdir()
    found = board.Board(cfg, world.gh, world.data)
    assert snapshot(found)[0] == [7, 8, 10, 9]
    move(found, 10, 1)
    assert snapshot(found)[0] == [7, 8, 9, 10]
    record(world.data, "o/r", {"number": 7}, "started")
    with (world.data / "lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        with control.run_state(world.data) as run:
            run.update(id="current-run", stop_after_pr=True, ending=False)
        move(found, 8, 1)  # one global position, even when the phone filters out o/other
        assert snapshot(found)[0] == [9, 8, 10]
        state = found.state()
        assert state["queue_revision"]
        assert state["run"]["active"] and state["run"]["stop_after_pr"]
        assert state["run"]["id"] == "current-run"
        assert next(c for c in state["cards"] if c["number"] == 7)["column"] == "running"
        with pytest.raises(ValueError, match="queued"):
            found.move("o/r", 7, 1, state["queue_revision"])
    assert [i["number"] for _, i in cli.queue(cfg, world.gh, only="o/r")] == [7, 8, 10]
    assert snapshot(found)[0] == [7, 9, 8, 10]


def test_worker_and_ahead_take_the_persisted_order(world):
    for number in (7, 8, 9):
        world.gh.add(number, title=f"Task {number}")
    _, found = make(world)
    move(found, 9, -1)
    move(found, 9, -1)
    world.run(claude=[{"shell": f"echo {n} > task-{n}"} for n in (9, 7, 8)], codex=[APPROVE] * 3)
    started = [r["number"] for r in cli.records(world.data) if r["outcome"] == "started" and not r.get("writer")]
    assert started == [9, 7, 8]
    assert [r["number"] for r in cli.records(world.data) if r["outcome"] == "merged"] == [9, 7, 8]


def test_first_enqueue_preserves_existing_items_and_external_labels_append(world):
    world.gh.add(7)
    world.gh.add(8)
    world.gh.add(1, pull="feature")
    world.gh.remove_label("o/r", 1, "nightshift")
    _, found = make(world)
    found.queue("o/r", 1, True)  # no prior board refresh initialized the order
    assert snapshot(found)[0] == [7, 8, 1]
    world.gh.add(2)  # queued directly on GitHub
    assert snapshot(found)[0] == [7, 8, 1, 2]
    world.gh.items[8]["state"] = "closed"
    assert snapshot(found)[0] == [7, 1, 2]


def test_partial_repository_failure_cannot_discard_hidden_entries(world, monkeypatch):
    world.gh.add(7)
    world.gh.add(8)
    cfg = config.parse('[repos."o/r"]\ntest = "true"\n[repos."o/other"]\ntest = "true"\n')
    queued = world.gh.queue
    monkeypatch.setattr(world.gh, "queue", lambda slug, label: [
        i for i in queued(slug, label) if (i["number"] == 8) == (slug == "o/other")])
    cli.queue(cfg, world.gh)
    before = world.gh.read_order("o/r")
    queue = world.gh.queue

    def unavailable(slug, label):
        if slug == "o/other":
            raise GitHubError("HTTP 503")
        return queue(slug, label)

    monkeypatch.setattr(world.gh, "queue", unavailable)
    said = []
    assert [i["number"] for _, i in cli.queue(cfg, world.gh, echo=said.append)] == [7]
    assert said == ["o/other: HTTP 503"] and world.gh.read_order("o/r") == before


def test_a_run_goes_on_if_the_order_cannot_be_read_or_saved(world, monkeypatch):
    world.gh.add(7)
    cfg, found = make(world)

    def refused(*_):
        raise GitHubError("HTTP 403")

    for call in ("write_order", "read_order"):
        monkeypatch.setattr(world.gh, call, refused)
        said = []
        assert [i["number"] for _, i in cli.queue(cfg, world.gh, echo=said.append)] == [7] and said == ["o/r: HTTP 403"]
        assert "HTTP 403" in found.state(fresh=True)["errors"]


def test_initial_ref_creation_conflict_does_not_replace_the_winner(world):
    world.gh.write_order("o/r", "", [("o/r", 7), ("o/r", 8)])
    with pytest.raises(GitHubError):
        world.gh.write_order("o/r", "", [("o/r", 8), ("o/r", 7)])
    assert world.gh.read_order("o/r")[1] == [["o/r", 7], ["o/r", 8]]


def test_order_updates_change_only_metadata_even_when_default_branch_advances(world):
    world.gh.add(7)
    world.gh.add(8)
    _, found = make(world)
    snapshot(found)
    tree = sh("git rev-parse refs/nightshift/queue^{tree}", world.remote)
    world.push("main", "echo change > other")
    main = sh("git rev-parse main", world.remote)
    move(found, 8, -1)
    assert sh("git rev-parse main", world.remote) == main
    assert sh("git rev-parse refs/nightshift/queue^{tree}", world.remote) == tree
