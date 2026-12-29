"""A real Git remote, an in-memory GitHub and scripted `claude` and `codex` programs."""
import json
import os
import subprocess
import sys
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import pytest

from nightshift import cli, config
from nightshift.github import GitHub, GitHubError

AGENT = '''#!{python}
import fcntl, json, os, pathlib, subprocess, sys
name = pathlib.Path(sys.argv[0]).name
state = pathlib.Path({state!r})
if sys.argv[1:] == ["app-server"]:
    limits = state / "codex-limits.json"
    for line in sys.stdin:
        if json.loads(line).get("id") == 2:
            print(json.dumps({{"id": 2, "result": {{"rateLimits": json.loads(limits.read_text())}}}} if limits.exists()
                             else {{"id": 2, "error": {{}}}}), flush=True)
        if json.loads(line).get("id") == 3:
            models = state / "codex-models.json"
            print(json.dumps({{"id": 3, "result": {{"data": json.loads(models.read_text())}}}} if models.exists()
                             else {{"id": 3, "error": {{}}}}), flush=True)
    sys.exit()
if sys.argv[1:] == ["features", "list"]:
    print("" if (state / "old-codex").exists() else "network_proxy  experimental  false")
    sys.exit()
prompt = sys.stdin.read()
guard = open(state / "guard", "w")
fcntl.flock(guard, fcntl.LOCK_EX)  # two agents may work at the same time
calls = json.loads((state / "calls.json").read_text())
calls.append({{"name": name, "argv": sys.argv[1:], "prompt": prompt, "env": dict(os.environ)}})
(state / "calls.json").write_text(json.dumps(calls))
script = json.loads((state / (name + ".json")).read_text())
step = script.pop(0)
(state / (name + ".json")).write_text(json.dumps(script))
guard.close()
if "shell" in step:
    subprocess.run(["bash", "-c", step["shell"]], check=True)
if "fail" in step:
    sys.stderr.write(step["fail"])
    sys.exit(step.get("exit", 1))
answer = step.get("answer", "Done.")
session = step.get("session", "")
if name == "claude":
    if "limits" in step:
        print(json.dumps({{"type": "rate_limit_event", "rate_limit_info": step["limits"]}}))
    failed = step.get("limits", {{}}).get("status") == "rejected" or step.get("error", False)
    for i, output in enumerate(step.get("commands", [])):
        print(json.dumps({{"message": {{"content": [{{"type": "tool_use", "id": str(i), "name": "Bash"}}]}}}}))
        print(json.dumps({{"message": {{"content": [{{"type": "tool_result", "tool_use_id": str(i), "content": output}}]}}}}))
    print(json.dumps({{"type": "result", "result": answer, "is_error": failed, **({{"session_id": session}} if session else {{}}),
                      **({{"usage": step["usage"]}} if "usage" in step else {{}})}}))
elif name == "opencode":
    print(json.dumps({{"type": "text", "part": {{"text": answer}}}}))
    print(json.dumps({{"type": "step_finish", "part": {{"cost": step.get("cost", 0)}}}}))
else:
    if session:
        sys.stderr.write("OpenAI Codex\\nsession id: " + session + "\\n--------\\n")
    if "tokens" in step:
        sys.stderr.write("tokens used\\n" + step["tokens"] + "\\n")
    pathlib.Path(sys.argv[sys.argv.index("--output-last-message") + 1]).write_text(answer)
'''
APPROVE = {"answer": 'Fine. {"verdict": "approve", "findings": []}'}


def reject(finding):
    return {"answer": json.dumps({"verdict": "request_changes", "findings": [finding]})}


