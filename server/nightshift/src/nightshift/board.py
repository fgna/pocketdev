"""The board: every open item of the configured repositories, and what the owner can do with it.

GitHub labels are the columns. Only the item being worked on and the reasons come from local records.
"""
from __future__ import annotations

import json
import re
import secrets
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from nightshift import control, queue as queue_mod
from nightshift.agents import sandbox_problem
from nightshift.config import SUBSCRIPTIONS
from nightshift.control import run_active
from nightshift.github import GitHubError, has_label
from nightshift.item import CLOSES, MARKER, WARNING, close_merged, left_for_owner, trusted
from nightshift.quota import WEEK, Quota, choice, choose, choose_models, choose_reset
from nightshift.records import record, records, results, share

PAGE = Path(__file__).with_name("board.html")
CACHE_SECONDS = 60
SPARE_SECONDS = 600  # between two looks for spare capacity
SPARE_PAUSE = 3600  # between two runs that start by themselves, so a lasting problem is not tried all the time
READY = ("manual", "protected")  # reasons to stop with a tested and approved commit

FOR_OWNER = re.compile(r"\s*(\[[^\]]*\b(acceptance|goal|outcome)\b[^\]]*\]|(p\d\s+)?(acceptance\b[^:]{0,40}|goal|outcome):)", re.I)
DEPENDS = re.compile(r"\b(?:depends on|blocked by)((?:(?:\s|,|and\b)*#\d+)+)", re.I)
CRITERIA = re.compile(r"^\s*[-*] \[[ x]\] \S|^[#*\s]*(acceptance criteria|definition of done|akzeptanzkriterien)\b", re.I | re.M)

def gap(item: dict, others: set[int]) -> str:
    """What an issue lacks before an agent should try it, or nothing. Advice only: the owner can queue it anyway."""
    if FOR_OWNER.match(item["title"]):
        return "for you, not for an agent"
    needed = {int(n) for found in DEPENDS.findall(item.get("body") or "") for n in re.findall(r"\d+", found)}
    if waits := sorted(needed & others - {item["number"]}):
        return "waits for " + " and ".join(f"#{n}" for n in waits)
    return "" if CRITERIA.search(item.get("body") or "") else "lacks acceptance criteria"

def cards(cfg, slug: str, opened: list[dict], closed: list[dict], last: dict, running: set[tuple]) -> list[dict]:
    """The cards of one repository. Nightshift's own PRs are part of their issue's card."""
    pulls = [i for i in opened if i.get("pull_request")]
    covered = {int(n): p["number"] for p in pulls if MARKER not in (p.get("body") or "")
               for n in CLOSES.findall(p.get("body") or "")}
    result = []
    for item in opened + closed:
        names, number = {label["name"] for label in item["labels"]}, item["number"]
        is_pull, is_open = bool(item.get("pull_request")), item["state"] == "open"
        row = last.get((slug, number), {})
        note = ""
        if not is_open:
            column = "merged"
            note = " ".join(n for n in row.get("notes", []) if n.startswith(WARNING))
        elif (slug, number) in running:
            column = "running"
        elif cfg.label in names:
            column = "queued"
        elif f"{cfg.label}-stopped" in names:
            column, note = "stopped", f"{row.get('reason') or ''}\n{row.get('why') or ''}".strip()
        elif is_pull and MARKER in (item.get("body") or ""):
            continue
        else:
            column = "open"
            if number in covered:
                note = f"PR #{covered[number]} already covers this."
            elif not trusted(item, cfg.repos[slug]):
                note = "Not an allowed author. Nightshift would refuse this."
        pull = number if is_pull else row.get("pull")
        result.append({
            "repo": slug, "number": number, "title": item["title"], "column": column, "note": note,
            "kind": "PR" if is_pull else "Issue", "url": item["html_url"],
            "pull_url": f"https://github.com/{slug}/pull/{pull}" if pull and not is_pull else "",
            "labels": sorted(n for n in names if not n.startswith(cfg.label)),
            "can_queue": column == "stopped" or (column == "open" and not note),
            "gap": gap(item, {i["number"] for i in opened}) if column == "open" and not is_pull else None,
            "ready": column == "stopped" and row.get("code") in READY and bool(pull),
            "question": column == "stopped" and row.get("code") == "question", "step": row.get("step", "") if column == "running" else "",
            "minutes": row.get("minutes") if column in ("stopped", "merged") else None,
            "model": (row.get("model") or row.get("implementer") or "") if column in ("stopped", "merged") else "",
            "used": share(row) if column in ("stopped", "merged") else None,
            "created": item.get("created_at"), "updated": item["closed_at"] if not is_open else item["updated_at"]})
    return result


