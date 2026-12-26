"""#13: a run starts by itself before capacity expires."""
import json
import time

import pytest
from conftest import APPROVE

from nightshift import board, cli, config, control
from nightshift.agents import Unavailable
from nightshift.quota import Quota

REPO = '[repos."o/r"]\ntest = "true"\n'
DAY = 86400


def week(used, days, minutes=10080):
    return {"name": "week", "minutes": minutes, "used": used, "resets": time.time() + days * DAY}


def quota(tmp_path, text="", **windows):
    found = Quota(config.parse(text + REPO), tmp_path, spare=True)
    found.refresh = lambda *_: None
    for name, value in windows.items():
        found.save(name, windows=value)
    return found


@pytest.fixture
def found(world, monkeypatch):
    """A board with one queued item, much to spare and a recorded start."""
    monkeypatch.setattr(Quota, "refresh", lambda *_: None)
    monkeypatch.setattr(board, "sandbox_problem", lambda cfg: "")
    world.data.mkdir()
    world.gh.add(7)
    made = board.Board(config.parse(REPO), world.gh, world.data)
    made.quota.save("claude", windows=[week(20, 2)])
    made.quota.save("codex", windows=[week(80, 6)])
    made.started = []
    monkeypatch.setattr(control, "start", lambda data, *options: made.started.append(options))
    return made


def look(found):
    found.looked = float("-inf")
    found.cache.clear()
    found.start_spare()
    return len(found.started)


def test_only_what_would_expire_is_used(tmp_path):
    assert quota(tmp_path, claude=[week(20, 2)], codex=[week(80, 6)]).pick(set()) == ("claude", "codex")
    # Codex writes if only Codex has something to spare, whatever Claude has left.
    assert quota(tmp_path, claude=[week(70, 3)], codex=[week(50, 1)]).pick(set()) == ("codex", "claude")
    for claude in (week(50, 4), week(65, 2), week(95, 0.8)):  # behind, only with the reserve, only the reserve left
        with pytest.raises(Unavailable):
            quota(tmp_path, claude=[claude], codex=[week(80, 6)]).pick(set())
    with pytest.raises(Unavailable):  # nothing left in the short window
        quota(tmp_path, claude=[week(20, 2), week(95, 0.1, 300)], codex=[week(80, 6)]).pick(set())


def test_the_time_of_the_next_start(tmp_path):
    found = quota(tmp_path, claude=[week(40, 7)])  # 50 % without the reserve: half a week before the reset
    assert found.expiring_at("claude") - time.time() == pytest.approx(3.5 * DAY, abs=5)
    found = quota(tmp_path, claude=[week(100, -1)])  # an old snapshot: 90 % of a new week with six days to go
    assert found.expiring_at("claude") == 0
    found = quota(tmp_path, claude=[week(100, -0.1)])
    assert found.expiring_at("claude") - time.time() == pytest.approx(0.6 * DAY, abs=5)
    assert found.expiring_at("local") == float("inf")


def test_nothing_that_costs_money_is_used(tmp_path):
    router = 'reviewer = "openrouter"\n[openrouter]\nmodel = "x/y"\n'
    with pytest.raises(Unavailable):
        quota(tmp_path, router, claude=[week(20, 2)], codex=[week(20, 2)]).pick(set())


def test_a_run_with_spare_capacity_ends_when_nothing_would_expire(world):
    def limits(used):
        return {"status": "allowed", "unifiedWindows": {"seven_day": {"utilization": used, "resetsAt": time.time() + 2 * DAY}}}
    for number in (7, 8):
        world.gh.add(number)
    world.data.mkdir()
    cfg = config.parse(world.settings + '[repos."o/r"]\n' + world.repo)
    Quota(cfg, world.data).save("claude", windows=[week(20, 2)])
    (world.state / "claude.json").write_text(json.dumps([{"shell": "echo a > new", "limits": limits(0.8)}]))
    (world.state / "codex.json").write_text(json.dumps([APPROVE]))
    out = []
    assert cli.run(cfg, world.gh, world.data, echo=out.append, spare=True) == 1
    assert [c["name"] for c in world.calls] == ["claude", "codex"]
    assert world.gh.labels(7) == ["nightshift-merged"] and world.gh.labels(8) == ["nightshift"]
    assert out[-1] == "Run ended, 1 item(s) stay queued."


