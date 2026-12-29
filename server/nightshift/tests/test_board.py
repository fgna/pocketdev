import fcntl
import json
from io import BytesIO
from types import SimpleNamespace
import threading
import urllib.error
import urllib.request

import pytest
from conftest import APPROVE, reject

from nightshift import board, cli, config, control, proc
from nightshift.item import MARKER
from nightshift.records import record


def make(world, extra=""):
    world.data.mkdir(exist_ok=True)
    cfg = config.parse('board_port = 0\n[repos."o/r"]\ntest = "true"\n' + extra)
    return cfg, board.Board(cfg, world.gh, world.data)


def columns(found):
    return {c["number"]: c["column"] for c in found.state(fresh=True)["cards"]}


def untagged(world, number, **more):
    world.gh.add(number, **more)
    world.gh.remove_label("o/r", number, "nightshift")


def test_untagged_items_are_shown_and_queued_with_one_call(world):
    untagged(world, 7)
    _, found = make(world)
    assert columns(found) == {7: "open"} and found.state()["cards"][0]["can_queue"]
    found.queue("o/r", 7, True)
    assert world.gh.labels(7) == ["nightshift"] and columns(found) == {7: "queued"}
    found.queue("o/r", 7, False)
    assert columns(found) == {7: "open"}


def test_cards_keep_creation_time_from_the_list_without_per_issue_calls(world, monkeypatch):
    untagged(world, 7)
    untagged(world, 8)  # A list response without creation time remains readable.
    created = "2026-12-01T00:00:00Z"
    world.gh.items[7]["created_at"] = created
    monkeypatch.setattr(world.gh, "issue", lambda *args: pytest.fail("board read made a per-issue call"))
    _, found = make(world)
    before = {c["number"]: c for c in found.state()["cards"]}
    assert before[7]["created"] == created and before[8]["created"] is None
    world.gh.add_label("o/r", 7, "bug")
    after = {c["number"]: c for c in found.state(fresh=True)["cards"]}
    assert after[7]["created"] == created
    assert after[7]["updated"] != before[7]["updated"]
    assert world.gh.labels(7) == ["bug"]


def test_stopped_item_shows_reason_and_pull_request_and_can_be_retried(world):
    world.gh.add(7)
    world.run(claude=[{"shell": f"echo {i} > new"} for i in range(3)], codex=[reject("no")] * 3)
    untagged(world, 100, pull="nightshift/issue-7", body=f"Closes #7 {MARKER}")
    _, found = make(world)
    card, = found.state()["cards"]  # Nightshift's own PR has no second card
    assert card["column"] == "stopped" and "2 correction" in card["note"] and card["pull_url"].endswith("/pull/100")
    found.queue("o/r", 7, True)
    assert world.gh.labels(7) == ["nightshift"]


def test_dismiss_stopped_only_and_preserve_history(world):
    for number in (7, 8):
        untagged(world, number)
        world.gh.add_label("o/r", number, "nightshift-stopped")
    world.gh.add_label("o/r", 7, "bug")
    cfg, found = make(world)
    record(world.data, "o/r", {"number": 7}, "stopped", reason="Needs a decision", code="question", pull=100)
    world.gh.comment("o/r", 7, "Needs a decision")
    before = found.state()["day"]
    assert columns(found) == {7: "stopped", 8: "stopped"}
    found.dismiss("o/r", 7)
    assert world.gh.labels(7) == ["bug"]
    assert world.gh.items[7]["state"] == "open" and world.gh.said == [(7, "Needs a decision")]
    assert columns(found) == columns(board.Board(cfg, world.gh, world.data)) == {7: "open", 8: "stopped"}
    assert found.state()["day"] == before
    found.queue("o/r", 7, True)
    with pytest.raises(ValueError, match="no longer stopped"):
        found.dismiss("o/r", 7)
    assert world.gh.labels(7) == ["bug", "nightshift"]
    world.gh.remove_label("o/r", 7, "nightshift")
    world.gh.add_label("o/r", 7, "nightshift-stopped")
    assert columns(found)[7] == "stopped"


