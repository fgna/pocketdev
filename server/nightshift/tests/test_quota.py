import json
import time

import pytest
from conftest import APPROVE

from nightshift import board, cli, config
from nightshift.agents import Unavailable
from nightshift.quota import Quota, choose, choose_models
from nightshift.records import record

REPO = '[repos."o/r"]\ntest = "true"\n'
ROUTER = '[openrouter]\nmodel = "qwen/some-coder"\nmax_usd = 1\n'
WRITE = {"shell": "date +%N > new"}


def limits(five=0.5, week=0.5, status="allowed", reset=7200):
    now = int(time.time())
    return {"status": status, "resetsAt": now + reset, "unifiedWindows": {
        "five_hour": {"utilization": five, "resetsAt": now + reset},
        "seven_day": {"utilization": week, "resetsAt": now + 300_000}}}


def quota(tmp_path, text="", **used):
    """`used`: percent used and hours to the reset of the weekly window per provider."""
    found = Quota(config.parse(text + REPO), tmp_path)
    found.refresh = lambda: None
    for name, (percent, hours) in used.items():
        found.save(name, windows=[{"name": "week", "minutes": 10080, "used": percent,
                                   "resets": time.time() + hours * 3600}])
    return found


def names(world):
    return [call["name"] for call in world.calls]


def test_the_subscription_with_more_to_spare_implements(tmp_path):
    assert quota(tmp_path).pick(set()) == ("claude", "codex")
    assert quota(tmp_path, claude=(70, 80), codex=(20, 80)).pick(set()) == ("codex", "claude")
    # Half of Claude's week would expire in five hours: use it, although Codex has more left.
    assert quota(tmp_path, claude=(50, 5), codex=(20, 80)).pick(set()) == ("claude", "codex")


def test_reserve_and_reset(tmp_path):
    found = quota(tmp_path, claude=(91, 30), codex=(20, 80))
    with pytest.raises(Unavailable) as stop:
        found.pick(set())
    # 9 % are left. The reserve of 10 % shrinks to that 21.6 hours before the reset.
    assert not stop.value.provider and stop.value.until - time.time() == pytest.approx(8.4 * 3600, abs=5)
    assert quota(tmp_path, "reserve = 5\n", claude=(91, 30), codex=(20, 80)).pick(set())
    assert quota(tmp_path, claude=(91, -1), codex=(20, 80)).pick(set())  # the window has reset


def test_nobody_reviews_a_branch_they_worked_on(tmp_path):
    found = quota(tmp_path)
    assert found.pick({"codex"}) == ("codex", "claude")
    assert found.pick({"claude", "codex"}) is None
    fixed = quota(tmp_path, 'implementer = "claude"\nreviewer = "codex"\n')
    assert fixed.pick({"codex"}) == ("codex", "claude")


def test_paid_model_only_fills_the_gap(tmp_path):
    both = 'implementer = ["claude", "codex", "openrouter"]\nreviewer = ["claude", "codex", "openrouter"]\n' + ROUTER
    assert quota(tmp_path, both, claude=(89, 80), codex=(89, 80)).pick(set())[1] != "openrouter"
    assert quota(tmp_path, both, claude=(95, 80), codex=(20, 80)).pick(set()) == ("codex", "openrouter")


def test_limit_in_the_middle_continues_with_the_other_agents(world):
    world.settings += 'implementer = ["claude", "codex"]\nreviewer = ["codex", "openrouter"]\n' + ROUTER
    world.gh.add(7)
    row = world.run(claude=[{"limits": limits(1, status="rejected"), "answer": "You've hit your 5-hour limit"}],
                    codex=[WRITE], opencode=[{**APPROVE, "cost": 0.25}])
    assert row["outcome"] == "merged" and names(world) == ["claude", "codex", "opencode"]
    argv, env = world.calls[2]["argv"], world.calls[2]["env"]
    assert argv[argv.index("--model") + 1] == "openrouter/qwen/some-coder"
    rules = json.loads(env["OPENCODE_PERMISSION"])
    assert rules["*"] == rules["external_directory"] == "deny" and "edit" not in rules and "bash" not in rules
    state = Quota(config.parse(world.settings + REPO), world.data).overview()
    assert state["openrouter"]["usd"] == 0.25 and state["claude"]["windows"][0]["used"] == 100


