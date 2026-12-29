"""Queue order is shared by the board and worker, and stored only on GitHub."""
import fcntl
from copy import deepcopy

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


def test_dismiss_waiting_queue_preserves_work_and_persists_until_requeued(world):
    world.gh.add(7)
    world.gh.add(8, pull="feature")
    world.gh.add_label("o/r", 7, "nightshift-next")
    world.gh.add_label("o/r", 7, "bug")
    world.push("feature", "echo saved > work")
    cfg, found = make(world)
    before = sh("git show-ref", world.remote)
    history = cli.records(world.data)
    for number in snapshot(found)[0]:
        found.queue("o/r", number, False)
    assert snapshot(found)[0] == snapshot(board.Board(cfg, world.gh, world.data))[0] == []
    assert cli.queue(cfg, world.gh) == []
    assert world.gh.labels(7) == ["bug"] and world.gh.labels(8) == []
    assert all(i["state"] == "open" for i in world.gh.items.values())
    assert world.gh.prs[8]["state"] == "open" and not world.gh.said
    assert cli.records(world.data) == history
    # The existing queue-order ref changes, but source branches and their work do not.
    assert sh("git show-ref --heads", world.remote) == "\n".join(line for line in before.splitlines() if "refs/heads/" in line)
    found.queue("o/r", 8, True)
    assert snapshot(board.Board(cfg, world.gh, world.data))[0] == [8]


@pytest.mark.parametrize("failure", ["priority", "membership", "state"])
def test_partial_dismissal_failures_stay_queued_and_can_be_retried(world, monkeypatch, failure):
    for number in (7, 8, 9):
        world.gh.add(number)
        world.gh.add_label("o/r", number, "nightshift-next")
    cfg, found = make(world)
    assert snapshot(found)[0] == [7, 8, 9]
    remove, issue = world.gh.remove_label, world.gh.issue
    error = f"HTTP 503: {failure} failed; try again."

    def removing(slug, number, label):
        if number == 8 and label == ("nightshift-next" if failure == "priority" else "nightshift") and failure != "state":
            raise GitHubError(error)
        remove(slug, number, label)

    def reading(slug, number):
        if number == 8 and failure == "state" and "nightshift-next" not in world.gh.labels(number):
            raise GitHubError(error)
        return issue(slug, number)

    failed = []
    with monkeypatch.context() as patch:
        patch.setattr(world.gh, "remove_label", removing)
        patch.setattr(world.gh, "issue", reading)
        for number in (7, 8, 9):
            try:
                found.queue("o/r", number, False)
            except GitHubError as exc:
                failed.append((number, str(exc)))
    assert failed == [(8, error)]
    assert snapshot(found)[0] == snapshot(board.Board(cfg, world.gh, world.data))[0] == [8]
    assert world.gh.labels(8) == (["nightshift", "nightshift-next"] if failure == "priority" else ["nightshift"])
    found.queue("o/r", 8, False)
    assert snapshot(found)[0] == snapshot(board.Board(cfg, world.gh, world.data))[0] == []
    assert all(item["state"] == "open" for item in world.gh.items.values())


@pytest.mark.parametrize("update", ["issue", "pending"])
def test_dismissal_has_no_remote_state_updates_after_membership_is_removed(world, monkeypatch, update):
    world.gh.add(7)
    cfg, found = make(world)
    assert snapshot(found)[0] == [7]
    target = world.gh if update == "issue" else found
    original = getattr(target, update)

    def unavailable_after_commit(*args, **kwargs):
        if "nightshift" not in world.gh.labels(7):
            raise GitHubError("HTTP 503: state update unavailable")
        return original(*args, **kwargs)

    with monkeypatch.context() as patch:
        patch.setattr(target, update, unavailable_after_commit)
        found.queue("o/r", 7, False)
    assert found.state()["cards"][0]["column"] == "open"
    assert snapshot(found)[0] == snapshot(board.Board(cfg, world.gh, world.data))[0] == []