def sh(command, cwd):
    return subprocess.run(["bash", "-c", command], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()


class FakeGitHub(GitHub):
    def __init__(self, remote):
        self.remote, self.items, self.prs, self.said, self.extra_reviews = remote, {}, {}, [], []
        self.merge_state, self.merged, self.changes = "clean", [], 0
        self.red = lambda commit: {}  # the failed checks of a commit, with their logs

    def add(self, number, title="Task", body="", pull=None, login="owner", association="OWNER"):
        self.items[number] = {"number": number, "title": title, "body": body, "state": "open", "updated_at": f"2026-12-01T00:00:{number:02d}Z",
                              "closed_at": None, "html_url": f"https://github.com/o/r/issues/{number}",
                              "labels": [{"name": "nightshift"}], "user": {"login": login},
                              "author_association": association, **({"pull_request": {"url": "x"}} if pull else {})}
        if pull:
            self.prs[number] = {"number": number, "body": body, "state": "open", "draft": False,
                                "base": {"ref": "main"}, "user": {"login": login}, "author_association": association,
                                "head": {"ref": pull, "repo": {"full_name": "o/r"}}}

    def api(self, method, path, body=None):
        """Git data endpoints use the real bare remote, including atomic fast-forward checks."""
        if method == "GET" and path.partition("?")[0].endswith("/labels"):
            page = int(parse_qs(urlsplit(path).query).get("page", ["1"])[0])
            labels = self.items[int(path.split("/")[-2])]["labels"]
            return labels[(page - 1) * 100:page * 100]
        kind, _, tail = path.split("/", 3)[3].removeprefix("git/").partition("/")
        def git(*args, stdin=None):
            result = subprocess.run(["git", *args], cwd=self.remote, input=stdin, text=True, capture_output=True)
            if result.returncode:
                raise GitHubError("HTTP 422: " + result.stderr)
            return result.stdout.strip()
        if method == "GET" and kind == "matching-refs":
            return [{"ref": ref, "object": {"sha": git("rev-parse", ref)}}
                    for ref in git("for-each-ref", "--format=%(refname)", "refs/" + tail).splitlines()]
        if kind == "trees":
            return {"sha": git("rev-parse", tail)}  # as on GitHub: of a ref this is the commit, not its tree
        if kind == "commits":
            if method == "GET" and "/git/" not in path:
                return {"commit": {"tree": {"sha": git("rev-parse", tail + "^{tree}")}}}
            if method == "GET":
                return {"message": git("show", "-s", "--format=%B", tail), "tree": {"sha": git("rev-parse", tail + "^{tree}")}}
            return {"sha": git("commit-tree", body["tree"], *[a for p in body["parents"] for a in ("-p", p)],
                               stdin=body["message"])}
        if kind == "refs":
            ref = "refs/" + tail if method == "PATCH" else body["ref"]
            old = git("rev-parse", ref) if method == "PATCH" else "0" * 40
            if method == "PATCH":
                assert body["force"] is False
                git("merge-base", "--is-ancestor", old, body["sha"])
            git("update-ref", ref, body["sha"], old)
            return {}
        raise AssertionError((method, path, body))

    def url(self, slug): return str(self.remote)
    def repo(self, slug): return {"default_branch": "main", "permissions": {"push": True}}
    def issue(self, slug, n): return self.items[n]
    def comments(self, slug, n):
        return [{"body": body, "user": {"login": "owner"}, "author_association": "OWNER"} for m, body in self.said if m == n]

    def review_comments(self, slug, n): return []
    def reviews(self, slug, n): return self.extra_reviews
    def failed_checks(self, slug, commit): return self.red(commit)
    def check_log(self, slug, check): return check
    def pulls(self, slug): return [p for p in self.prs.values() if p["state"] == "open"]
    def ready(self, slug, n): self.prs[n]["draft"] = False
    def comment(self, slug, n, body): self.said.append((n, body))
    def delete_branch(self, slug, branch): sh(f"git branch -D {branch}", self.remote)
    def labels(self, n): return [label["name"] for label in self.items[n]["labels"]]
    def touch(self, n):
        self.changes += 1
        self.items[n]["updated_at"] = f"2026-12-02T00:00:00.{self.changes:06d}Z"

    def add_label(self, slug, n, label):
        self.items[n]["labels"] = self.items[n]["labels"] + [{"name": label}]
        self.touch(n)

    def open_items(self, slug): return [i for i in self.items.values() if i["state"] == "open"]

    def closed_items(self, slug, label, every=False):
        found = [i for n, i in self.items.items() if i["state"] == "closed" and label in self.labels(n)]
        return found if every else found[-30:]

    def queue(self, slug, label):
        found = [i for i in self.open_items(slug) if label in self.labels(i["number"])]
        return sorted(found, key=lambda i: (f"{label}-next" not in self.labels(i["number"]), "pull_request" not in i, i["number"]))

    def remove_label(self, slug, n, label):
        self.items[n]["labels"] = [x for x in self.items[n]["labels"] if x["name"] != label]
        self.touch(n)

    def pull(self, slug, n):
        pr = self.prs[n]
        pr["head"]["sha"] = sh(f"git rev-parse refs/heads/{pr['head']['ref']}", self.remote)
        return {**pr, "mergeable_state": "unstable" if self.red(pr["head"]["sha"]) else self.merge_state}

    def create_pull(self, slug, title, body, branch, base):
        number = 100 + len(self.prs)
        self.prs[number] = {"number": number, "body": body, "state": "open", "draft": False, "base": {"ref": base},
                            "user": {"login": "owner"}, "author_association": "OWNER",
                            "head": {"ref": branch, "repo": {"full_name": slug}}}
        return self.prs[number]

    def merge(self, slug, n, head, title):
        assert self.pull(slug, n)["head"]["sha"] == head
        sh(f"git update-ref refs/heads/main {head}", self.remote)
        self.prs[n]["state"] = "closed"
        self.merged.append((n, head))


class World:
    def __init__(self, tmp, monkeypatch):
        self.tmp, self.state, self.data = tmp, tmp / "state", tmp / "data"
        self.state.mkdir()
        (self.state / "calls.json").write_text("[]")
        programs = tmp / "bin"
        programs.mkdir()
        for name in ("claude", "codex", "opencode"):
            (programs / name).write_text(AGENT.format(python=sys.executable, state=str(self.state)))
            (programs / name).chmod(0o755)
        monkeypatch.setenv("PATH", f"{programs}:{os.environ['PATH']}")
        monkeypatch.setenv("GH_TOKEN", "must-not-leak")
        for role in ("AUTHOR", "COMMITTER"):
            monkeypatch.setenv(f"GIT_{role}_NAME", "Test")
            monkeypatch.setenv(f"GIT_{role}_EMAIL", "test@example.invalid")
        self.remote, self.work = tmp / "remote.git", tmp / "work"
        sh(f"git init -q --bare -b main {self.remote} && git clone -q {self.remote} {self.work}", tmp)
        # The repository's test: the file `value` must say good.
        self.push("main", "echo good > value; echo one > shared")
        self.gh = FakeGitHub(self.remote)
        self.settings = 'corrections = 2\nmerge_wait_minutes = 0\n'
        self.repo = "test = \"grep -qx good value || { echo value is wrong; exit 1; }\"\n"
        self.out = []

    def push(self, branch, command):
        sh(f"git fetch -q; git checkout -q -B {branch} $(git rev-parse -q --verify origin/{branch} || "
           f"git rev-parse -q --verify origin/main || echo); {command}; git add -A; git commit -qm change; "
           f"git push -q origin {branch}", self.work) if branch != "main" or self.has_main() else sh(
            f"{command}; git add -A; git commit -qm first; git push -q origin HEAD:main", self.work)
        return sh("git rev-parse HEAD", self.work)

    def has_main(self):
        return bool(sh("git ls-remote --heads origin main", self.work))

    def run(self, claude=(), codex=(), opencode=()):
        (self.state / "claude.json").write_text(json.dumps(claude))
        (self.state / "codex.json").write_text(json.dumps(codex))
        (self.state / "opencode.json").write_text(json.dumps(opencode))
        cfg = self.cfg = config.parse(self.settings + '[repos."o/r"]\n' + self.repo)
        self.code = cli.run(cfg, self.gh, self.data, echo=self.out.append)
        return next((r for r in reversed(cli.records(self.data)) if r["outcome"] != "queued"), None)

    @property
    def calls(self):
        return json.loads((self.state / "calls.json").read_text())

    def show(self, spec):
        return sh(f"git show {spec}", self.remote)


@pytest.fixture(autouse=True)
def own_files(tmp_path_factory, monkeypatch):
    """Never the settings, models and results of a Nightshift that is installed on this machine."""
    own = tmp_path_factory.mktemp("own")
    monkeypatch.setenv("NIGHTSHIFT_CONFIG", str(own / "config.toml"))
    monkeypatch.setenv("NIGHTSHIFT_DATA", str(own / "data"))


@pytest.fixture
def world(tmp_path, monkeypatch):
    return World(tmp_path, monkeypatch)