def test_run_waits_for_a_reset_during_the_night(world, monkeypatch):
    waits = []

    def wait(until, stopped):
        waits.append(until - time.time())
        now = time.time()
        monkeypatch.setattr(time, "time", lambda: now + 7300)

    monkeypatch.setattr(cli, "wait", wait)
    world.gh.add(7)
    row = world.run(claude=[{"limits": limits(1, status="rejected"), "answer": "limit"}, WRITE], codex=[APPROVE])
    assert row["outcome"] == "merged" and len(waits) == 1 and 7000 < waits[0] < 7300


def test_run_ends_if_the_reset_comes_too_late(world):
    world.gh.add(7)
    world.run(claude=[{"limits": limits(1, status="rejected", reset=90_000), "answer": "limit"}])
    assert world.code == 1 and world.gh.labels(7) == ["nightshift"]


@pytest.mark.parametrize("known", [True, False])  # False: a version of Codex that cannot list its models
def test_codex_limits_are_read_without_a_model_call(world, known):
    if known:
        (world.state / "codex-models.json").write_text(json.dumps([
            {"model": "big-1", "displayName": "Big 1", "hidden": False, "upgrade": None},
            {"model": "old-1", "displayName": "Old 1", "hidden": False, "upgrade": "big-1"},
            {"model": "secret-1", "displayName": "Secret 1", "hidden": True, "upgrade": None}]))
    reset = int(time.time()) + 90_000
    (world.state / "codex-limits.json").write_text(json.dumps({
        "primary": {"usedPercent": 12, "windowDurationMins": 300, "resetsAt": reset},
        "secondary": {"usedPercent": 95, "windowDurationMins": 10080, "resetsAt": reset}}))
    world.gh.add(7)
    world.run()
    assert world.code == 1 and not world.calls
    windows = Quota(config.parse(REPO), world.data).windows("codex")
    assert [(w["name"], w["used"]) for w in windows] == [("5 h", 12), ("week", 95)]
    choices = board.Board(config.parse(REPO), world.gh, world.data).state()["models"]["codex"]["choices"]
    assert choices == ([{"id": "big-1", "name": "Big 1"}] if known else [])


def test_paid_model_stops_at_its_budget_and_a_new_run_starts_at_zero(world):
    world.settings += 'implementer = "openrouter"\nreviewer = "codex"\n' + ROUTER
    world.gh.add(7)
    world.gh.add(8)
    world.run(opencode=[{**WRITE, "cost": 1.5}], codex=[APPROVE])
    assert world.code == 1 and names(world) == ["opencode", "codex"] and world.gh.labels(8) == ["nightshift"]
    assert world.run(opencode=[WRITE], codex=[APPROVE])["outcome"] == "merged"


def test_missing_login_or_model_is_not_the_fault_of_the_item(world):
    world.settings += 'implementer = "openrouter"\nreviewer = "codex"\n' + ROUTER
    world.gh.add(7)
    world.run(opencode=[{"fail": 'level=ERROR error="ProviderModelNotFoundError: x" ' + "y" * 900}])
    assert world.code == 1 and world.gh.labels(7) == ["nightshift"] and not world.gh.said


def test_retry_never_lets_the_earlier_writer_review(world):
    world.gh.add(7)
    world.settings = "corrections = 0\nmerge_wait_minutes = 0\n"
    world.run(claude=[WRITE], codex=[{"answer": '{"verdict": "request_changes", "findings": ["x"]}'}])
    world.gh.add_label("o/r", 7, "nightshift")
    (world.data / "roles.json").write_text('{"implementer": "codex", "reviewer": "claude"}')
    row = world.run(codex=[APPROVE])
    assert row["outcome"] == "merged" and (row["implementer"], row["reviewer"]) == ("claude", "codex")


def test_question_stops_with_the_question(world):
    world.gh.add(7)
    row = world.run(claude=[{"answer": "I looked.\nQUESTION: Keep old data?"}])
    assert (row["code"], row["reason"]) == ("question", "Question: Keep old data?")