def test_it_is_off_until_the_owner_turns_it_on(found):
    assert look(found) == 0 and found.state()["spare"] == {"on": False, "ready": False, "note": ""}
    control.set_spare(found.data, True)
    assert "Claude has more left" in found.state()["spare"]["note"]
    assert look(found) == 1 and found.started == [("--spare",)]
    assert look(found) == 1  # not again at once
    assert found.state()["spare"]["note"].startswith("Pauses until")
    control.set_spare(found.data, False)
    assert look(found) == 1


def test_it_needs_work_and_known_limits(found, world):
    control.set_spare(found.data, True)
    found.quota.save("claude", windows=[week(60, 6)])
    assert look(found) == 0 and found.state()["spare"]["note"].startswith("Starts ")
    found.quota.save("claude", windows=[])
    found.quota.save("codex", windows=[])
    assert look(found) == 0 and "not known yet" in found.state()["spare"]["note"]
    found.quota.save("claude", windows=[week(20, 2)])
    cli.record(found.data, "o/r", {"number": 7}, "error")  # tried today and still queued
    assert look(found) == 0 and "Nothing is queued" in found.state()["spare"]["note"]
    world.gh.add(8)
    assert look(found) == 1


def test_no_start_during_a_run_or_after_the_owner_stopped_one(found, monkeypatch):
    control.set_spare(found.data, True)
    monkeypatch.setattr(control.proc, "run", lambda argv, **more: control.proc.Result(0, ""))
    with cli.locked(found.data) as mine:
        assert mine and look(found) == 0
        control.stop(found.data)
    assert look(found) == 0 and found.state()["spare"]["on"]
    assert control.spare(found.data)["after"] - time.time() == pytest.approx(12 * 3600, abs=5)


def test_a_failed_start_does_not_end_the_clock(found, monkeypatch, capsys):
    def refuse(*_):
        raise ValueError("no systemd")
    monkeypatch.setattr(control, "start", refuse)
    control.set_spare(found.data, True)
    look(found)
    assert "no systemd" in capsys.readouterr().out


def test_the_reserve_of_the_week_is_used_on_its_last_day(tmp_path):
    only = 'implementer = "claude"\nreviewer = "codex"\n' + REPO

    def run(*windows, codex=(week(20, 5),), **more):
        found = Quota(config.parse(only), tmp_path, **more)
        found.refresh = lambda *_: None
        found.save("claude", windows=list(windows))
        found.save("codex", windows=list(codex))
        return found

    assert run(week(94, 0.5)).fits("medium")  # 6 % left, 5 % are kept
    assert not run(week(94, 0.7)).fits("medium") and not run(week(94, 3)).fits("medium")
    # It is said when enough is released, not only when the limit is reset.
    assert run(week(94, 0.7)).free_at("claude", {}) - time.time() == pytest.approx(0.1 * DAY, abs=5)
    assert run(week(94, 3)).free_at("claude", {}) - time.time() == pytest.approx(2.4 * DAY, abs=5)
    assert run(week(94, 0.7)).free_at("claude", {10080: 3}) - time.time() == pytest.approx(0.4 * DAY, abs=5)
    assert run(week(94, 0.7)).free_at("claude", {10080: 8}) - time.time() == pytest.approx(0.7 * DAY, abs=5)
    assert not run(week(94, 0.1), week(91, 0.1, 300)).fits("medium")  # the short window keeps its reserve
    assert run(week(100, 0.1)).free_at("claude", {}) - time.time() == pytest.approx(0.1 * DAY, abs=5)
    assert run(week(95, 0.1), spare=True).pick(set()) == ("claude", "codex")
    # 10 % left: more than kept plus the time until the reset in the last ten hours.
    assert run(week(90, 2)).expiring_at("claude") - time.time() == pytest.approx((2 - 7 / 17) * DAY, abs=5)
