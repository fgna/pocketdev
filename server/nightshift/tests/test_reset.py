"""#334: the owner sets the weekly reset, because the reported one can be wrong."""
import json
import time
from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from nightshift import board, config
from nightshift.quota import Quota, choose_reset

REPO = '[repos."o/r"]\ntest = "true"\n'
DAY, WEEK = 86400, 10080


def at(text, zone="Europe/Berlin"):
    return datetime.fromisoformat(text).replace(tzinfo=ZoneInfo(zone)).timestamp()


@pytest.fixture
def found(tmp_path, monkeypatch):
    """Read on a Saturday. Codex reports the next Saturday, but the owner knows that it is Monday."""
    made = Quota(config.parse(REPO), tmp_path)
    made.refresh = lambda *_: None
    made.move = lambda text: monkeypatch.setattr(time, "time", lambda: at(text))
    made.move("2026-12-26 20:00")
    made.save("codex", windows=[{"name": "week", "minutes": WEEK, "used": 40, "resets": at("2027-01-02 08:00")}])
    return made


def week(found):
    (window,) = found.windows("codex")
    return window["used"], window["resets"]


def test_the_time_of_the_owner_replaces_the_reported_one(found, tmp_path):
    assert week(found) == (40, at("2027-01-02 08:00")) and found.overview()["codex"]["reset"] is None
    before = found.expiring_at("codex")
    choose_reset(tmp_path, "codex", 1, "09:00", "Europe/Berlin")
    assert week(found) == (40, at("2026-12-28 09:00")) and found.windows("codex")[0]["set"]
    assert found.overview()["codex"]["reset"] == {"day": 1, "at": "09:00", "zone": "Europe/Berlin"}
    assert found.expiring_at("codex") == before - at("2027-01-02 08:00") + at("2026-12-28 09:00")
    assert found.pick(set()) == ("codex", "claude")  # it ends soon
    found.block("codex", at("2027-01-02 08:00"))  # said together with a rejected call
    assert found.blocked["codex"] == at("2026-12-28 09:00")
    choose_reset(tmp_path, "codex", 1, "", "")
    assert week(found) == (40, at("2027-01-02 08:00"))


def test_after_the_reset_nothing_is_used_until_the_subscription_says_otherwise(found, tmp_path):
    choose_reset(tmp_path, "codex", 1, "09:00", "Europe/Berlin")
    found.move("2026-12-28 08:59")
    assert week(found) == (40, at("2026-12-28 09:00"))
    found.move("2026-12-28 09:01")
    assert week(found) == (0, at("2027-01-04 09:00"))
    found.save("codex", windows=[{"name": "week", "minutes": WEEK, "used": 45, "resets": at("2027-01-02 08:00")}])
    assert week(found) == (45, at("2027-01-04 09:00"))  # there was no reset


def test_the_time_zone_is_the_one_of_the_owner(found, tmp_path):
    choose_reset(tmp_path, "codex", 7, "00:30", "Europe/Berlin")  # still Saturday on a server with UTC
    assert week(found)[1] == at("2026-12-26 23:30", "UTC")
    choose_reset(tmp_path, "codex", 1, "09:00", "America/New_York")
    assert week(found)[1] == at("2026-12-28 14:00", "UTC")


def test_the_time_stays_the_same_when_the_clocks_change(found, tmp_path):
    choose_reset(tmp_path, "codex", 1, "09:00", "Europe/Berlin")
    assert found.own_reset("codex", at("2027-03-22 09:00")) == at("2027-03-29 07:00", "UTC")
    assert found.own_reset("codex", at("2027-03-22 08:59")) == at("2027-03-22 08:00", "UTC")


@pytest.mark.parametrize("values", [("local", 1, "09:00", "UTC"), ("codex", 0, "09:00", "UTC"), ("codex", 8, "09:00", "UTC"),
                                    ("codex", 1, "9:00", "UTC"), ("codex", 1, "24:00", "UTC"),
                                    ("codex", 1, "09:00", "Moon/Base"), ("codex", 1, "09:00", "../../etc/passwd"),
                                    ("codex", 1, "09:00", "Europe"), ("codex", 1, "09:00", "")])
def test_other_values_are_refused(tmp_path, values):
    with pytest.raises(ValueError):
        choose_reset(tmp_path, *values)
    assert not (tmp_path / "weeks.json").exists()


def test_the_other_subscription_keeps_its_time(tmp_path):
    choose_reset(tmp_path, "codex", 1, "09:00", "UTC")
    choose_reset(tmp_path, "claude", 5, "18:00", "UTC")
    choose_reset(tmp_path, "codex", 1, "", "UTC")
    assert json.loads((tmp_path / "weeks.json").read_text()) == {"claude": {"day": 5, "at": "18:00", "zone": "UTC"}}
