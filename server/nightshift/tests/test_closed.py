"""An issue that is closed while Nightshift works on it."""
import pytest

from conftest import APPROVE, reject
from nightshift import cli
from nightshift.github import GitHubError


def closing(world, look):
    """Close issue 1 just before Nightshift looks for this time."""
    looks, issue = [], world.gh.issue

    def answer(slug, n):
        looks.append(n)
        if len(looks) == look:
            world.gh.items[n]["state"] = "closed"
        return issue(slug, n)

    world.gh.issue = answer


GOOD, BAD = {"shell": "echo good > value; echo 2 > x"}, {"shell": "echo bad > value"}


@pytest.mark.parametrize("look, claude, codex, calls", [
    (1, [BAD], [], ["claude"]),  # before a correction
    (1, [GOOD], [], ["claude"]),  # before the review
    (2, [GOOD], [reject("x is odd")], ["claude", "codex"]),  # before a correction for the review
    (2, [GOOD], [APPROVE], ["claude", "codex"]),  # before the merge
])
def test_a_closed_issue_ends_the_work(world, look, claude, codex, calls):
    world.gh.add(1)
    closing(world, look)
    row = world.run(claude=claude, codex=codex)
    assert (row["outcome"], row["reason"]) == ("withdrawn", "#1 was closed during the work.")
    assert [c["name"] for c in world.calls] == calls and not world.gh.merged
    assert world.gh.prs[100]["state"] == "open"
    assert len(world.gh.said) == 1 and world.gh.said[0][0] == 100 and "closed during the work" in world.gh.said[0][1]
    assert "nightshift-stopped" not in world.gh.labels(1)
    told = []
    cli.report(world.data, echo=told.append)
    assert told == ["No items recorded."]


def test_an_unreachable_github_does_not_end_the_work(world):
    world.gh.add(1)

    def fails(slug, n):
        raise GitHubError("no connection")

    world.gh.issue = fails
    row = world.run(claude=[GOOD], codex=[APPROVE])
    assert row["outcome"] == "merged"
