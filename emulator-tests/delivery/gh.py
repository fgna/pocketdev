#!/usr/bin/env python3
"""Offline, fail-closed GitHub CLI double for the emulator delivery fixture."""
import json
import pathlib
import subprocess
import sys
import tempfile

HOME = pathlib.Path(__file__).resolve().parent.parent
REPOS = {"example/android-delivery": "android-delivery", "example/web-delivery": "web-delivery"}
args = sys.argv[1:]


def value(flag):
    return args[args.index(flag) + 1]


def git(*args):
    return subprocess.check_output(["git", *map(str, args)], text=True, stderr=subprocess.PIPE).strip()


def output(data):
    print(json.dumps(data, separators=(",", ":")))


def repo():
    if "--repo" in args:
        return value("--repo")
    if args[:2] == ["repo", "view"]:
        return args[2]
    for arg in args:
        for name in REPOS:
            if arg.startswith("repos/" + name + "/") or ("repo:" + name) in arg:
                return name
    raise ValueError("not a synthetic delivery repository")


def main():
    name = repo()
    folder = HOME / REPOS[name]
    origin = HOME / (REPOS[name] + ".git")
    statefile = folder.parent / (folder.name + ".pr.json")
    state = json.loads(statefile.read_text())
    branch = state["branch"]
    head = git("-C", origin, "rev-parse", "refs/heads/" + branch)
    number = state["number"]
    verb = args[:2]
    with (HOME / (folder.name + ".gh.log")).open("a") as log:
        log.write(json.dumps(args) + "\n")

    def save():
        statefile.write_text(json.dumps(state))

    def pull():
        return dict(number=number, state=state["state"], isDraft=False, headRefOid=head,
                    baseRefName="main", mergeStateStatus="CLEAN", reviewDecision="APPROVED",
                    statusCheckRollup=[], mergeCommit={"oid": state["commit"]} if state.get("commit") else None)

    if verb == ["pr", "list"]:
        output([dict(number=number, title=state["title"], headRefName=branch, headRefOid=head,
                     baseRefName="main", isDraft=False, isCrossRepository=False)] if state["state"] == "OPEN" else [])
    elif verb == ["pr", "view"]:
        if int(args[2]) != number:
            raise ValueError("unexpected pull number")
        output(pull())
    elif verb == ["repo", "view"]:
        output(dict(mergeCommitAllowed=True, squashMergeAllowed=False, rebaseMergeAllowed=False, viewerDefaultMergeMethod="MERGE"))
    elif verb == ["pr", "merge"]:
        if int(args[2]) != number or value("--match-head-commit") != head or state["state"] != "OPEN" or "--merge" not in args:
            raise ValueError("invalid merge request")
        # No network or real GitHub writes. Perform a real local Git merge and push.
        with tempfile.TemporaryDirectory(dir=HOME) as work:
            git("clone", "-q", origin, work)
            git("-C", work, "-c", "user.name=Delivery Test", "-c", "user.email=test@example.invalid",
                "-c", "commit.gpgsign=false", "merge", "--no-ff", "-m", f"Merge pull request #{number} from example/{branch}", head)
            git("-C", work, "push", "-q", "origin", "main")
            state.update(state="MERGED", commit=git("-C", work, "rev-parse", "HEAD"))
            save()
    elif "search/issues" in args:
        # Owner questions only come from the merged record, not from an open PR.
        output([dict(number=number, title=state["title"], body=state["body"], state="closed",
                     state_reason=None, author_association="OWNER", pr=True, merged="2026-01-01T00:00:00Z")]
               if state["state"] == "MERGED" and any("is:pull-request" in arg for arg in args) else [])
    elif "repos/" + name + f"/issues/{number}/comments?per_page=100" in args:
        print("\n".join(state.get("comments", [])))
    elif "repos/" + name + f"/issues/{number}/comments" in args:
        state.setdefault("comments", []).append(pathlib.Path(value("-F").removeprefix("body=@")).read_text())
        save()
    elif "repos/" + name + f"/issues/{number}" in args:
        if "-X" in args and value("-X") == "PATCH":
            state["body"] = pathlib.Path(value("-F").removeprefix("body=@")).read_text()
            save()
        else:
            print(state["body"])
    else:
        raise ValueError("unsupported gh call")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as error:
        print(f"synthetic gh: {error}", file=sys.stderr)
        sys.exit(1)
