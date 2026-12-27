"""#12: the model fits the task, and the report shows what it costs."""
import json
import time

import pytest
from conftest import APPROVE, reject

from nightshift import board, cli, config
from nightshift.quota import choose_models

MODELS = '[claude]\nmodel = "usual"\nmodels = { instant = "small", high = "large" }\n'
REPO = '[repos."o/r"]\ntest = "true"\n'


def written_with(world):
    return [c["argv"][c["argv"].index("--model") + 1] for c in world.calls if c["name"] == "claude"]


@pytest.mark.parametrize("labels, model", [
    ([], "usual"), (["effort: instant"], "small"), (["effort: medium"], "large"), (["effort: high"], "large"),
    (["effort: instant", "effort: high"], "large"), (["effort: unknown"], "usual")])
def test_the_label_decides_who_writes(world, labels, model):
    world.settings += MODELS
    world.gh.add(7)
    for label in labels:
        world.gh.add_label("o/r", 7, label)
    row = world.run(claude=[{"shell": "echo a > new"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["model"] == model and written_with(world) == [model]


def test_a_correction_that_did_not_help_gets_the_stronger_model(world):
    world.settings += MODELS
    world.gh.add(7)
    world.gh.add_label("o/r", 7, "effort: instant")
    row = world.run(claude=[{"shell": f"echo {i} > new"} for i in range(3)], codex=[reject("a"), reject("b"), APPROVE])
    assert row["outcome"] == "merged" and written_with(world) == ["small", "small", "large"]


def test_a_correction_that_makes_progress_keeps_the_model(world):
    world.settings += MODELS
    world.gh.add(7)
    world.gh.add_label("o/r", 7, "effort: instant")
    world.repo = 'test = "bash ci"\n'
    world.push("main", "echo true > ci")
    names = ["a", "b", "c", "c"]
    steps = [{"shell": f"echo 'echo {n} FAILED; exit 1' > ci; echo {i} > new"} for i, n in enumerate(names)]
    assert world.run(claude=[*steps, {"shell": "echo true > ci; echo x > new"}], codex=[APPROVE])["outcome"] == "merged"
    assert written_with(world) == ["small"] * 4 + ["large"]


def test_a_pull_request_takes_the_effort_of_its_issue(world):
    world.settings += MODELS
    world.push("feature", "echo x > new")
    world.gh.add(3, body="Closes #7", pull="feature")
    world.gh.add(7)
    world.gh.remove_label("o/r", 7, "nightshift")
    world.gh.add_label("o/r", 7, "effort: instant")
    world.run(claude=[{"shell": "echo y > new"}], codex=[reject("must be y"), APPROVE])
    assert written_with(world) == ["small"]


def test_no_model_can_review_its_own_work(tmp_path):
    with pytest.raises(config.ConfigError, match="must differ"):
        config.parse(MODELS + 'review_model = "small"\n' + REPO)
    cfg = config.parse(MODELS + REPO)
    with pytest.raises(ValueError, match="must differ"):
        choose_models(cfg, tmp_path, "claude", "usual", "large")
    for wrong in ('{ huge = "x" }', '{ high = "" }', '"x"'):
        with pytest.raises(config.ConfigError, match="models"):
            config.parse(f"[codex]\nmodels = {wrong}\n{REPO}")


def test_the_report_compares_models(world):
    def limits(used):
        return {"status": "allowed", "unifiedWindows": {"seven_day": {"utilization": used, "resetsAt": time.time() + 9e4}}}
    world.settings += MODELS
    for number, used in ((7, 0.10), (8, 0.13), (9, 0.18)):
        world.gh.add(number)
        world.gh.add_label("o/r", number, "effort: high")
        row = world.run(claude=[{"shell": f"echo {number} > new", "limits": limits(used)}], codex=[APPROVE])
        assert row["outcome"] == "merged"
    assert row["used"] == {"claude": 5}
    out = []
    cli.report(world.data, echo=out.append)
    assert "  claude, large, effort high: 3 of 3 merged, 0.0 corrections each, about 4.0 % of the week each" in out


def test_models_chosen_on_the_phone_count_in_the_next_run(world, monkeypatch):
    path = world.tmp / "config.toml"
    path.write_text(MODELS + REPO)
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(path))
    monkeypatch.setenv("NIGHTSHIFT_DATA", str(world.data))
    world.data.mkdir()
    cfg = config.load()
    choose_models(cfg, world.data, "claude", "usual", "")  # as an older PocketDev, which does not know about efforts
    assert config.load().claude.models == {"instant": "small", "high": "large"}
    choose_models(cfg, world.data, "claude", "usual", "", {"medium": "other"})
    choose_models(cfg, world.data, "claude", "usual", "")
    assert config.load().claude == cfg.claude and cfg.claude.models == {"medium": "other"}
    choose_models(cfg, world.data, "claude", "usual", "", {})
    assert config.load().claude.models == {}


def test_an_item_merged_by_the_owner_still_counts_in_the_report(world):
    world.settings += MODELS
    world.repo += "merge = false\n"
    world.gh.add(7)
    assert world.run(claude=[{"shell": "echo a > new"}], codex=[APPROVE])["code"] == "manual"
    world.gh.prs[100]["title"] = "Task"
    board.Board(world.cfg, world.gh, world.data).merge("o/r", 7)
    out = []
    cli.report(world.data, echo=out.append)
    assert any(line.startswith("  claude, usual: 1 of 1 merged") for line in out)
    assert "0 of 1 merged without a recorded stop (0.0 %)" in out[1]


def test_report_remembers_stops_before_since_but_not_quota_waits(tmp_path):
    rows = [("a", 1, "stopped"), ("a", 2, "merged"), ("a", 1, "merged"),
            ("b", 1, "unavailable"), ("b", 1, "merged"), ("b", 2, "queued"), ("b", 3, "unavailable")]
    with (tmp_path / "runs.jsonl").open("w") as log:
        for i, (repo, number, outcome) in enumerate(rows):
            print(json.dumps(dict(repo=repo, number=number, outcome=outcome, at=f"2026-12-2{i}")), file=log)
    out = []
    cli.report(tmp_path, since="2026-12-22", echo=out.append)
    assert out[0] == "Not finished, so not counted: b#2, b#3"
    assert out[1].startswith("2 of 2 items merged")
    assert "1 of 2 merged without a recorded stop (50.0 %)" in out[2]


def test_the_board_shows_the_same_results(world):
    world.settings += MODELS
    world.gh.add(7)
    world.gh.add_label("o/r", 7, "effort: high")
    world.data.mkdir()
    found = board.Board(config.parse(REPO), world.gh, world.data)
    assert found.state()["results"] == {"models": [], "weeks": [], "repos": []}
    now = {"at": "2026-12-22T10:00:00+00:00", "repo": "o/r", "implementer": "claude", "model": "large", "effort": "high"}
    rows = [{**now, "number": 1, "outcome": "stopped", "corrections": 2, "used": {}},
            {**now, "number": 7, "outcome": "stopped", "corrections": 2, "used": {"claude": 9}},
            {**now, "number": 7, "outcome": "merged", "corrections": 1, "used": {"claude": 4.24, "codex": 1}},
            {"at": now["at"], "repo": "o/r", "number": 3, "outcome": "merged", "corrections": 0}]  # by an older version
    (world.data / "runs.jsonl").write_text("".join(json.dumps(r) + "\n" for r in rows))
    world.gh.items[7]["state"] = "closed"
    world.gh.items[7]["state_reason"] = "completed"
    world.gh.add_label("o/r", 7, "nightshift-merged")
    state = found.state(fresh=True)
    assert state["results"]["models"] == [{"agent": "claude", "model": "large", "effort": "high", "items": 2, "merged": 1,
                                           "corrections": 1.5, "used": 4.2}]
    assert state["results"]["weeks"] == [{"week": "2026 week 52", "items": 3, "merged": 2, "corrections": 1.0, "used": 4.2}]
    assert state["results"]["repos"] == [{"repo": "o/r", "items": 3, "merged": 2, "corrections": 1.0, "used": 4.2}]
    card = next(c for c in state["cards"] if c["number"] == 7)
    assert (card["column"], card["model"], card["used"]) == ("merged", "large", 4.24)
