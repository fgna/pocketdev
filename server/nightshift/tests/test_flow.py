import json

from conftest import APPROVE, reject, sh
from nightshift import cli, proc
from nightshift.github import GitHub
from nightshift.records import records


def test_issue_becomes_a_merge(world):
    world.gh.add(7, "Add a file", "Please add new.txt")
    row = world.run(claude=[{"shell": "echo hi > new.txt"}], codex=[APPROVE])
    assert row["outcome"] == "merged" and row["corrections"] == 0
    assert world.show("main:new.txt") == "hi"
    assert world.gh.labels(7) == ["nightshift-merged"]
    assert world.gh.prs[100]["body"].startswith("Closes #7")
    assert "nightshift/issue-7" not in sh("git branch", world.remote)
    write, review = world.calls
    assert "Please add new.txt" in write["prompt"] and "+hi" in review["prompt"]
    assert "read-only" in review["argv"]
    progress = [r for r in records(world.data) if r.get("step")]
    assert [r["step"] for r in progress] == ["writing", "waiting", "testing", "reviewing", "merging"]
    assert all(r["pull"] == 100 for r in progress[1:])
    assert progress[0]["branch"] == "nightshift/issue-7" and all(r["branch"] is None for r in progress[1:])


def test_children_get_no_github_login(world):
    world.gh.add(7)
    world.repo = 'test = "env > ../env-seen; true"\n'
    world.run(claude=[{"shell": "echo hi > new.txt"}], codex=[APPROVE])
    seen = next((world.data / "logs").glob("*/env-seen")).read_text()
    for text in (seen, json.dumps([c["env"] for c in world.calls])):
        assert "must-not-leak" not in text and "GH_CONFIG_DIR" in text
    argv = world.calls[0]["argv"]
    sandbox = json.loads(argv[argv.index("--settings") + 1])["sandbox"]
    assert sandbox["enabled"] and sandbox["failIfUnavailable"] and not sandbox["allowUnsandboxedCommands"]


def test_failing_tests_are_corrected_before_the_review(world):
    world.gh.add(7)
    row = world.run(claude=[{"shell": "echo bad > value; echo x > new"}, {"shell": "echo good > value"}],
                    codex=[APPROVE])
    assert row["outcome"] == "merged" and row["corrections"] == 1
    assert [c["name"] for c in world.calls] == ["claude", "claude", "codex"]
    assert "value is wrong" in world.calls[1]["prompt"]


def test_review_findings_are_corrected_and_the_new_commit_is_reviewed(world):
    world.gh.add(7)
    row = world.run(claude=[{"shell": "echo a > new"}, {"shell": "echo b > new"}],
                    codex=[reject("new:1: must be b"), APPROVE])
    assert row["outcome"] == "merged" and world.show("main:new") == "b"
    assert "must be b" in world.calls[2]["prompt"] and "+b" in world.calls[3]["prompt"]


def test_correction_limit_stops_with_one_reason_and_keeps_the_work(world):
    world.gh.add(7)
    row = world.run(claude=[{"shell": f"echo {i} > new"} for i in range(3)], codex=[reject("no")] * 3)
    assert (row["outcome"], row["code"], row["corrections"]) == ("stopped", "review", 2)
    assert world.gh.labels(7) == ["nightshift-stopped"] and not world.gh.merged
    assert [n for n, _ in world.gh.said] == [100]
    assert world.show("nightshift/issue-7:new") == "2"


FAILS = "echo 'echo {0} FAILED; exit 1' > ci; echo {1} > new"


def test_the_agent_works_until_the_tests_are_green(world):
    world.repo = 'test = "bash ci"\n'
    world.push("main", "echo true > ci")
    world.gh.add(7)
    steps = [{"shell": FAILS.format(f"test_{i}", i)} for i in range(4)]
    done = {"shell": "echo true > ci; echo done > new"}
    row = world.run(claude=[*steps, done, done | {"shell": "echo y > new"}, done | {"shell": "echo z > new"}],
                    codex=[reject("a"), reject("b"), APPROVE])
    # Four for the tests do not use up the two for the review.
    assert (row["outcome"], row["corrections"]) == ("merged", 6)