def test_merged_by_nightshift_or_by_the_owner(world):
    world.gh.add(7)
    world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])
    untagged(world, 8)
    untagged(world, 9)
    for number in (8, 9):
        world.gh.add_label("o/r", number, "nightshift-stopped")
    for number, why in ((7, "completed"), (8, "completed"), (9, "not_planned")):
        world.gh.items[number].update(state="closed", state_reason=why, closed_at="2026-12-02T00:00:00Z")
    _, found = make(world)
    assert columns(found) == {7: "merged", 8: "merged"} and found.state()["day"] == {"merged": 1, "stopped": 0}


def test_running_needs_an_active_run_not_only_a_record(world):
    world.gh.add(7)
    _, found = make(world)
    record(world.data, "o/r", {"number": 7}, "started")
    assert columns(found) == {7: "queued"}
    with (world.data / "lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        assert columns(found) == {7: "running"}


def test_running_cards_have_their_own_step_and_current_pull(world):
    for number in (7, 8):
        world.gh.add(number)
    _, found = make(world)
    record(world.data, "o/r", {"number": 7}, "stopped", pull=99)
    with cli.locked(world.data):
        record(world.data, "o/r", {"number": 7}, "started", step="testing", pull=100)
        record(world.data, "o/r", {"number": 8}, "started", step="writing")
        cards = {c["number"]: c for c in found.state()["cards"]}
        assert cards[7]["step"] == "testing" and cards[7]["pull_url"].endswith("/pull/100")
        assert cards[8]["step"] == "writing" and cards[8]["pull_url"] == ""
        record(world.data, "o/r", {"number": 7}, "merged", pull=100)
        assert columns(found)[7] != "running"
    assert all(c["step"] == "" for c in found.state()["cards"])


@pytest.mark.parametrize("fresh", [False, True])
def test_refresh_discovers_open_issues_during_a_run_without_changing_its_queue(world, fresh):
    for number in (7, 8, 9):
        world.gh.add(number)
    cfg, found = make(world)
    world.gh.write_order("o/r", "", [("o/r", n) for n in (7, 9, 8)])
    with cli.locked(world.data):
        with control.run_state(world.data) as run:
            run.update(id="current-run", stop_after_pr=False, ending=False)
        record(world.data, "o/r", {"number": 7}, "started", step="testing", pull=100)
        (world.data / "status").write_text("Testing #7")
        before = found.state()
        order, history = world.gh.read_order("o/r"), cli.records(world.data)

        # A new eligible issue on GitHub, after the board has cached the active run.
        untagged(world, 10, body="- [ ] The new behavior works.")
        world.gh.items[10]["created_at"] = "2026-12-03T00:00:00Z"
        after = found.state(fresh=fresh)
        cards = {c["number"]: c for c in after["cards"]}
        assert cards[10]["column"] == "open" and cards[10]["can_queue"] and cards[10]["gap"] == ""
        assert cards[10]["created"] == "2026-12-03T00:00:00Z"
        assert cards[10]["queue_position"] is None and world.gh.labels(10) == []
        assert [c["number"] for c in after["cards"] if c["column"] == "queued"] == [9, 8]
        assert cards[7] == next(c for c in before["cards"] if c["number"] == 7)
        assert after["run"] == before["run"] and after["run"]["active"]
        assert after["queue_revision"] == before["queue_revision"]
        assert world.gh.read_order("o/r") == order and cli.records(world.data) == history
        assert [i["number"] for _, i in cli.queue(cfg, world.gh)] == [7, 9, 8]


def test_items_nightshift_would_refuse_cannot_be_queued(world):
    untagged(world, 5, login="stranger", association="NONE")
    untagged(world, 7)
    untagged(world, 3, pull="feature", body="Fixes #7")
    _, found = make(world)
    cards = {c["number"]: c for c in found.state()["cards"]}
    assert not cards[5]["can_queue"] and not cards[7]["can_queue"] and cards[3]["can_queue"]
    assert "PR #3" in cards[7]["note"]
    for slug, number in (("o/r", 5), ("x/y", 7)):
        with pytest.raises(ValueError):
            found.queue(slug, number, True)
    assert world.gh.labels(5) == []


def test_http_needs_the_key_and_validates_input(world, monkeypatch):
    untagged(world, 7)
    cfg, _ = make(world)
    httpd = board.server(cfg, world.gh, world.data)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    key = board.token(world.data)

    def call(path, key="", body=None):
        request = urllib.request.Request(f"http://127.0.0.1:{httpd.server_port}{path}", data=body,
                                         headers={"X-Nightshift-Key": key})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            with opener.open(request, timeout=10) as answer:
                return answer.status, answer.read()
        except urllib.error.HTTPError as error:
            return error.code, error.read()

    good = json.dumps({"repo": "o/r", "number": 7, "queued": True}).encode()
    try:
        status, page = call("/")
        assert status == 200 and b"Nightshift" in page and key.encode() not in page
        assert call("/api/board")[0] == call("/api/queue", "wrong", good)[0] == 403
        assert world.gh.labels(7) == []
        assert json.loads(call("/api/board", key)[1])["cards"][0]["number"] == 7
        for bad in (b"[]", b"no", b'{"repo": "o/r", "number": "7", "queued": true}', b"x" * 2000):
            assert call("/api/queue", key, bad)[0] == 400
        assert call("/api/queue", key, good)[0] == 200 and world.gh.labels(7) == ["nightshift"]
        dismiss = b'{"repo": "o/r", "number": 7}'
        assert call("/api/dismiss", "wrong", dismiss)[0] == 403
        assert call("/api/dismiss", key, dismiss)[0] == 400
        assert world.gh.labels(7) == ["nightshift"]
        world.gh.remove_label("o/r", 7, "nightshift")
        world.gh.add_label("o/r", 7, "nightshift-stopped")
        assert call("/api/dismiss", key, dismiss)[0] == 200
        assert world.gh.labels(7) == []
        assert json.loads(call("/api/board", key)[1])["cards"][0]["column"] == "open"
        assert call("/api/reset", key, b'{"agent": "codex", "day": 1, "at": "09:00", "zone": "Europe/Berlin"}')[0] == 200
        assert json.loads((world.data / "weeks.json").read_text())["codex"]["at"] == "09:00"
        assert call("/api/reset", key, b'{"agent": "codex", "day": true, "at": "09:00", "zone": "UTC"}')[0] == 400
        assert call("/api/models", key, b'{"agent": "claude", "model": "opus", "review_model": "sonnet"}')[0] == 200
        assert json.loads(call("/api/board", key)[1])["models"]["claude"] == {
            "model": "opus", "review_model": "sonnet", "models": {}, "choices": []}
        assert call("/api/models", key, b'{"agent": "claude", "model": "", "review_model": "", "models": {"high": "opus"}}')[0] == 200
        assert json.loads(call("/api/board", key)[1])["models"]["claude"]["models"] == {"high": "opus"}
        for bad in (b'{"huge": "x"}', b'{"high": ""}', b'{"high": 1}', b'{"high": ["x"]}', b'{"high": "--settings"}', b'"x"', b'null'):
            assert call("/api/models", key, b'{"agent": "claude", "model": "", "review_model": "", "models": ' + bad + b'}')[0] == 400
        assert json.loads(call("/api/board", key)[1])["models"]["claude"]["models"] == {"high": "opus"}
        # Graceful control is authenticated, persisted and bound to the displayed run.
        stop = b'{"id": "first-run", "stop_after_pr": true}'
        assert call("/api/run", key, stop)[0] == 400  # idle
        commands = []
        monkeypatch.setattr(control.proc, "run", lambda argv, **kw: commands.append(argv) or proc.Result(0, ""))
        with cli.locked(world.data):
            with control.run_state(world.data) as state:
                state.update(id="first-run", stop_after_pr=False, ending=False)
            assert call("/api/run", "wrong", stop)[0] == 403
            for bad in (b'{"stop_after_pr": true}', b'{"id": "first-run", "stop_after_pr": "true"}',
                        b'{"id": 1, "stop_after_pr": true}', b'{"id": "old-run", "stop_after_pr": true}'):
                assert call("/api/run", key, bad)[0] == 400
            assert call("/api/run", key, stop)[0] == 200 and not commands
            run = json.loads(call("/api/board?fresh", key)[1])["run"]
            assert run["active"] and run["stop_after_pr"] and run["id"] == "first-run"
            assert board.Board(cfg, world.gh, world.data).state()["run"]["stop_after_pr"]
            assert world.gh.labels(7) == []  # control never edits queue labels
            assert call("/api/run", key, b'{"id": "first-run", "stop_after_pr": false}')[0] == 200
            assert not json.loads(call("/api/board", key)[1])["run"]["stop_after_pr"]
            assert call("/api/run", key, stop)[0] == 200
            assert call("/api/run", key, b'{"start": false}')[0] == 200
            assert commands[-1] == ["systemctl", "--user", "stop", "--no-block", control.UNIT]
            with control.run_state(world.data) as state:
                state["ending"] = True
            assert call("/api/run", key, b'{"id": "first-run", "stop_after_pr": false}')[0] == 400
        assert not json.loads(call("/api/board", key)[1])["run"]["stop_after_pr"]
        with cli.locked(world.data):
            with control.run_state(world.data) as state:
                state.update(id="second-run", stop_after_pr=False, ending=False)
            assert call("/api/run", key, stop)[0] == 400
            assert not json.loads(call("/api/board", key)[1])["run"]["stop_after_pr"]
    finally:
        httpd.shutdown()
        httpd.server_close()
    assert (world.data / "board-token").stat().st_mode & 0o777 == 0o600


@pytest.mark.parametrize("title, body, effort, gap", [
    ("Add a theme", "### Acceptance criteria\n\n- [ ] It is dark.", "effort: medium", ""),
    ("Add a theme", "**Definition of done**\nIt is dark.", "effort: high", ""),
    ("Add a theme", "- [ ] It is dark.", "effort: instant", ""),
    ("Add a theme", "It should meet the acceptance criteria.", "effort: medium", "lacks acceptance criteria"),
    ("Add a theme", "- [ ] It is dark.", "bug", ""),
    ("Add a theme", None, "bug", "lacks acceptance criteria"),
    ("Acceptance: is it right?", "- [ ] Yes", "effort: instant", "for you, not for an agent"),
    ("P0 outcome: verified delivery", "- [ ] Yes", "effort: high", "for you, not for an agent"),
    ("Outcome: Configurable parts", "- [ ] Yes", "effort: high", "for you, not for an agent"),
    ("Show the outcome: merged or not", "- [ ] Yes", "effort: medium", ""),
    ("[Outcome] A store of its own", "- [ ] Yes", "effort: instant", "for you, not for an agent"),
    ("Acceptance test on real devices: 0.2.0", "- [ ] Yes", "effort: instant", "for you, not for an agent"),
    ("[Delivery] Build the store", "- [ ] It opens.", "effort: high", ""),
    ("[MVP Acceptance] Try it", "- [ ] Yes", "effort: instant", "for you, not for an agent"),
])
def test_the_board_tells_what_an_issue_lacks(world, title, body, effort, gap):
    untagged(world, 7, title=title, body=body)
    world.gh.add_label("o/r", 7, effort)
    untagged(world, 8, title=title, body=body or "", pull="topic")
    _, found = make(world)
    card = {c["number"]: c for c in found.state()["cards"]}
    assert (card[7]["gap"], card[8]["gap"]) == (gap, None)
    found.queue("o/r", 7, True)  # advice only
    assert next(c for c in found.state(fresh=True)["cards"] if c["number"] == 7)["gap"] is None


def test_an_issue_that_depends_on_open_ones_is_not_ready(world):
    for number in (3, 4, 5):
        untagged(world, number, body="- [ ] Yes")
    for number, body in ((7, "#5. Depends on #3, #4 and #99."), (8, "Blocked by #8 and\n#4"), (9, "It depends on the size, see #3.")):
        untagged(world, number, body=body + "\n- [ ] Yes")
        world.gh.add_label("o/r", number, "effort: medium")
    _, found = make(world)

    def gaps():
        found.cache.clear()
        return {c["number"]: c["gap"] for c in found.state()["cards"] if c["number"] > 6 and c["column"] == "open"}

    assert gaps() == {7: "waits for #3 and #4", 8: "waits for #4", 9: ""}
    world.gh.items[4]["state"] = "closed"
    assert gaps() == {7: "waits for #3", 8: "", 9: ""}


def test_move_http_route_validates_and_rejects_stale_requests_without_a_socket(world, monkeypatch):
    world.gh.add(7)
    cfg, _ = make(world)
    monkeypatch.setattr(board, "ThreadingHTTPServer", lambda address, handler: SimpleNamespace(handler=handler))
    httpd = board.server(cfg, world.gh, world.data)
    key = board.token(world.data)

    def call(path, body=None, given=key):
        data = json.dumps(body).encode() if body is not None else b""
        method = "POST" if body is not None else "GET"
        handler = object.__new__(httpd.handler)
        handler.rfile = BytesIO(f"{method} {path} HTTP/1.0\r\nX-Nightshift-Key: {given}\r\nContent-Length: {len(data)}\r\n\r\n".encode() + data)
        handler.wfile = BytesIO()
        handler.handle_one_request()
        head, _, answer = handler.wfile.getvalue().partition(b"\r\n\r\n")
        return int(head.split()[1]), json.loads(answer)

    status, state = call("/api/board")
    assert status == 200
    move = {"repo": "o/r", "number": 7, "direction": 1, "revision": state["queue_revision"]}
    assert call("/api/move", move, "wrong")[0] == 403
    for bad in ({**move, "direction": True}, {**move, "number": "7"}, {**move, "revision": 0},
                {**move, "direction": 0}, {**move, "repo": "o/unknown"}):
        assert call("/api/move", bad)[0] == 400
    assert call("/api/move", move)[0] == 400  # singleton boundary
    world.gh.add(8)
    move["revision"] = call("/api/board?fresh")[1]["queue_revision"]
    assert call("/api/move", move)[0] == 200
    assert call("/api/move", move)[0] == 400
    cards = call("/api/board")[1]["cards"]
    assert [c["number"] for c in cards] == [8, 7]
    assert [c["queue_position"] for c in cards] == [0, 1]


def test_what_the_board_changed_is_shown_although_the_lists_of_github_lag(world, monkeypatch):
    for number in (7, 8):
        untagged(world, number)
        world.gh.add_label("o/r", number, "nightshift-stopped")
    _, found = make(world)
    old = [dict(i) for i in world.gh.open_items("o/r")]
    monkeypatch.setattr(world.gh, "open_items", lambda slug: old)
    found.dismiss("o/r", 7)
    found.queue("o/r", 8, True)
    assert columns(found) == {7: "open", 8: "queued"}
    world.gh.add_label("o/r", 7, "nightshift-stopped")  # a later change counts as soon as it is listed
    old[:] = [dict(i) for i in world.gh.items.values()]
    assert columns(found) == {7: "stopped", 8: "queued"}
    world.gh.items[8].update(state="closed", state_reason="completed", closed_at="2026-12-03T00:00:00Z")
    found.changed("o/r", 8)
    assert columns(found) == {7: "stopped", 8: "merged"}


def test_a_stopped_item_says_what_failed_and_what_the_agent_answered(world):
    world.gh.add(7)
    world.run(claude=[{"answer": "Already exists\n\nsince #234."}])
    _, found = make(world)
    assert found.state()["cards"][0]["note"] == "claude changed nothing.\nclaude: Already exists since #234."
    world.repo = 'test = "bash ci"\n'
    world.push("main", "echo true > ci")
    world.gh.remove_label("o/r", 7, "nightshift-stopped")
    world.gh.add_label("o/r", 7, "nightshift")
    world.run(claude=[{"shell": "echo 'echo LoginTest \\> works FAILED; exit 1' > ci"}, {"answer": "Not my change."}])
    note = found.state(fresh=True)["cards"][0]["note"]
    assert note == "The tests fail, and claude changed nothing in response.\nLoginTest > works FAILED\nclaude: Not my change."
