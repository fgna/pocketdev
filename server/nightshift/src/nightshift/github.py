"""The few GitHub calls Nightshift needs, through the host's authenticated `gh`."""
from __future__ import annotations

import json
import re
import time
from urllib.parse import quote

from nightshift import proc


class GitHubError(RuntimeError):
    pass


def has_label(item: dict, label: str) -> bool:
    return label in [entry["name"] for entry in item["labels"]]


class GitHub:
    def url(self, slug: str) -> str:
        return f"https://github.com/{slug}.git"

    def api(self, method: str, path: str, body: dict | None = None):
        argv = ["gh", "api", "-X", method, path]
        if body is not None:
            argv += ["--input", "-"]
        for attempt in range(3 if method == "GET" else 1):
            result = proc.run(argv, stdin=json.dumps(body) if body is not None else "", timeout=60)
            if result.ok:
                return json.loads(result.out) if result.out.strip() else None
            if "HTTP 4" in result.err:
                break
            time.sleep(2 * attempt)
        detail = result.err.strip().splitlines()[-1:] or ["timed out" if result.timed_out else "no output"]
        raise GitHubError(proc.redact(f"{method} {path}: {detail[0]}"))

    def pages(self, path: str) -> list[dict]:
        items, page = [], 1
        while True:
            batch = self.api("GET", f"{path}{'&' if '?' in path else '?'}per_page=100&page={page}")
            items += batch
            if len(batch) < 100:
                return items
            page += 1

    def queue(self, slug: str, label: str) -> list[dict]:
        """Labelled open items: what the owner moved up, then pull requests, because they are closest to done."""
        items = self.pages(f"repos/{slug}/issues?state=open&labels={quote(label)}")
        return sorted(items, key=lambda i: (not has_label(i, f"{label}-next"), not i.get("pull_request"), i["number"]))

    def read_order(self, slug: str) -> tuple[str, list]:
        refs = self.api("GET", f"repos/{slug}/git/matching-refs/nightshift/queue")
        ref = next((r for r in refs if r["ref"] == "refs/nightshift/queue"), None)
        if not ref:
            return "", []
        sha = ref["object"]["sha"]
        return sha, json.loads(self.api("GET", f"repos/{slug}/git/commits/{sha}")["message"])

    def write_order(self, slug: str, revision: str, order: list) -> str:
        # Sibling commits cannot fast-forward this ref: a concurrent writer gets an error, never lost work.
        tree = self.api("GET", f"repos/{slug}/commits/{revision or 'HEAD'}")["commit"]["tree"]["sha"]
        commit = self.api("POST", f"repos/{slug}/git/commits",
                          {"message": json.dumps(order), "tree": tree, "parents": [revision] if revision else []})
        path = f"repos/{slug}/git/refs"
        try:
            self.api("PATCH" if revision else "POST", path + ("/nightshift/queue" if revision else ""),
                     {"sha": commit["sha"], **({"force": False} if revision else {"ref": "refs/nightshift/queue"})})
        except GitHubError as exc:
            if "HTTP 409" in str(exc) or "HTTP 422" in str(exc):
                raise GitHubError("The queue changed on GitHub. Refresh the board and try again.") from exc
            raise
        return commit["sha"]

    def open_items(self, slug: str) -> list[dict]:
        return self.pages(f"repos/{slug}/issues?state=open&sort=updated")

    def closed_items(self, slug: str, label: str, every: bool = False) -> list[dict]:
        """The 30 most recent ones are enough for an overview, but not for what still has to be done."""
        path = f"repos/{slug}/issues?state=closed&sort=updated&labels={quote(label)}"
        return self.pages(path) if every else self.api("GET", f"{path}&per_page=30")

    def contents(self, slug: str, path: str = ""):
        return self.api("GET", f"repos/{slug}/contents/{quote(path)}".rstrip("/"))

    def repo(self, slug: str) -> dict:
        return self.api("GET", f"repos/{slug}")

    def issue(self, slug: str, number: int) -> dict:
        return self.api("GET", f"repos/{slug}/issues/{number}")

    def comments(self, slug: str, number: int) -> list[dict]:
        return self.pages(f"repos/{slug}/issues/{number}/comments")

    def pull(self, slug: str, number: int) -> dict:
        return self.api("GET", f"repos/{slug}/pulls/{number}")

    def failed_checks(self, slug: str, commit: str) -> dict[str, int]:
        try:
            runs = self.api("GET", f"repos/{slug}/commits/{commit}/check-runs?per_page=100")["check_runs"]
        except GitHubError:  # the login may not read them; the merge state still counts
            return {}
        return {run["name"]: run["id"] for run in runs if run["conclusion"] in ("failure", "timed_out")}

    def check_log(self, slug: str, check: int) -> str:
        """What GitHub Actions wrote until the failure, without the times. Other services give nothing."""
        log = proc.run(["gh", "api", f"repos/{slug}/actions/jobs/{check}/logs"], timeout=60).out
        return re.sub(r"(?m)^\ufeff?\S+Z ", "", log).partition("##[error]Process completed")[0]

    def reviews(self, slug: str, number: int) -> list[dict]:
        return self.pages(f"repos/{slug}/pulls/{number}/reviews")

    def review_comments(self, slug: str, number: int) -> list[dict]:
        return self.pages(f"repos/{slug}/pulls/{number}/comments")

    def pulls(self, slug: str) -> list[dict]:
        return self.pages(f"repos/{slug}/pulls?state=open")

    def create_pull(self, slug: str, title: str, body: str, branch: str, base: str) -> dict:
        return self.api("POST", f"repos/{slug}/pulls", {"title": title, "body": body, "head": branch, "base": base})

    def ready(self, slug: str, number: int) -> None:
        result = proc.run(["gh", "pr", "ready", str(number), "--repo", slug], timeout=60)
        if not result.ok:
            raise GitHubError(proc.redact(f"marking PR #{number} ready failed: {result.err.strip()[-200:]}"))

    def comment(self, slug: str, number: int, body: str) -> None:
        self.api("POST", f"repos/{slug}/issues/{number}/comments", {"body": body})

    def add_label(self, slug: str, number: int, label: str) -> None:
        self.api("POST", f"repos/{slug}/issues/{number}/labels", {"labels": [label]})

    def remove_label(self, slug: str, number: int, label: str) -> None:
        try:
            self.api("DELETE", f"repos/{slug}/issues/{number}/labels/{quote(label)}")
        except GitHubError as exc:
            if "HTTP 404" not in str(exc):
                raise

    def merge(self, slug: str, number: int, head: str, title: str) -> None:
        """GitHub refuses the merge if the branch no longer points at the tested commit."""
        self.api("PUT", f"repos/{slug}/pulls/{number}/merge",
                 {"sha": head, "merge_method": "squash", "commit_title": title})

    def delete_branch(self, slug: str, branch: str) -> None:
        try:
            self.api("DELETE", f"repos/{slug}/git/refs/heads/{quote(branch)}")
        except GitHubError as exc:
            if "Reference does not exist" not in str(exc):  # GitHub can delete merged branches itself
                raise