def test_corrections_for_tests_end(world):
    world.repo = 'test = "bash ci"\n'
    world.push("main", "echo true > ci")
    world.gh.add(7)
    row = world.run(claude=[{"shell": FAILS.format("same", i)} for i in range(9)])
    assert (row["outcome"], row["code"], row["corrections"]) == ("stopped", "tests", 2)
    world.gh.add(8)
    row = world.run(claude=[{"shell": FAILS.format(f"test_{i}", i)} for i in range(9)])
    assert (row["outcome"], row["code"], row["corrections"]) == ("stopped", "tests", 5) and not world.gh.merged


def test_no_correction_if_none_is_wanted(world):
    world.settings = "corrections = 0\nmerge_wait_minutes = 0\n"
    world.gh.add(7)
    assert world.run(claude=[{"shell": "echo bad > value"}])["corrections"] == 0 and not world.gh.merged


def test_stopped_issue_continues_its_own_pull_request(world):
    world.gh.add(7)
    world.run(claude=[{"shell": f"echo {i} > new"} for i in range(3)], codex=[reject("no")] * 3)
    world.gh.add_label("o/r", 7, "nightshift")
    row = world.run(codex=[APPROVE])
    assert row["outcome"] == "merged" and len(world.gh.prs) == 1


def test_broken_main_is_named_as_the_cause(world):
    world.push("main", "echo bad > value")
    world.gh.add(7)
    row = world.run(claude=[{"shell": f"echo {i} > new"} for i in range(3)])
    assert row["code"] == "tests" and "fail on main without this change too" in row["reason"]


def test_ready_pull_request_needs_no_writer(world):
    head = world.push("feature", "echo x > new")
    world.gh.add(3, pull="feature")
    assert world.run(codex=[APPROVE])["outcome"] == "merged"
    assert world.gh.merged == [(3, head)]
    assert sh("git rev-parse feature", world.remote) == head  # other people's branches are not deleted


def test_pull_request_conflict_is_resolved_by_the_writer(world):
    world.push("feature", "echo two > shared")
    world.push("main", "echo three > shared")
    world.gh.add(3, pull="feature")
    assert world.run(claude=[{"shell": "echo both > shared"}], codex=[APPROVE])["outcome"] == "merged"
    assert world.show("main:shared") == "both"


def test_remaining_conflict_markers_stop(world):
    world.push("feature", "echo two > shared")
    world.push("main", "echo three > shared")
    world.gh.add(3, pull="feature")
    assert world.run(claude=[{}])["code"] == "conflict"


def test_moved_main_is_merged_in_and_checked_again(world):
    world.gh.add(7)
    other = f"cd {world.work} && git pull -q origin main && echo m > moved && git add -A && " \
            "git commit -qm other && git push -q origin HEAD:main"
    row = world.run(claude=[{"shell": "echo x > new"}], codex=[{**APPROVE, "shell": other}, APPROVE])
    assert row["outcome"] == "merged" and row["corrections"] == 0
    assert world.show("main:moved") == "m" and world.show("main:new") == "x"


def test_foreign_push_during_the_run_is_never_merged_or_overwritten(world):
    world.push("feature", "echo x > new")
    world.gh.add(3, pull="feature")
    other = f"cd {world.work} && git checkout -q feature && echo y > new && git commit -qam y && " \
            "git push -q origin feature"
    row = world.run(codex=[{**APPROVE, "shell": other}])
    assert row["code"] == "github" and "Someone else pushed" in row["reason"]
    assert world.show("feature:new") == "y"


def test_protected_files_are_reviewed_but_left_to_the_owner(world):
    world.gh.add(7)
    row = world.run(claude=[{"shell": "mkdir -p .github/workflows; echo x > .github/workflows/a.yml"}],
                    codex=[APPROVE])
    assert row["code"] == "protected" and not world.gh.merged


def test_quota_ends_the_run_and_keeps_everything_queued(world):
    world.gh.add(7)
    world.gh.add(8)
    row = world.run(claude=[{"fail": "You've hit your usage limit"}])
    assert row["outcome"] == "unavailable" and world.code == 1 and len(world.calls) == 1
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"] and not world.gh.said


EXPIRED = {"error": True, "answer": "Failed to authenticate: OAuth session expired and could not be refreshed"}


def test_an_expired_login_keeps_the_item_queued_and_is_named(world):
    world.gh.add(7)
    row = world.run(claude=[EXPIRED])
    assert row["outcome"] == "unavailable" and row["reason"] == "Not available now: claude."
    assert any(r.get("reason", "").startswith("claude: Login missing or expired. Failed to") for r in records(world.data))
    assert world.code == 1 and len(world.calls) == 1
    assert world.gh.labels(7) == ["nightshift"] and not world.gh.said