SELF = '[claude]\nmodel = "opus"\nreview_model = "sonnet"\n'


def test_own_review_with_another_model_only_if_no_other_subscription_is_free(tmp_path):
    three = 'reviewer = ["codex", "claude", "openrouter"]\n' + ROUTER + SELF
    assert quota(tmp_path, three, claude=(20, 80), codex=(80, 80)).pick(set()) == ("claude", "codex")
    found = quota(tmp_path, three, claude=(20, 80), codex=(100, 80))
    assert found.pick(set()) == found.pick({"claude"}) == ("claude", "claude")
    choose(found.cfg, tmp_path, "claude", "claude")
    assert quota(tmp_path, three, codex=(0, 80)).pick(set()) == ("claude", "claude")


def test_own_review_uses_the_other_model(world):
    world.settings += 'implementer = "claude"\nreviewer = "claude"\n' + SELF
    world.gh.add(7)
    assert world.run(claude=[WRITE, APPROVE])["outcome"] == "merged"
    models = [c["argv"][c["argv"].index("--model") + 1] for c in world.calls]
    assert models == ["opus", "sonnet"] and "claude (sonnet) approved" in world.gh.said[-1][1]


@pytest.mark.parametrize("settings,flags", [
    ('review_model = "same"\n', []), ('model = "big"\nreview_model = "same"\n', ["big", "big"]),
    ('model = "big"\nreview_model = "big"\n', ["big", "big"])])
def test_own_review_with_the_same_model_if_the_owner_allows_it(world, settings, flags):
    world.settings += 'implementer = "codex"\nreviewer = "codex"\n[codex]\n' + settings
    world.gh.add(7)
    assert world.run(codex=[WRITE, APPROVE])["outcome"] == "merged"
    writes, reviews = world.calls  # two calls, and the second one does not continue the first
    assert [c["argv"][c["argv"].index("--model") + 1] for c in world.calls if "--model" in c["argv"]] == flags
    assert "resume" not in reviews["argv"] and "independent reviewer" in reviews["prompt"]
    assert f"codex ({'big' if settings.endswith('big\"\n'.replace(chr(92), '')) else 'same model'}) approved" in world.gh.said[-1][1]


def test_board_chooses_the_agents(world):
    world.data.mkdir()
    cfg = config.parse(ROUTER + REPO)
    choose(cfg, world.data, "codex", "openrouter")
    state = board.Board(cfg, world.gh, world.data).state()
    assert state["roles"] == {"implementer": "codex", "reviewer": "openrouter"} and "claude" in state["quota"]
    assert Quota(cfg, world.data).pick(set()) == ("codex", "openrouter")
    for bad in (("codex", "codex"), ("auto", "gemini")):
        with pytest.raises(ValueError):
            choose(cfg, world.data, *bad)
    with pytest.raises(ValueError):  # no model configured
        choose(config.parse(REPO), world.data, "openrouter", "auto")


def test_board_chooses_the_models(world, monkeypatch, tmp_path):
    world.data.mkdir()
    (tmp_path / "config.toml").write_text(REPO)
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(tmp_path / "config.toml"))
    monkeypatch.setenv("NIGHTSHIFT_DATA", str(world.data))
    cfg = config.load()
    with pytest.raises(ValueError, match="model for reviews"):
        choose(cfg, world.data, "claude", "claude")
    choose_models(cfg, world.data, "claude", "opus", "sonnet")
    choose(cfg, world.data, "claude", "claude")
    state = board.Board(cfg, world.gh, world.data).state()
    assert state["models"] == {"claude": {"model": "opus", "review_model": "sonnet", "models": {}, "choices": []},
                               "codex": {"model": "", "review_model": "", "models": {}, "choices": []}}
    assert config.load().claude == cfg.claude  # the next run reads the same
    for bad in (("claude", "opus", ""), ("claude", "--settings", "sonnet"),
                ("claude", "a b", "sonnet"), ("local", "x", "")):
        with pytest.raises(ValueError):  # the first one is still needed by the chosen roles
            choose_models(cfg, world.data, *bad)
    assert config.load().claude == cfg.claude and cfg.claude.review_model == "sonnet"