class Board:
    def __init__(self, cfg, gh, data: Path):
        self.cfg, self.gh, self.data = cfg, gh, data
        self.quota = Quota(cfg, data)
        self.cache: dict[str, tuple[float, list, list]] = {}
        self.known: dict[tuple, dict] = {}  # items as this board has just changed them
        self.lock = threading.Lock()
        self.problem: str | None = None  # of the sandbox
        self.looked = float("-inf")

    def fetch(self, slug: str, fresh: bool) -> tuple[list, list]:
        with self.lock:
            cached = self.cache.get(slug)
        if cached and not fresh and time.monotonic() - cached[0] < CACHE_SECONDS:
            return self.settled(slug, *cached[1:])
        opened, closed = self.gh.open_items(slug), []
        for label in (f"{self.cfg.label}-merged", f"{self.cfg.label}-stopped", f"{self.cfg.label}-left"):  # stopped: merged by the owner
            for item in self.gh.closed_items(slug, label, every=label.endswith("-left")):
                pull = item.get("pull_request")
                done = pull.get("merged_at") if pull else item.get("state_reason") == "completed"
                if done and item["number"] not in [c["number"] for c in closed]:
                    closed.append(item)
        with self.lock:
            self.cache[slug] = (time.monotonic(), opened, closed)
        return self.settled(slug, opened, closed)

    def settled(self, slug: str, opened: list, closed: list) -> tuple[list, list]:
        """GitHub's lists lag behind a change. An item that this board has changed is newer until the list has caught up."""
        def newest(item: dict) -> dict:
            known = self.known.get((slug, item["number"]))
            return known if known and item["updated_at"] <= known["updated_at"] else item
        found = {i["number"]: i for i in [newest(i) for i in opened] + closed}.values()
        return [i for i in found if i["state"] == "open"], [i for i in found if i["state"] != "open"]

    def running(self, rows=None) -> tuple[bool, set]:
        rows = records(self.data) if rows is None else rows
        running, active = set(), run_active(self.data)
        if active:
            since = (self.data / "lock").read_text()
            current = {(r["repo"], r["number"]): r["outcome"] for r in rows if r["outcome"] != "queued" and r["at"] >= since}
            running = {key for key, outcome in current.items() if outcome == "started"}
        return active, running

    def pending(self, problem=lambda slug, exc: None) -> tuple[str, list, list]:
        return queue_mod.pending(self.cfg, self.gh, problem, lambda slug: [
            i for i in self.fetch(slug, False)[0] if has_label(i, self.cfg.label)])

    def ordered(self, running: set, problem=lambda slug, exc: None) -> tuple[str, str, list, list]:
        revision, order, items = self.pending(problem)
        waiting = [key for slug, item in items if (key := (slug, item["number"])) not in running]
        return revision, revision and queue_mod.token(revision, waiting), order, waiting

    def state(self, fresh: bool = False) -> dict:
        rows = records(self.data)
        last = {(r["repo"], r["number"]): r for r in rows if r["outcome"] in ("merged", "stopped", "error")}
        active, running = self.running(rows)
        current = {(r["repo"], r["number"]): r for r in rows if r["outcome"] == "started"}
        if fresh or self.problem is None:
            self.problem = sandbox_problem(self.cfg)
        errors, left = [self.problem] if self.problem else [], []

        def load(slug: str) -> list[dict]:
            try:
                opened, closed = self.fetch(slug, fresh or active)  # follow the backlog as well as the run
                for number in [i["number"] for i in closed if has_label(i, f"{self.cfg.label}-left")]:
                    row = last.get((slug, number), {})
                    left.append({"repo": slug, "number": number, "pull": row.get("pull") or number, "steps": row.get("steps", [])})
                return cards(self.cfg, slug, opened, closed, last | {key: current[key] for key in running}, running)
            except GitHubError as exc:
                errors.append(str(exc))
                return []

        with ThreadPoolExecutor(6) as pool:
            pool.submit(self.quota.refresh, 0 if fresh else 300)
            found = [card for batch in pool.map(load, self.cfg.repos) for card in batch]
        _, revision, _, waiting = self.ordered(running, lambda slug, exc: errors.append(str(exc)))
        positions = {key: i for i, key in enumerate(waiting)}
        for card in found:
            card["queue_position"] = positions.get((card["repo"], card["number"])) if card["column"] == "queued" else None
        found.sort(key=lambda c: c["updated"] or "", reverse=True)
        found.sort(key=lambda c: c["queue_position"] if c["queue_position"] is not None else -1)
        since = (datetime.now(timezone.utc) - timedelta(hours=24)).isoformat(timespec="seconds")
        recent = [r for r in last.values() if r["at"] >= since]
        failed = {(r["repo"], r["number"]) for r in recent if r["outcome"] == "error"}  # not again on the same day
        waiting = any(c["column"] == "queued" and (c["repo"], c["number"]) not in failed for c in found)
        with control.run_state(self.data) as state:
            active = run_active(self.data)
            run = {"active": active, "status": self.status(active, waiting), "id": state.get("id", ""),
                   "stop_after_pr": active and state.get("stop_after_pr", False)}
        return {"version": PAGE.parents[1].name, "cards": found, "errors": list(dict.fromkeys(errors)), "queue_revision": revision,
                "steps": sorted(left, key=lambda s: (s["repo"], s["number"])),
                "repos": list(self.cfg.repos), "manual": [slug for slug, repo in self.cfg.repos.items() if not repo.merge],
                "quota": self.quota.overview(),
                "roles": choice(self.cfg, self.data), "nightly": control.nightly(self.data),
                "spare": self.spare(waiting, active),
                "capacity": not active and not errors and not any(c["column"] == "queued" for c in found) and any(
                    not at and set(pair) <= {*SUBSCRIPTIONS, "local"} and set(pair) & set(SUBSCRIPTIONS) and
                    all(self.quota.fresh(p) and self.quota.windows(p) for p in pair if p in SUBSCRIPTIONS) for pair, at in self.quota.times(set()).items()),
                "models": {name: {"model": getattr(self.cfg, name).model,
                                  "review_model": getattr(self.cfg, name).review_model,
                                  "models": getattr(self.cfg, name).models,
                                  "choices": self.quota.snapshot(name).get("models", [])} for name in SUBSCRIPTIONS},
                "results": results(last.values()),
                "run": run,
                "day": {name: sum(r["outcome"] == name for r in recent) for name in ("merged", "stopped")}}

    def spare(self, waiting: bool, active: bool) -> dict:
        """Whether runs start by themselves with spare capacity, and when and why the next one does. The time is a number
        in place of {at}, because the phone may be in another time zone."""
        chosen, now = control.spare(self.data), time.time()
        found = {"on": chosen["on"], "ready": False, "note": "", "at": 0}
        if not chosen["on"] or active:
            return found
        quota = Quota(self.cfg, self.data, spare=True)
        times = quota.times(set())
        if not times or min(times.values()) == float("inf"):
            return {**found, "note": "Weekly limits are not known yet or no eligible reviewer is available."}
        pair = min(times, key=times.get)
        writer, name = pair[0], pair[0].capitalize()
        if chosen["after"] > max(now, times[pair]):
            note, found["at"] = "Pauses until {at}.", chosen["after"]
        elif times[pair] > now:
            action = "Starts" if waiting else "Queue work by"
            note, found["at"] = f"{action} {{at}} to use up the week of {name}, if nothing else is used until then.", times[pair]
        elif waiting:
            found["ready"] = True
            note = f"Starts within {SPARE_SECONDS // 60} minutes, because the week of {name} ends soon."
        else:
            if any(not quota.fresh(p) for p in pair if p in SUBSCRIPTIONS):
                return {**found, "note": "Refresh the agent limits to check spare capacity."}
            week = next(w for w in quota.windows(writer) if w["minutes"] == WEEK)
            found.update(prompt=writer, at=week["resets"])
            note = f"{name} has {100 - week['used']:.0f}% of its week left. Resets {{at}}."
        return {**found, "note": note}

    def start_spare(self) -> None:
        """Called often. Starts a run if it would use capacity that expires otherwise."""
        if not control.spare(self.data)["on"] or time.monotonic() - self.looked < SPARE_SECONDS:
            return
        self.looked = time.monotonic()
        try:
            if self.state()["spare"]["ready"]:
                control.set_spare(self.data, True, SPARE_PAUSE)
                control.start(self.data, "--spare")
        except Exception as exc:  # the clock must go on for the nightly run
            print(f"Run with spare capacity: {exc}", flush=True)

    def status(self, active: bool, waiting: bool) -> str:
        """What the run does, or why the last one ended although something is queued."""
        try:
            text = (self.data / "status").read_text()
        except OSError:
            return ""
        if active:
            return text
        if not waiting or not text or text.startswith(("Finished.", "Nothing is queued.")):
            return ""
        return text.removeprefix("Run ended: ") if text.startswith(("Run ended: ", "Time limit")) else f"Ended unexpectedly at: {text}"

    def queue(self, slug: str, number: int, wanted: bool, answer: str = "") -> None:
        if slug not in self.cfg.repos:
            raise ValueError("This repository is not configured.")
        item = self.gh.issue(slug, number)
        if item["state"] != "open":
            raise ValueError("This item is closed.")
        self.pending()  # what is queued already keeps its place
        with control.run_state(self.data):
            if not wanted and (slug, number) in self.running()[1]:
                raise ValueError("This item is running. Refresh the board and try again.")
            if wanted:
                if not trusted(item, self.cfg.repos[slug]):
                    raise ValueError("The author is not allowed for this repository.")
                if answer.strip():
                    self.gh.comment(slug, number, answer.strip())  # agents read it like any other comment
                self.gh.add_label(slug, number, self.cfg.label)
                self.gh.remove_label(slug, number, f"{self.cfg.label}-stopped")
            else:
                self.gh.remove_label(slug, number, f"{self.cfg.label}-next")
            self.changed(slug, number)
            if not wanted:
                self.gh.remove_label(slug, number, self.cfg.label)  # Commit last; preceding failures leave it queued.
                self.known[slug, number]["labels"] = [l for l in self.known[slug, number]["labels"] if l["name"] != self.cfg.label]

    def move(self, slug: str, number: int, direction: int, expected: str) -> None:
        revision, current, keys, waiting = self.ordered(self.running()[1])
        if not expected or expected != current:
            raise ValueError("The queue changed. Refresh the board and try again.")
        key = (slug, number)
        if direction not in (-1, 1) or key not in waiting:
            raise ValueError("Choose a queued item and move it up or down.")
        index = waiting.index(key)
        if not 0 <= index + direction < len(waiting):
            raise ValueError("This item is already at that end of the queue.")
        other = waiting[index + direction]
        a, b = keys.index(key), keys.index(other)
        keys[a], keys[b] = keys[b], keys[a]
        self.gh.write_order(next(iter(self.cfg.repos)), revision, keys)

    def dismiss(self, slug: str, number: int) -> None:
        if slug not in self.cfg.repos:
            raise ValueError("This repository is not configured.")
        item = self.gh.issue(slug, number)
        labels = {label["name"] for label in item["labels"]}
        if item["state"] != "open" and f"{self.cfg.label}-left" in labels:  # the owner has done the steps
            self.gh.remove_label(slug, number, f"{self.cfg.label}-left")
            return self.changed(slug, number)
        if item["state"] != "open" or self.cfg.label in labels or f"{self.cfg.label}-stopped" not in labels:
            raise ValueError("This item is no longer stopped. Refresh the board.")
        self.gh.remove_label(slug, number, f"{self.cfg.label}-stopped")
        self.changed(slug, number)

    def merge(self, slug: str, number: int) -> None:
        """Merge exactly the commit that a run has tested and that was approved."""
        rows = [r for r in records(self.data) if (r["repo"], r["number"]) == (slug, number) and "head" in r]
        if not rows or rows[-1]["outcome"] != "stopped" or rows[-1]["code"] not in READY:
            raise ValueError("This item is not ready to merge.")
        row = rows[-1]
        pull = self.gh.pull(slug, row["pull"])
        if pull["state"] != "open" or pull["head"]["sha"] != row["head"]:
            raise ValueError("The pull request has changed since the review. Queue it again.")
        if pull.get("draft"):
            self.gh.ready(slug, row["pull"])
        for attempt in range(6):  # GitHub needs a moment to work out whether it can be merged
            pull = self.gh.pull(slug, row["pull"])
            if pull.get("mergeable_state") not in (None, "unknown"):
                break
            time.sleep(3)
        if pull.get("mergeable_state") not in ("clean", "has_hooks"):
            raise ValueError(f"GitHub does not allow the merge now (state: {pull.get('mergeable_state')}).")
        self.gh.merge(slug, row["pull"], row["head"], f"{pull['title']} (#{row['pull']})")
        record(self.data, slug, {"number": number}, "merged", **{
            k: row[k] for k in ("pull", "head", "implementer", "reviewer", "model", "effort", "used", "short",
                                "corrections", "minutes", "steps") if k in row})
        steps = row.get("steps", [])
        close_merged(self.gh, self.cfg.label, slug, number, pull["head"]["ref"], steps)
        self.changed(slug, number)
        if steps:
            self.gh.comment(slug, row["pull"], f"**Merged by the owner.**\n{left_for_owner(steps)}\n{MARKER}")

    def changed(self, slug: str, number: int) -> None:
        self.known[slug, number] = dict(self.gh.issue(slug, number))
        with self.lock:
            self.cache.pop(slug, None)

