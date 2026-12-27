"""#13: a run starts by itself before capacity expires."""
import json
import time

import pytest
from conftest import APPROVE

from nightshift import board, cli, config, control
from nightshift.agents import Unavailable
from nightshift.quota import Quota
from nightshift.records import record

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
    made.quota.save("claude", windows=[week(20, 1)])
    made.quota.save("codex", windows=[week(80, 6)])
    made.started = []
    monkeypatch.setattr(control, "start", lambda data, *options: made.started.append(options))
    return made


def look(found):
    found.looked = float("-inf")
    found.cache.clear()
    found.start_spare()
    return len(found.started)


def test_a_run_starts_when_the_rest_just_fits_into_the_last_windows(tmp_path):
    # A full 5-hour window takes 9 % of the week as long as nothing else is known: 5 windows for 40 %.
    assert quota(tmp_path, claude=[week(60, 24 / 24)], codex=[week(80, 6)]).pick(set()) == ("claude", "codex")
    # Codex writes if only its week ends soon, whatever Claude has left.
    assert quota(tmp_path, claude=[week(10, 5)], codex=[week(50, 1)]).pick(set()) == ("codex", "claude")
    for claude in (week(0, 6.9), week(60, 27 / 24), week(95, 0.8)):  # a new week, too early, only what is kept
        with pytest.raises(Unavailable):
            quota(tmp_path, claude=[claude], codex=[week(80, 6)]).pick(set())
    with pytest.raises(Unavailable):  # nothing left in the short window
        quota(tmp_path, claude=[week(20, 1), week(95, 0.1, 300)], codex=[week(80, 6)]).pick(set())


def test_the_time_of_the_next_start(tmp_path):
    def hours(used, days, **more):
        return (quota(tmp_path, claude=[week(used, days)], **more).expiring_at("claude") - time.time()) / 3600
    assert hours(60, 7) == pytest.approx(7 * 24 - 25, abs=0.01)
    assert hours(100, -1) == pytest.approx(6 * 24 - 60, abs=0.01)  # an old snapshot: all of a new week is left
    assert quota(tmp_path).expiring_at("local") == float("inf")
    for _ in range(3):  # recorded items: a full window takes 20 % of the week, so 3 windows for 40 %
        record(tmp_path, "o/r", {"number": 1}, "merged", implementer="claude", used={"claude": 4}, short={"claude": 20})
    assert hours(60, 7) == pytest.approx(7 * 24 - 15, abs=0.01)


def test_nothing_that_costs_money_is_used(tmp_path):
    router = 'reviewer = "openrouter"\n[openrouter]\nmodel = "x/y"\n'
    with pytest.raises(Unavailable):
        quota(tmp_path, router, claude=[week(20, 1)], codex=[week(20, 1)]).pick(set())


def test_a_run_with_spare_capacity_ends_when_nothing_would_expire(world):
    def limits(used):
        return {"status": "allowed", "unifiedWindows": {"seven_day": {"utilization": used, "resetsAt": time.time() + 0.9 * DAY}}}
    for number in (7, 8):
        world.gh.add(number)
    world.data.mkdir()
    cfg = config.parse(world.settings + '[repos."o/r"]\n' + world.repo)
    Quota(cfg, world.data).save("claude", windows=[week(20, 0.9)])
    (world.state / "claude.json").write_text(json.dumps([{"shell": "echo a > new", "limits": limits(0.8)}]))
    (world.state / "codex.json").write_text(json.dumps([APPROVE]))
    out = []
    assert cli.run(cfg, world.gh, world.data, echo=out.append, spare=True) == 1
    assert [c["name"] for c in world.calls] == ["claude", "codex"]
    assert world.gh.labels(7) == ["nightshift-merged"] and world.gh.labels(8) == ["nightshift"]
    assert out[-1] == "Run ended: No capacity to spare now. 1 item(s) stay queued."


def test_it_is_off_until_the_owner_turns_it_on(found):
    assert look(found) == 0 and found.state()["spare"] == {"on": False, "ready": False, "note": "", "at": 0}
    control.set_spare(found.data, True)
    assert "the week of Claude ends soon" in found.state()["spare"]["note"]
    assert look(found) == 1 and found.started == [("--spare",)]
    assert look(found) == 1  # not again at once
    state = found.state()["spare"]
    assert state["note"] == "Pauses until {at}." and state["at"] == control.spare(found.data)["after"]
    control.set_spare(found.data, False)
    assert look(found) == 1


def test_it_needs_work_and_known_limits(found, world):
    control.set_spare(found.data, True)
    found.quota.save("claude", windows=[week(60, 6)])
    assert look(found) == 0 and found.state()["spare"]["note"].startswith("Starts {at} to use up the week of")
    assert found.state()["spare"]["at"] - time.time() == pytest.approx(6 * DAY - 25 * 3600, abs=5)
    found.quota.save("claude", windows=[])
    found.quota.save("codex", windows=[])
    assert look(found) == 0 and "not known yet" in found.state()["spare"]["note"]
    found.quota.save("claude", windows=[week(20, 1)])
    cli.record(found.data, "o/r", {"number": 7}, "error")  # tried today and still queued
    assert look(found) == 0 and found.state()["spare"]["prompt"] == "claude"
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


