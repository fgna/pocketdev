import json

import pytest
from conftest import APPROVE
from test_quota import REPO, ROUTER, WRITE, names, quota

from nightshift import cli


MODEL = "unavailable-coder"
MESSAGE = f"The '{MODEL}' model is not supported when using Codex with a ChatGPT account."


def refusal(code):
    return "ERROR: " + json.dumps({"error": {"message": MESSAGE, "type": "invalid_request_error", "code": code}})


@pytest.mark.parametrize("error", [refusal("model_not_found"), refusal("model_not_in_accessible_catalog"),
                                 "ERROR: " + MESSAGE, 'ERROR: {"code": "model_not_found"}',
                                 'ERROR: {"code": "model_not_in_accessible_catalog"}',
                                 refusal("model_not_found") + "\nWarning: no last agent message"])
def test_codex_refused_model_keeps_the_queue_and_ends_the_run(world, error):
    world.settings += f'implementer = "codex"\nreviewer = "claude"\n[codex]\nmodel = "{MODEL}"\n'
    world.gh.add(7)
    world.gh.add(8)
    world.run(codex=[{"fail": error}])
    assert world.code == 1 and names(world) == ["codex"]
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"] and not world.gh.said
    reason = next(r["reason"] for r in cli.records(world.data) if r["outcome"] == "unavailable")
    assert "codex" in reason and MODEL in reason and "More → Nightshift" in reason


def test_another_writer_can_take_over_after_a_model_refusal(world):
    world.settings += ('implementer = ["codex", "claude"]\nreviewer = "openrouter"\n' + ROUTER
                       + f'[codex]\nmodel = "{MODEL}"\n')
    world.gh.add(7)
    row = world.run(codex=[{"fail": refusal("model_not_found")}], claude=[WRITE], opencode=[APPROVE])
    assert row["outcome"] == "merged" and names(world) == ["codex", "claude", "opencode"]


def test_refused_codex_is_not_used_for_later_items_in_the_run(world):
    world.settings += ('implementer = ["codex", "claude"]\nreviewer = "openrouter"\n' + ROUTER
                       + f'[codex]\nmodel = "{MODEL}"\n')
    world.gh.add(7)
    world.gh.add(8, body="Build on #7.")
    world.run(codex=[{"fail": refusal("model_not_found")}], claude=[WRITE, {"shell": "echo done > next"}],
              opencode=[APPROVE, APPROVE])
    assert world.code == 0 and len(world.gh.merged) == 2
    assert names(world) == ["codex", "claude", "opencode", "claude", "opencode"]


def test_refused_review_model_keeps_the_work_and_can_resume_next_run(world):
    world.settings += (f'implementer = "codex"\nreviewer = "codex"\n[codex]\nmodel = "writer"\n'
                       f'review_model = "{MODEL}"\n')
    world.gh.add(7)
    world.run(codex=[WRITE, {"fail": refusal("model_not_found")}])
    assert world.code == 1 and names(world) == ["codex", "codex"]
    assert world.gh.labels(7) == ["nightshift"] and not world.gh.said
    written = world.show("nightshift/issue-7:new")
    reason = next(r["reason"] for r in cli.records(world.data) if r["outcome"] == "unavailable")
    assert "codex" in reason and MODEL in reason and "More → Nightshift" in reason
    assert world.calls[1]["argv"][world.calls[1]["argv"].index("--model") + 1] == MODEL
    row = world.run(codex=[APPROVE])
    assert row["outcome"] == "merged" and len(world.calls) == 3 and world.show("main:new") == written


def test_another_reviewer_can_take_over_after_a_model_refusal(world):
    world.settings += ('implementer = "claude"\nreviewer = ["codex", "openrouter"]\n' + ROUTER
                       + f'[codex]\nmodel = "{MODEL}"\n')
    world.gh.add(7)
    row = world.run(claude=[WRITE], codex=[{"fail": refusal("model_not_found")}], opencode=[APPROVE])
    assert row["outcome"] == "merged" and names(world) == ["claude", "codex", "opencode"]


def test_model_refusal_is_not_retried_after_a_quota_reset(tmp_path):
    found = quota(tmp_path, codex=(100, 1))
    found.block("codex", None)
    assert found.blocked["codex"] == float("inf")


@pytest.mark.parametrize("failed", [False, True])
def test_repository_text_mentioning_a_model_error_is_not_a_refusal(world, failed):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7, body=refusal("model_not_found"))
    step = {"fail": "Repository example:\n" + refusal("model_not_found") + "\nERROR: unrelated failure"} if failed else {
        **WRITE, "answer": "Documented the error: " + refusal("model_not_found")}
    row = world.run(codex=[step], claude=[APPROVE])
    assert row["outcome"] == ("stopped" if failed else "merged")
    assert not any(r["outcome"] == "unavailable" for r in cli.records(world.data))