def token(data: Path) -> str:
    path = data / "board-token"
    if not path.exists():
        data.mkdir(parents=True, exist_ok=True)
        path.write_text(secrets.token_urlsafe(24))
        path.chmod(0o600)
    return path.read_text().strip()

def url(cfg, data: Path) -> str:
    """The key is in the fragment, which browsers do not send, so it never reaches a log."""
    return f"http://{cfg.board_host}:{cfg.board_port}/#{token(data)}"

def server(cfg, gh, data: Path) -> ThreadingHTTPServer:
    board, key = Board(cfg, gh, data), token(data)

    def get(body: dict, name: str, kind: type, default=None):
        value = body.get(name, default)
        if type(value) is not kind:
            raise ValueError("Bad request")
        return value

    def queue(body: dict) -> None:
        board.queue(get(body, "repo", str), get(body, "number", int), get(body, "queued", bool),
                    get(body, "answer", str, ""))

    def move(body: dict) -> None:
        board.move(get(body, "repo", str), get(body, "number", int), get(body, "direction", int), get(body, "revision", str))

    def dismiss(body: dict) -> None:
        board.dismiss(get(body, "repo", str), get(body, "number", int))

    def merge(body: dict) -> None:
        board.merge(get(body, "repo", str), get(body, "number", int))

    def roles(body: dict) -> None:
        choose(cfg, data, get(body, "implementer", str), get(body, "reviewer", str))

    def models(body: dict) -> None:
        choose_models(cfg, data, *(get(body, key, str) for key in ("agent", "model", "review_model")),
                      get(body, "models", dict) if "models" in body else None)

    def reset(body: dict) -> None:
        choose_reset(data, get(body, "agent", str), get(body, "day", int), get(body, "at", str), get(body, "zone", str))

    def run(body: dict) -> None:
        if "stop_after_pr" in body:
            control.stop_after(data, get(body, "id", str), get(body, "stop_after_pr", bool))
        else:
            (control.start if get(body, "start", bool) else control.stop)(data)

    def nightly(body: dict) -> None:
        control.set_nightly(data, get(body, "at", str))

    def spare(body: dict) -> None:
        control.set_spare(data, get(body, "on", bool))

    class Handler(BaseHTTPRequestHandler):
        timeout = 30

        def reply(self, status: int, body: bytes, kind: str = "application/json") -> None:
            self.send_response(status)
            for name, value in (("Content-Type", kind), ("Content-Length", str(len(body))),
                                ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff"),
                                ("Referrer-Policy", "no-referrer"), ("Content-Security-Policy",
                                 "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
                                 "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'")):
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def json(self, status: int, data: object) -> None:
            self.reply(status, json.dumps(data).encode())

        def allowed(self) -> bool:
            """A custom header also stops other websites from sending requests in the owner's name."""
            given = self.headers.get("X-Nightshift-Key", "")
            if secrets.compare_digest(given.encode(), key.encode()):
                return True
            self.json(403, {"error": "Wrong or missing key. Open the link from `nightshift board --url`."})
            return False

        def do_GET(self) -> None:
            path, _, query = self.path.partition("?")
            if path == "/":
                self.reply(200, PAGE.read_bytes(), "text/html; charset=utf-8")
            elif path != "/api/board":
                self.json(404, {"error": "Not found"})
            elif self.allowed():
                self.json(200, board.state(fresh=query == "fresh"))

        def do_POST(self) -> None:
            if not self.allowed():
                return
            try:
                size = int(self.headers.get("Content-Length") or 0)
                if not 0 < size <= 20_000:
                    raise ValueError("Bad request")
                body = json.loads(self.rfile.read(size))
                action = {"/api/move": move, "/api/queue": queue, "/api/dismiss": dismiss, "/api/merge": merge, "/api/roles": roles, "/api/run": run,
                          "/api/nightly": nightly, "/api/spare": spare, "/api/models": models,
                          "/api/reset": reset}.get(self.path)
                if not action or not isinstance(body, dict):
                    raise ValueError("Bad request")
                action(body)
                self.json(200, {})
            except ValueError as exc:
                self.json(400, {"error": str(exc)})
            except GitHubError as exc:
                self.json(502, {"error": str(exc)})

        def log_message(self, *args) -> None:
            pass

    httpd = ThreadingHTTPServer((cfg.board_host, cfg.board_port), Handler)
    httpd.start_spare = board.start_spare
    return httpd