def test_another_agent_continues_after_an_expired_login(world):
    world.settings += 'implementer = ["claude", "codex"]\nreviewer = ["codex", "openrouter"]\n[openrouter]\nmodel = "a/b"\nmax_usd = 1\n'
    world.gh.add(7)
    row = world.run(claude=[EXPIRED], codex=[{"shell": "echo x > new"}], opencode=[APPROVE])
    assert row["outcome"] == "merged" and row["implementer"] == "codex"


def test_one_stopped_item_does_not_block_the_next(world):
    world.gh.add(7)
    world.gh.add(8)
    world.run(claude=[{"answer": "Nothing to do"}, {"shell": "echo x > new"}], codex=[APPROVE])
    assert world.gh.labels(7) == ["nightshift-stopped"] and len(world.gh.merged) == 1


def test_untracked_leftovers_cannot_make_the_test_pass(world):
    world.push("main", "echo ignored > .gitignore")
    world.repo = 'test = "test ! -e ignored"\n'
    world.gh.add(7)
    assert world.run(claude=[{"shell": "echo x > new; echo x > ignored"}], codex=[APPROVE])["outcome"] == "merged"


def test_setup_runs_before_every_test(world):
    world.push("main", "echo dep > .gitignore")
    world.repo = 'setup = "echo 1 > dep"\ntest = "test -e dep"\n'
    world.gh.add(7)
    assert world.run(claude=[{"shell": "test -e dep; echo x > new"}], codex=[APPROVE])["outcome"] == "merged"


def test_credentials_are_not_pushed(world):
    world.gh.add(7)
    assert world.run(claude=[{"shell": "echo ghp_" + "a" * 36 + " > new"}])["code"] == "secret"
    assert "nightshift/issue-7" not in sh("git branch", world.remote)


def test_outsiders_and_forks_are_refused_without_an_agent_call(world):
    world.gh.add(7, login="stranger", association="NONE")
    assert world.run()["code"] == "scope"
    world.push("feature", "echo x > new")
    world.gh.add(3, pull="feature")
    world.gh.prs[3]["head"]["repo"]["full_name"] = "x/r"
    assert world.run()["code"] == "scope" and not world.calls


def test_configured_authors_replace_the_default(world):
    world.repo += 'authors = ["someone"]\n'
    world.gh.add(7, login="owner")
    assert world.run()["code"] == "scope"


def test_issue_with_a_pull_request_elsewhere_is_not_done_twice(world):
    world.push("feature", "echo x > new")
    world.gh.add(3, pull="feature", body="Fixes #7")
    world.gh.remove_label("o/r", 3, "nightshift")
    world.gh.add(7)
    assert "PR #3 already covers" in world.run()["reason"]


def test_reviewer_never_reviews_its_own_branch(world):
    world.push("codex/thing", "echo x > new")
    world.gh.add(3, pull="codex/thing")
    assert world.run(claude=[APPROVE])["outcome"] == "merged"
    assert "Read,Grep,Glob" in world.calls[0]["argv"]


def test_unclear_verdict_is_asked_once_more_and_never_an_approval(world):
    world.push("feature", "echo x > new")
    world.gh.add(3, pull="feature")
    row = world.run(codex=[{"answer": "Looks good!"}, {"answer": '{"verdict": "approve", "findings": ["bug"]}'}])
    assert row["code"] == "review" and not world.gh.merged


def test_github_objections_block_the_merge(world):
    world.push("feature", "echo x > new")
    world.gh.add(3, pull="feature")
    world.gh.merge_state = "blocked"
    assert "state: blocked" in world.run(codex=[APPROVE])["reason"]
    world.gh.merge_state = "clean"
    world.gh.add_label("o/r", 3, "nightshift")
    world.gh.extra_reviews = [{"state": "CHANGES_REQUESTED", "user": {"login": "owner"},
                               "author_association": "OWNER", "body": ""}]
    assert "requested changes" in world.run(codex=[APPROVE])["reason"]


def test_report_does_not_count_an_item_that_waits_for_capacity(world):
    world.gh.add(7)
    world.gh.add(8)
    world.run(claude=[{"shell": "echo x > new"}, {"fail": "usage limit"}], codex=[APPROVE])
    lines = []
    cli.report(world.data, echo=lines.append)
    assert lines[0] == "Not finished, so not counted: o/r#8"
    assert lines[1].startswith("1 of 1 items merged (100 %)")