def took(tmp_path, *rows):
    """Merged items: effort, share of the week and of the 5-hour window of Claude, which wrote. Codex reviewed for 2 %."""
    for effort, week, short in rows:
        record(tmp_path, "o/r", {"number": 1}, "merged", implementer="claude", reviewer="codex", effort=effort,
               used={"claude": week, "codex": 2}, short={"claude": short, "codex": 2})


def five(found, name, used, hours=3):
    windows = found.snapshot(name).get("windows", [])
    found.save(name, windows=[*windows, {"name": "5 h", "minutes": 300, "used": used, "resets": time.time() + hours * 3600}])


def test_an_item_starts_only_if_it_fits(tmp_path):
    only = 'implementer = "claude"\nreviewer = "codex"\n'
    found = quota(tmp_path, only, claude=(20, 80), codex=(87, 80))
    five(found, "claude", 70)
    assert found.pick(set(), "medium") == ("claude", "codex")  # nothing is known yet
    took(tmp_path, ("medium", 3, 90), ("medium", 3, 25), ("medium", 3, 24), ("instant", 1, 5))
    with pytest.raises(Unavailable, match="claude. The next item probably needs more") as stop:
        found.pick(set(), "medium")  # 30 % are left, but 25 % and the reserve are needed
    assert 10700 < stop.value.until - time.time() < 10900 and not stop.value.provider
    assert found.fits("instant") and not found.fits("medium") and not found.fits("high")  # high: from all of them
    assert found.pick(set())  # work that is already on a branch
    five(found, "claude", 70, hours=0.05)
    found.save("claude", windows=found.snapshot("claude")["windows"][-1:])
    assert found.fits("medium")  # most of it would run after the reset
    found.save("codex", windows=[{"name": "week", "minutes": 10080, "used": 88, "resets": time.time() + 300_000}])
    assert not found.fits("instant")  # the review needs 2 %


def test_a_large_estimate_never_keeps_an_item_from_starting(tmp_path):
    took(tmp_path, ("high", 80, 95))
    found = quota(tmp_path, claude=(24, 80), codex=(20, 80))
    assert found.fits("high")
    assert not quota(tmp_path, claude=(26, 80), codex=(91, 80)).fits("high")


def test_a_smaller_item_goes_first_and_the_order_of_the_owner_returns(world, monkeypatch):
    world.settings += 'implementer = "claude"\nreviewer = "codex"\n'
    for number, effort in ((7, "high"), (8, "instant")):
        world.gh.add(number)
        world.gh.add_label("o/r", number, f"effort: {effort}")
    world.data.mkdir()
    took(world.data, ("high", 5, 50), ("instant", 1, 5))
    five(Quota(config.parse(world.settings + REPO), world.data), "claude", 60)

    def wait(until, stopped):
        now = time.time()
        monkeypatch.setattr(time, "time", lambda: now + 3 * 3600 + 100)

    monkeypatch.setattr(cli, "wait", wait)
    world.run(claude=[{**WRITE, "limits": limits(0.66, reset=3 * 3600)}, {"shell": "echo b > other"}], codex=[APPROVE] * 2)
    rows = [(r["number"], r["outcome"]) for r in cli.records(world.data)]
    assert [n for n, outcome in rows[2:] if outcome == "merged"] == [8, 7]
    assert "o/r#7 needs more than is left now, so another item goes first." in world.out
    row = next(r for r in cli.records(world.data) if r["number"] == 8 and r["outcome"] == "merged")
    assert row["short"]["claude"] == 6


def test_nothing_is_recorded_for_a_window_that_was_reset(tmp_path):
    found = quota(tmp_path, claude=(5, 1))
    before = found.state()
    found.save("claude", windows=[{"name": "week", "minutes": 10080, "used": 20, "resets": time.time() + 160 * 3600}])
    assert found.taken(before, 10080) == {}


def test_quota_shows_what_an_item_takes(tmp_path, monkeypatch):
    monkeypatch.setattr(Quota, "refresh", lambda *_: None)
    took(tmp_path, ("medium", 3, 25))
    quota(tmp_path, claude=(20, 80))
    said = []
    cli.show_quota(config.parse(REPO), tmp_path, said.append)
    assert "  an item takes about 3 % of week" in said
