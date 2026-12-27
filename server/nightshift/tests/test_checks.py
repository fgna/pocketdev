"""Rules for tests in the repository: what blocks a merge, and what is only noted."""
import json

import pytest
from conftest import APPROVE
from nightshift import cli
from nightshift.board import Board
from nightshift.checks import failures

UNIT = {"id": "unit", "command": "grep -qx good value || { echo value is wrong; exit 1; }"}


@pytest.fixture
def ruled(world):
    """A repository whose browser check runs for changes in web/."""
    def rules(browser, **more):
        text = json.dumps({"version": 1, "lowRisk": ["*.md"], **more,
                           "checks": [UNIT, {"id": "browser", "command": browser, "paths": ["web/**"]}]})
        world.push("main", f"mkdir -p .pocketdev web scripts; echo ok > web/page; echo '{text}' > .pocketdev/checks.json; "
                           "echo 'grep -q ok web/page' > scripts/ui.sh")
        world.gh.add(7)
        return world
    return rules


def commands(world):
    return [log.read_text().splitlines()[0][2:] for log in sorted((world.data / "logs").glob("*/*-test.log"))]


def test_only_fitting_checks_run(ruled):
    world = ruled("bash scripts/ui.sh")
    row = world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["notes"] == [] and commands(world) == [UNIT["command"]]
    assert "`bash scripts/ui.sh` (if web/** changed)" in world.calls[0]["prompt"]
    assert "ui.sh" not in world.calls[1]["prompt"]


def test_low_risk_changes_need_no_test(ruled):
    world = ruled("false")
    assert world.run(claude=[{"shell": "echo x > a.md"}], codex=[APPROVE])["outcome"] == "merged"
    assert commands(world) == [] and "only low-risk files" in world.gh.said[-1][1]


def test_a_fault_of_the_change_is_corrected(ruled):
    world = ruled("bash scripts/ui.sh")
    row = world.run(claude=[{"shell": "echo bad > web/page"}, {"shell": "echo ok, fixed > web/page"}], codex=[APPROVE])
    assert (row["outcome"], row["corrections"], row["notes"]) == ("merged", 1, [])
    assert "`bash scripts/ui.sh` ended with exit code 1" in world.calls[1]["prompt"]


def test_nothing_else_is_tested_after_a_failure(ruled):
    world = ruled("bash scripts/ui.sh")
    row = world.run(claude=[{"shell": "echo bad > value; echo ok, new > web/page"}, {"shell": "echo good > value"}], codex=[APPROVE])
    unit, browser = UNIT["command"], "bash scripts/ui.sh"
    assert row["outcome"] == "merged" and row["corrections"] == 1
    # Twice with the change and once without it, then everything on the exact commit that is merged.
    assert commands(world) == [unit, unit, unit, unit, browser]


def test_the_rest_is_tested_after_a_flaky_or_known_failure(ruled, tmp_path):
    world = ruled("bash scripts/ui.sh")
    flaky = f"test -e {tmp_path}/second || {{ touch {tmp_path}/second; false; }}"
    checks = [{"id": "flaky", "command": flaky}, {"id": "old", "command": "false"}, UNIT]
    world.push("main", f"echo '{json.dumps({'version': 1, 'checks': checks})}' > .pocketdev/checks.json")
    row = world.run(claude=[{"shell": f"echo bad {i} > value; echo {i} > new"} for i in range(3)])
    assert row["code"] == "tests" and not world.gh.merged and "value is wrong" in world.calls[1]["prompt"]


def test_a_fault_of_the_change_is_never_merged(ruled):
    world = ruled("bash scripts/ui.sh")
    row = world.run(claude=[{"shell": f"echo bad {i} > web/page"} for i in range(3)])
    assert (row["outcome"], row["code"]) == ("stopped", "tests") and not world.gh.merged
    assert "without this change" not in row["reason"]


@pytest.mark.parametrize("browser", ["false", "no-such-browser"])
def test_what_fails_on_main_too_is_only_noted(ruled, browser):
    world = ruled(browser)
    seen = world.tmp / "seen"
    row = world.run(claude=[{"shell": "echo ok, new > web/page"}], codex=[{"shell": f"cat web/page > {seen}", **APPROVE}])
    assert row["outcome"] == "merged" and row["corrections"] == 0
    assert seen.read_text() == "ok, new\n"  # the review sees the change, although main was tested last
    assert row["notes"] == ["\u26a0 browser: fails on main without this change too, or cannot run on this machine."]
    world.gh.items[7].update(state="closed", state_reason="completed", closed_at="2026-12-02T00:00:00Z")
    assert Board(world.cfg, world.gh, world.data).state()["cards"][0]["note"] == row["notes"][0]
    assert "browser: fails on main" in world.gh.said[-1][1] and f"`{browser}`" not in world.gh.said[-1][1]
    assert "browser: fails on main" in world.calls[1]["prompt"]
    lines = []
    cli.report(world.data, echo=lines.append)
    assert "o/r#7: merged. \u26a0 browser: fails on main" in lines[-1]