def test_worktrees_are_removed(world):
    world.gh.add(7)
    world.run(claude=[{"answer": "no"}])
    assert not list((world.data / "logs").glob("*/tree"))


def test_same_item_twice_in_one_second_gets_separate_logs(world, monkeypatch):
    class Clock(cli.datetime):
        @classmethod
        def now(cls, tz=None):
            return cls(2027, 1, 1, tzinfo=tz)

    monkeypatch.setattr(cli, "datetime", Clock)
    world.gh.add(7)
    for _ in range(2):
        world.run(claude=[{"answer": "no"}])
        world.gh.add_label("o/r", 7, "nightshift")
    assert len(list((world.data / "logs").iterdir())) == 2


def test_claude_review_ignores_non_object_messages_and_parts():
    from nightshift.agents import Seen, read_claude

    seen = Seen(failed=True)
    read_claude([{"message": "working"},
                 {"message": {"content": [None, "text", 42]}},
                 {"type": "result", "message": "done", "result": "approved"}], seen)
    assert seen.text == "approved" and not seen.failed


def test_unexpected_error_stops_only_one_item(world, monkeypatch):
    deliver = cli.Item.deliver

    def fail_first(item, begun=None):
        if item.entry["number"] == 7:
            raise ValueError("private diagnostic")
        return deliver(item, begun)

    monkeypatch.setattr(cli.Item, "deliver", fail_first)
    world.gh.add(7)
    world.gh.add(8)
    row = world.run(claude=[{"shell": "echo hi > new.txt"}], codex=[APPROVE])
    assert world.gh.labels(7) == ["nightshift-stopped"]
    comments = [text for number, text in world.gh.said if number == 7]
    assert len(comments) == 1 and "ValueError" in comments[0] and "private diagnostic" not in comments[0]
    assert "ValueError: private diagnostic" in next((world.data / "logs").glob("*/error.log")).read_text()
    assert row["outcome"] == "merged" and world.gh.labels(8) == ["nightshift-merged"]


def test_what_fails_only_on_github_goes_back_to_the_agent(world):
    world.gh.add(7)
    main = sh("git rev-parse main", world.remote)
    # `old` is red on main too, so that only `new` is a reason for a correction.
    world.gh.red = lambda commit: {"old": "old log"} if commit == main else (
        {} if sh(f"git show {commit}:new", world.remote) == "fixed" else {"old": "old log", "new": "SlowTest > opens FAILED"})
    row = world.run(claude=[{"shell": "echo x > new"}, {"shell": "echo fixed > new"}], codex=[APPROVE] * 2)
    assert (row["outcome"], row["corrections"]) == ("merged", 1)
    prompt = next(c["prompt"] for c in world.calls if "SlowTest" in c["prompt"])
    assert "`new` fails on GitHub, but not on main" in prompt and "old log" not in prompt


def test_what_fails_on_github_without_the_change_is_no_correction(world):
    world.gh.add(7)
    world.gh.red = lambda commit: {"old": "old log"}
    row = world.run(claude=[{"shell": "echo x > new"}], codex=[APPROVE])
    assert (row["code"], row["corrections"]) == ("github", 0) and not world.gh.merged


def test_failed_checks_and_their_log_are_read(monkeypatch):
    runs = [{"name": "tests", "id": 5, "conclusion": "failure"}, {"name": "lint", "id": 6, "conclusion": None}]
    log = "\ufeff2026-12-29T05:00:00.1Z start\n2026-12-29T05:00:01.2Z a > b FAILED\n2026-12-29T05:00:02Z ##[error]Process completed with exit code 1.\n2026-12-29T05:00:03Z cleanup\n"
    monkeypatch.setattr(proc, "run", lambda argv, **_: proc.Result(0, log if argv[-1].endswith("jobs/5/logs") else json.dumps({"check_runs": runs})))
    assert GitHub().failed_checks("o/r", "abc") == {"tests": 5}
    assert GitHub().check_log("o/r", 5) == "start\na > b FAILED\n"
    monkeypatch.setattr(proc, "run", lambda argv, **_: proc.Result(1, "", "HTTP 403"))
    assert GitHub().failed_checks("o/r", "abc") == {}