def test_dismissal_updates_cached_membership_even_when_github_lists_lag(world, monkeypatch):
    world.gh.add(7)
    world.gh.add_label("o/r", 7, "nightshift-next")
    cfg, found = make(world)
    assert snapshot(found)[0] == [7]
    old = deepcopy(world.gh.open_items("o/r"))
    with monkeypatch.context() as patch:
        patch.setattr(world.gh, "open_items", lambda slug: old)
        found.queue("o/r", 7, False)
        assert found.state()["cards"][0]["column"] == "open"
        assert snapshot(found)[0] == []
        found.queue("o/r", 7, True)
        assert snapshot(found)[0] == [7]
    assert snapshot(board.Board(cfg, world.gh, world.data))[0] == [7]


def test_dismiss_refuses_items_that_started_after_the_phone_read_the_queue(world):
    for number in (7, 8, 9):
        world.gh.add(number)
    _, found = make(world)
    waiting = snapshot(found)[0]
    with cli.locked(world.data):
        with control.run_state(world.data) as run:
            run.update(id="current-run", stop_after_pr=False, ending=False)
        # Both the current item and the overlapping writer must be protected.
        for number in (7, 8):
            record(world.data, "o/r", {"number": number}, "started", step="writing")
        history = cli.records(world.data)
        failures = []
        for number in waiting:
            try:
                found.queue("o/r", number, False)
            except ValueError as exc:
                failures.append((number, str(exc)))
        assert failures == [(n, "This item is running. Refresh the board and try again.") for n in (7, 8)]
        assert snapshot(found)[0] == []
        assert all(world.gh.labels(n) == ["nightshift"] for n in (7, 8))
        assert world.gh.labels(9) == [] and cli.records(world.data) == history
        assert found.state()["run"]["active"] and not found.state()["run"]["stop_after_pr"]


@pytest.mark.parametrize("overlap", [False, True])
def test_dismissed_entry_cannot_be_claimed_from_an_older_queue_read(world, monkeypatch, overlap):
    world.gh.add(7)
    if overlap:
        world.gh.add(8)
    _, found = make(world)
    queue, reads, target = cli.queue, [], 8 if overlap else 7

    def stale_queue(*args, **kwargs):
        items = deepcopy(queue(*args, **kwargs))
        reads.append(items)
        if len(reads) == (2 if overlap else 1):
            found.queue("o/r", target, False)
        return items

    monkeypatch.setattr(cli, "queue", stale_queue)
    world.run(claude=[{"shell": "echo saved > work"}] if overlap else [], codex=[APPROVE] if overlap else [])
    assert not any(r["number"] == target and r["outcome"] == "started" for r in cli.records(world.data))
    assert world.gh.labels(target) == []
    assert len(world.calls) == (2 if overlap else 0)
    if overlap:
        assert world.show("main:work") == "saved"


@pytest.mark.parametrize("overlap", [False, True])
def test_unreachable_claim_labels_do_not_end_work(world, monkeypatch, overlap):
    numbers = (7, 8) if overlap else (7,)
    for number in numbers:
        world.gh.add(number)
    api, looked = world.gh.api, set()

    def unavailable(method, path, body=None):
        if method == "GET" and path.partition("?")[0].endswith("/labels"):
            looked.add(int(path.split("/")[-2]))
            raise GitHubError("no connection")
        return api(method, path, body)

    monkeypatch.setattr(world.gh, "api", unavailable)
    world.run(claude=[{"shell": f"echo saved > work-{n}"} for n in numbers], codex=[APPROVE] * len(numbers))
    assert looked == set(numbers)
    assert world.code == 0 and len(world.gh.merged) == len(numbers)
    assert len(world.calls) == 2 * len(numbers)
    for number in numbers:
        assert world.show(f"main:work-{number}") == "saved"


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