SUITE = "bash web/suite"  # prints one line per test, like Gradle


def suite(*red):
    lines = "".join(f"echo {name} FAILED\\n" for name in red)
    return f"printf '{lines}echo BUILD FAILED in ${{RANDOM}}s\\nexit 1\\n' > web/suite"


def test_only_new_failures_of_a_red_check_go_back(ruled):
    world = ruled(SUITE)
    world.push("main", suite("Old.one"))
    row = world.run(claude=[{"shell": suite("Old.one", "New.two")}, {"shell": suite("Old.one") + "; echo 2 > web/x"}],
                    codex=[APPROVE])
    assert (row["outcome"], row["corrections"]) == ("merged", 1)
    problem = world.calls[1]["prompt"].split("</problem>")[0]
    assert "only with this change:\nNew.two FAILED\nLeave" in problem
    assert row["notes"] == ["\u26a0 browser: fails on main without this change too. This change adds no failure."]


def test_a_new_failure_of_a_red_check_is_never_merged(ruled):
    world = ruled(SUITE)
    world.push("main", suite("Old.one"))
    row = world.run(claude=[{"shell": suite("Old.one", "New.two") + f"; echo {n} > web/x"} for n in "abc"])
    assert (row["outcome"], row["code"]) == ("stopped", "tests") and "without this change" not in row["reason"]


@pytest.mark.parametrize("line, name", [
    ("WorkspaceTest > opens FAILED", "WorkspaceTest > opens FAILED"),
    ("BUILD FAILED in 3m 53s", "BUILD FAILED in"),
    ("BUILD FAILED in 5m", "BUILD FAILED in"),
    ("BUILD FAILED in 1h 2m 3s", "BUILD FAILED in"),
    ("BUILD FAILED in 900ms", "BUILD FAILED in"),
    ("FAILED tests/test_a.py::test_b - assert 1 == 2", "FAILED tests/test_a.py::test_b"),
    ("tests/test_a.py::test_b FAILED   [ 50%]", "tests/test_a.py::test_b FAILED"),
    ("  \x1b[31m✘\x1b[0m  3 [chromium] › a.spec.ts:3:1 › opens (1.2s)", "✘ [chromium] › a.spec.ts › opens"),
    ("not ok 12 - parses", "not ok - parses"), ("--- FAIL: TestX (0.00s)", "--- FAIL: TestX"),
    ("ERROR: test_x (mod.T)", "ERROR: test_x (mod.T)")])
def test_names_of_failures(line, name):
    assert failures(f"fine\n{line}\n403 tests completed, 1 failed") == {name}


def test_an_agent_without_commands_is_named(ruled):
    world = ruled("true")
    refused = "apply-seccomp: write /proc/self/setgroups: Permission denied"
    row = world.run(claude=[{"shell": "echo x > new", "commands": [refused, refused]}], codex=[APPROVE])
    assert row["notes"] == ["\u26a0 claude could not run any command, so it tested nothing itself."]
    world.gh.add(8)
    row = world.run(claude=[{"shell": "echo y > new", "commands": [refused, "ok"]}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["notes"] == []


@pytest.mark.parametrize("works", [True, False])
def test_the_sandbox_is_tried_before_a_run(ruled, works):
    world = ruled("true")
    program = world.tmp / "bin" / "bwrap"
    program.write_text("#!/bin/sh\n" + ("" if works else "echo setgroups: Permission denied >&2; exit 1\n"))
    program.chmod(0o755)
    assert world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])["outcome"] == "merged"  # it never blocks
    warned = "Claude cannot run commands in its sandbox here: setgroups: Permission denied"
    assert any(warned in line for line in world.out) != works
    assert (warned in Board(world.cfg, world.gh, world.data).state()["errors"]) != works


def test_a_known_fault_does_not_hide_a_new_one(ruled):
    world = ruled("false")
    row = world.run(claude=[{"shell": f"echo bad {i} > value; echo {i} > web/page"} for i in range(3)])
    assert row["code"] == "tests" and not world.gh.merged
    assert "value is wrong" in world.calls[1]["prompt"] and "`false`" not in world.calls[1]["prompt"].split("</problem>")[0]