def test_the_five_hour_window_has_no_say_in_who_implements(tmp_path):
    found = Quota(config.parse(REPO), tmp_path)
    found.refresh = lambda *_: None
    found.save("claude", windows=[week(40, 1), week(40, 0.2, 300)])  # 60 % would expire tomorrow
    found.save("codex", windows=[week(50, 3.5), week(0, 0.2, 300)])
    assert found.pick(set()) == ("claude", "codex")


def test_an_old_value_of_claude_is_tried_on_the_last_day(tmp_path):
    def run(age, days, **more):
        found = Quota(config.parse(REPO), tmp_path, **more)
        found.refresh = lambda *_: None
        found.save("codex", windows=[week(80, 6)])
        found.save("claude", windows=[week(100, days)])
        path = found._path("claude")
        path.write_text(json.dumps({**json.loads(path.read_text()), "at": time.time() - age * DAY}))
        return found

    assert run(2, 0.9, spare=True).pick(set()) == ("claude", "codex")
    assert run(2, 0.9).windows("claude")[0]["used"] == 100  # what is shown and recorded stays as it was said
    for age, days in ((0.5, 0.9), (2, 1.5)):
        with pytest.raises(Unavailable):
            run(age, days, spare=True).pick(set())


def test_empty_queue_prompts_without_starting_or_selecting_work(found, world, monkeypatch):
    now = 1798352880  # Sunday 07:28 in Berlin
    monkeypatch.setattr(time, "time", lambda: now)
    world.gh.remove_label("o/r", 7, "nightshift")
    control.set_spare(found.data, True)
    (found.data / "roles.json").write_text('{"implementer":"codex","reviewer":"claude"}')
    reset = now + 31 * 3600 + 60
    found.quota.save("codex", windows=[week(37, 275 / 1440, 300), week(6, (reset - now) / DAY)])
    found.quota.save("claude", windows=[week(70, 2)])
    assert look(found) == 0
    spare = found.state()["spare"]
    assert spare["prompt"] == "codex" and spare["at"] == reset and "94%" in spare["note"]
    assert not spare["ready"] and not world.gh.labels(7)
    found.quota.save("claude", windows=[week(99, 2)])
    assert "prompt" not in found.state()["spare"]
    found.quota.save("claude", windows=[week(70, 2)])
    monkeypatch.setattr(time, "time", lambda: now + 901)
    assert "prompt" not in found.state()["spare"]
    monkeypatch.setattr(time, "time", lambda: now)
    world.gh.add_label("o/r", 7, "nightshift")
    assert look(found) == 1 and "prompt" not in found.state()["spare"]


def test_overview_capacity_is_independent_of_automatic_starts(found, world, monkeypatch):
    world.gh.remove_label("o/r", 7, "nightshift")
    assert found.state()["capacity"]
    assert not control.spare(found.data)["on"] and not found.started
    found.quota.save("claude", windows=[week(95, 6)])  # keep the weekly reserve
    assert not found.state()["capacity"]
    found.quota.save("claude", windows=[week(20, 6), week(95, 0.1, 300)])
    assert not found.state()["capacity"]  # short window also has a reserve
    found.quota.save("claude", windows=[week(20, 6)])
    found.problem = "Repository status unavailable"
    assert not found.state()["capacity"]
    found.problem = ""
    world.gh.add_label("o/r", 7, "nightshift")
    found.cache.clear()
    assert not found.state()["capacity"]
    world.gh.remove_label("o/r", 7, "nightshift")
    found.cache.clear()
    monkeypatch.setattr(board, "run_active", lambda _: True)
    assert not found.state()["capacity"]


def test_overview_capacity_needs_fresh_known_limits_and_an_eligible_pair(found, world, monkeypatch):
    world.gh.remove_label("o/r", 7, "nightshift")
    now = time.time()
    for name in ("claude", "codex"):
        path = found.quota._path(name)
        saved = path.read_text()
        path.unlink()
        assert not found.state()["capacity"]
        path.write_text(saved)
    found.quota.save("codex", windows=[])
    assert not found.state()["capacity"]
    found.quota.save("codex", windows=[week(20, 6)])
    monkeypatch.setattr(time, "time", lambda: now + 901)
    assert not found.state()["capacity"]
    found.quota.save("codex", windows=[week(20, 6)])
    assert found.state()["capacity"]  # Claude's existing freshness window is one day
    monkeypatch.setattr(time, "time", lambda: now + DAY + 1)
    found.quota.save("codex", windows=[week(20, 6)])
    assert not found.state()["capacity"]
    monkeypatch.setattr(time, "time", lambda: now)
    for name in ("claude", "codex"):
        found.quota.save(name, windows=[week(20, 6)])
    (found.data / "roles.json").write_text('{"implementer":"claude","reviewer":"claude"}')
    assert not found.state()["capacity"]  # no second review model
    (found.data / "roles.json").unlink()
    found.cfg = config.parse('implementer = "openrouter"\nreviewer = "claude"\n[openrouter]\nmodel = "x/y"\n' + REPO)
    found.quota = Quota(found.cfg, found.data)
    assert not found.state()["capacity"]  # paid capacity is not subscription capacity
