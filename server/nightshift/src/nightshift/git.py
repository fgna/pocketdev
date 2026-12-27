"""Git work on a bare clone and one throwaway worktree per item.

Repository tests run agent-written code next to this clone. The coordinator therefore ignores
hooks and passes the remote URL and credential helper explicitly on every call.
"""
from __future__ import annotations

import threading
from pathlib import Path

from nightshift import proc

BASE = "refs/nightshift/base"
BRANCH = "refs/nightshift/branch"
SHARED = threading.Lock()  # two items may use the same clone


class GitError(RuntimeError):
    pass


class Git:
    def __init__(self, store: Path, url: str):
        self.store, self.url = store, url
        self.tree = store  # the worktree once checkout() ran

    def run(self, *args: str, check: bool = True, timeout: float = 600) -> proc.Result:
        safe = ["-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", "-c", "commit.gpgsign=false",
                "-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential"]
        result = proc.run(["git", *safe, *args], cwd=self.tree, timeout=timeout)
        if check and not result.ok:
            lines = (result.err or result.out).strip().splitlines() or ["no output"]
            raise GitError(proc.redact(f"git {args[0]} failed: {lines[-1]}"))
        return result

    def out(self, *args: str) -> str:
        return self.run(*args).out.strip()

    def fetch(self, base: str, branch: str = "") -> tuple[str, str]:
        """Return the remote commits of base and branch; the latter is empty if it does not exist."""
        with SHARED:
            return self._fetch(base, branch)

    def _fetch(self, base: str, branch: str) -> tuple[str, str]:
        self.store.mkdir(parents=True, exist_ok=True)
        if not (self.store / "HEAD").exists():
            self.run("init", "--bare", "--quiet", str(self.store))
        heads = dict(reversed(line.split("\t")) for line in self.out("ls-remote", "--heads", self.url).splitlines())
        if f"refs/heads/{base}" not in heads:
            raise GitError(f"branch {base} does not exist")
        specs = [f"+refs/heads/{base}:{BASE}"]
        found = bool(branch) and f"refs/heads/{branch}" in heads
        if found:
            specs.append(f"+refs/heads/{branch}:{BRANCH}")
        self.run("fetch", "--quiet", "--no-tags", self.url, *specs)
        return self.rev(BASE), self.rev(BRANCH) if found else ""

    def rev(self, ref: str) -> str:
        return self.out("rev-parse", "--verify", f"{ref}^{{commit}}")

    def read(self, commit: str, path: str) -> str:
        result = self.run("show", f"{commit}:{path}", check=False)
        return result.out if result.ok else ""

    def restore(self, commit: str, paths: list[str]) -> None:
        """Put these files into the worktree as they are in `commit`; new ones stay."""
        for path in paths:
            self.run("checkout", "--quiet", commit, "--", f":(literal){path}", check=False)

    def subject(self, commit: str) -> str:
        return self.out("log", "-1", "--format=%s", commit)

    def checkout(self, tree: Path, commit: str) -> None:
        with SHARED:
            self.run("worktree", "prune")
            self.run("worktree", "add", "--quiet", "--detach", str(tree), commit)
        self.tree = tree

    def remove(self) -> None:
        tree, self.tree = self.tree, self.store
        if tree != self.store:
            self.run("worktree", "remove", "--force", str(tree), check=False)

    def contains(self, head: str, commit: str) -> bool:
        return self.run("merge-base", "--is-ancestor", commit, head, check=False).code == 0

    def merge(self, commit: str) -> list[str]:
        """Merge into the worktree. Return conflicted paths; the merge then stays open."""
        result = self.run("merge", "--no-edit", "-m", "Merge base branch", commit, check=False)
        if result.ok:
            return []
        conflicts = self.paths("diff", "--name-only", "--diff-filter=U", "-z")
        if not conflicts:
            raise GitError("git merge failed: " + proc.redact((result.err or result.out).strip()[-300:]))
        return conflicts

    def commit(self, message: str) -> str:
        """Commit everything in the worktree, including an open merge, and return HEAD."""
        self.run("add", "--all")
        merging = self.run("rev-parse", "--verify", "--quiet", "MERGE_HEAD", check=False).ok
        if merging or self.out("status", "--porcelain"):
            self.run("commit", "--quiet", "-m", message)
        return self.rev("HEAD")

    def pristine(self, head: str) -> None:
        """Make the worktree exactly `head`: no local edits, leftovers or ignored files."""
        self.run("checkout", "--quiet", "--force", "--detach", head)
        self.run("reset", "--quiet", "--hard", head)
        self.run("clean", "-ffdxq")

    def paths(self, *args: str) -> list[str]:
        return [p for p in self.run(*args).out.split("\0") if p]

    def changed(self, base: str, head: str) -> list[str]:
        return self.paths("diff", "--name-only", "--no-renames", "-z", base, head)

    def diff(self, base: str, head: str) -> str:
        return self.run("diff", "--no-ext-diff", "--no-textconv", base, head).out

    def push(self, head: str, branch: str) -> None:
        """Fast-forward only: someone else's commits are never overwritten."""
        self.run("push", "--quiet", self.url, f"{head}:refs/heads/{branch}")