def test_nothing_is_merged_if_no_check_can_pass(ruled):
    world = ruled("true")
    world.push("main", "echo bad > value")
    row = world.run(claude=[{"shell": f"echo {i} > new"} for i in range(3)])
    assert row["code"] == "tests" and "fail on main without this change too" in row["reason"]


def test_a_flaky_check_is_only_noted(ruled, tmp_path):
    world = ruled(f"test -e {tmp_path}/second || {{ touch {tmp_path}/second; false; }}")
    row = world.run(claude=[{"shell": "echo ok, new > web/page"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["notes"] == ["browser: failed once and passed when repeated."]


def test_a_change_cannot_loosen_its_own_tests(ruled):
    world = ruled("bash scripts/ui.sh")
    loosen = "echo bad {} > web/page; echo true > scripts/ui.sh; echo {{}} > .pocketdev/checks.json"
    assert world.run(claude=[{"shell": loosen.format(i)} for i in range(3)])["code"] == "tests"


def test_changed_test_scripts_are_merged_with_a_note(ruled):
    world = ruled("bash scripts/ui.sh")
    row = world.run(claude=[{"shell": "echo 'exit 1' > scripts/ui.sh"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and world.show("main:scripts/ui.sh") == "exit 1"
    assert row["notes"] == ["This changes how the repository is tested (scripts/ui.sh). "
                            "It was tested with the version from main."]


def test_a_missing_test_is_a_hint(ruled):
    world = ruled("true")
    hint = {"answer": '{"verdict": "approve", "findings": [], "notes": ["no test for x"]}'}
    row = world.run(claude=[{"shell": "echo x > new"}], codex=[hint])
    assert row["outcome"] == "merged" and row["notes"] == ["codex notes: no test for x"]


def test_unreadable_rules_fall_back_to_the_configured_test(world):
    world.push("main", "mkdir .pocketdev; echo '{\"version\": 2}' > .pocketdev/checks.json")
    world.gh.add(7)
    row = world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and "cannot be read" in row["notes"][0]


def test_setup_of_the_rules_prepares_agent_and_tests(ruled):
    world = ruled("test -e dep", setup="echo 1 > dep")
    world.push("main", "echo dep > .gitignore")
    row = world.run(claude=[{"shell": "test -e dep; echo ok, new > web/page"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["notes"] == []


def test_try_tests_runs_every_check_on_main(ruled):
    world = ruled("false")
    from nightshift import config
    cfg = config.parse(world.settings + '[repos."o/r"]\n' + world.repo)
    assert cli.try_tests(cfg, world.gh, world.data, echo=world.out.append) == 1
    assert len(commands(world)) == 2 and "`false` ended with exit code 1" in world.out[-1]


def test_setup_failure_on_retry_is_not_a_known_browser_failure(ruled, tmp_path):
    flag = tmp_path / "once"
    browser = f"touch {flag}; false"
    setup = f"if test -e {flag}; then rm {flag}; echo setup-broken; exit 1; fi"
    world = ruled(browser, setup=setup)
    row = world.run(claude=[{"shell": "echo new > web/page"}, {"answer": "No change"}], codex=[APPROVE])
    assert not world.gh.merged and row["code"] == "tests"
    assert "setup-broken" in world.calls[1]["prompt"]
    assert commands(world) == [UNIT["command"], browser]


@pytest.mark.parametrize("domains, old, is_open", [(["a.example"], False, True), (["a.example"], True, False), ([], False, False)])
def test_codex_reaches_only_the_named_hosts_and_only_while_it_writes(world, domains, old, is_open):
    if old:
        (world.state / "old-codex").touch()
    world.repo += f"agent_domains = {json.dumps(domains)}\n"
    world.settings += 'implementer = "codex"\n'
    world.gh.add(7)
    world.run(codex=[{"shell": "echo x > new"}], claude=[APPROVE])
    argv = world.calls[0]["argv"]
    assert world.calls[0]["name"] == "codex"
    assert ("sandbox_workspace_write.network_access=true" in argv) == is_open
    assert ('features.network_proxy={enabled = true, domains = {"a.example" = "allow"}}' in argv) == is_open


def test_a_codex_review_gets_no_network(world):
    world.repo += 'agent_domains = ["a.example"]\n'
    world.gh.add(7)
    assert world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])["outcome"] == "merged"
    assert "read-only" in world.calls[1]["argv"] and "network" not in " ".join(world.calls[1]["argv"])
