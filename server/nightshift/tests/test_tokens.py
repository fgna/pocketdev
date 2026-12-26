"""#14: corrections and second reviews that do not read everything again."""
import json

import pytest

from conftest import APPROVE, reject

from nightshift import cli
from nightshift.checks import condensed

HIDDEN = "Please add new.txt"


def resumed(call):
    argv = call["argv"]
    for word in ("--resume", "resume"):
        if word in argv:
            return argv[argv.index(word) + 1]


def writes(world, name="claude"):
    return [c for c in world.calls if c["name"] == name and "independent reviewer" not in c["prompt"]]


def test_a_correction_continues_the_session(world):
    world.gh.add(7, body=HIDDEN)
    row = world.run(claude=[{"shell": "echo bad > value; echo x > new", "session": "s-1"}, {"shell": "echo good > value", "session": "s-1"},
                            {"shell": "echo y > new"}], codex=[reject("new:1: must be y"), APPROVE])
    first, second, third = writes(world)
    assert row["outcome"] == "merged" and [resumed(c) for c in (first, second, third)] == [None, "s-1", "s-1"]
    assert HIDDEN in first["prompt"] and HIDDEN not in second["prompt"] + third["prompt"]
    assert "value is wrong" in second["prompt"] and "must be y" in third["prompt"]
    sandbox = json.loads(second["argv"][second["argv"].index("--settings") + 1])["sandbox"]
    assert sandbox["enabled"] and "acceptEdits" in second["argv"]


def test_codex_continues_its_session_in_the_same_sandbox(world):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7)
    row = world.run(codex=[{"shell": "echo x > new", "session": "0199-ab"}, {"shell": "echo y > new"}], claude=[reject("a"), APPROVE])
    argv = writes(world, "codex")[1]["argv"]
    assert row["outcome"] == "merged" and argv[-3:] == ["resume", "0199-ab", "-"] and "workspace-write" in argv[:-3]


def test_a_lost_session_starts_again_with_the_whole_task(world):
    world.gh.add(7, body=HIDDEN)
    row = world.run(claude=[{"shell": "echo x > new", "session": "s-1"}, {"fail": "No conversation found with session ID: s-1"},
                            {"shell": "echo y > new"}], codex=[reject("a"), APPROVE])
    _, lost, again = writes(world)
    assert row["outcome"] == "merged" and row["corrections"] == 1
    assert resumed(lost) == "s-1" and resumed(again) is None and HIDDEN in again["prompt"]


def test_a_stronger_model_starts_its_own_session(world):
    world.settings += '[claude]\nmodels = { instant = "small", high = "large" }\n'
    world.gh.add(7, body=HIDDEN)
    world.gh.add_label("o/r", 7, "effort: instant")
    world.run(claude=[{"shell": f"echo {i} > new", "session": f"s-{i}"} for i in range(3)], codex=[reject("a"), reject("b"), APPROVE])
    assert [resumed(c) for c in writes(world)] == [None, "s-0", None] and HIDDEN in writes(world)[2]["prompt"]


def test_a_second_review_starts_with_the_correction_but_sees_everything(world):
    world.gh.add(7)
    world.run(claude=[{"shell": "seq 100 > long; echo x > new"}, {"shell": "echo y > new"}], codex=[reject("new:1: must be y"), APPROVE])
    first, second = [c["prompt"] for c in world.calls if c["name"] == "codex"]
    assert "earlier review" not in first
    correction = second[second.index("<correction>"):second.index("</correction>")]
    assert "must be y" in second and "-x" in correction and "+y" in correction and "+99" not in correction
    assert "+99" in second[second.index("<diff>\n"):] and all(resumed(c) is None for c in world.calls if c["name"] == "codex")


def test_test_output_names_the_failures_first():
    noise = "\n".join(f"tests/a.py::test_{i} PASSED [ {i % 100}%]\n  ✓ works {i}\n> Task :app:step{i} UP-TO-DATE" for i in range(2000))
    detail = "\n".join(f"line {i} of the trace" for i in range(2000))
    text = condensed(f"FAILED tests/a.py::test_x - wrong\n{noise}\n{detail}\nthe end")
    assert text.startswith("Failed:\nFAILED tests/a.py::test_x - wrong\n") and text.endswith("the end")
    assert "PASSED" not in text and "✓" not in text and len(text) < 6100
    assert condensed("a\nok 1 fine\nFAIL b\n> Task :app:test FAILED") == "a\nFAIL b\n> Task :app:test FAILED"


def test_the_report_compares_weeks(tmp_path):
    rows = [("2026-12-15", 1, 8.0, "merged"), ("2026-12-16", 2, 6.0, "stopped"), ("2026-12-22", 0, 3.0, "merged")]
    with (tmp_path / "runs.jsonl").open("w") as file:
        for number, (day, corrections, used, outcome) in enumerate(rows):
            file.write(json.dumps({"at": f"{day}T10:00:00+00:00", "repo": "o/r", "number": number, "outcome": outcome, "model": "", "effort": "",
                                   "implementer": "claude", "corrections": corrections, "used": {"claude": used}}) + "\n")
    out = []
    cli.report(tmp_path, echo=out.append)
    assert "  2026 week 51: 1 of 2 merged, 1.5 corrections each, about 7.0 % of the implementer's week each" in out
    assert "  2026 week 52: 1 of 1 merged, 0.0 corrections each, about 3.0 % of the implementer's week each" in out


def test_tokens_are_counted_for_each_kind_of_work(world):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7)
    usage = {"input_tokens": 10, "cache_creation_input_tokens": 900, "cache_read_input_tokens": 70_000, "output_tokens": 90}
    row = world.run(codex=[{"shell": "echo x > new", "session": "0199-ab", "tokens": "4,000"},
                           {"shell": "echo y > new", "session": "0199-ab", "tokens": "5,500"},  # Codex counts the whole session
                           {"shell": "echo z > new", "session": "0199-ab", "tokens": "6,000"}],
                    claude=[{**reject("a"), "usage": usage}, {**reject("b"), "usage": usage}, {**APPROVE, "usage": usage}])
    assert row["tokens"] == {"implementation": 4000, "corrections": 2000, "reviews": 3000}
    world.gh.add(8)
    assert world.run(codex=[{"shell": "echo x > other"}], claude=[APPROVE])["tokens"] == {"implementation": None, "reviews": None}
    out = []
    cli.report(world.data, echo=out.append)
    assert "  about 9,000 tokens for each of 1 items: 44 % implementation, 22 % corrections, 33 % reviews" in out


@pytest.mark.parametrize("first, expected", [
    ({"session": "0199-ab"}, None),
    ({"session": "0199-ab", "tokens": "0"}, 5500),
    ({"tokens": "4,000"}, 5500),
])
def test_codex_correction_needs_a_baseline_only_on_resume(world, first, expected):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7)
    row = world.run(codex=[{"shell": "echo x > new", **first}, {"shell": "echo y > new", "tokens": "5,500"}],
                    claude=[reject("a"), APPROVE])
    assert row["outcome"] == "merged"
    assert ("resume" in writes(world, "codex")[1]["argv"]) == ("session" in first)
    assert row["tokens"]["corrections"] == expected
