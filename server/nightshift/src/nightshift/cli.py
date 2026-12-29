"""Commands: add, test, check, list, run, report, quota, board."""
from __future__ import annotations

import argparse
import fcntl
import os
import re
import shutil
import signal
import sys
import tempfile
import threading
import time
import traceback
import uuid
from collections import Counter
from concurrent.futures import Future, ThreadPoolExecutor, wait as wait_for
from contextlib import contextmanager
from datetime import datetime, timezone
from functools import partial
from pathlib import Path

from nightshift import board as board_mod, config as config_mod, control, proc, queue as queue_mod
from nightshift.agents import Agent, AgentError, Unavailable, sandbox_problem
from nightshift.config import OPENCODE
from nightshift.control import watch_clock
from nightshift.git import Git, GitError
from nightshift.github import GitHub, GitHubError, has_label
from nightshift.item import MARKER, WARNING, Item, Stop, clean, close_merged, effort_of, leave_steps
from nightshift.quota import SHORT, WEEK, Quota
from nightshift.repos import add, automerge, remove
from nightshift.records import record, records, results

def prepare(cfg, gh, data: Path, quota: Quota, slug: str, entry: dict, echo=print) -> Item:
    proc.require_space(data, data / "logs", data / "repos")
    number = entry["number"]
    echo(f"{slug} {'PR' if entry.get('pull_request') else 'issue'} #{number}: {entry['title']}")
    record(data, slug, entry, "started")
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    (data / "logs").mkdir(parents=True, exist_ok=True)
    logs = Path(tempfile.mkdtemp(prefix=f"{stamp}-{slug.replace('/', '-')}-{number}-", dir=data / "logs"))
    git = Git(data / "repos" / f"{slug.replace('/', '--')}.git", gh.url(slug))
    return Item(slug, entry, cfg, cfg.repos[slug], gh, git, logs, echo, pick=quota.pick, learn=quota.learn,
                progress=lambda step, item: record(data, slug, entry, "started", step=step, pull=(item.pull or {}).get("number"), writer=item.writer, branch=item.branch if step == "writing" else None),
                authors=lambda branch: {r["writer"] for r in records(data)
                                        if r["repo"] == slug and r.get("branch") == branch})

class Ahead:
    """The next item, which an agent begins while the tests of the current one run. Never more than one."""

    def __init__(self):
        self.pool, self.stopping = ThreadPoolExecutor(1), threading.Event()
        self.item: Item | None = None
        self.begun: Future | None = None
        self.allowed = True

    def start(self, item: Item) -> None:
        def begin() -> None:
            proc.here.stop = stopping
            item.begin()

        stopping = self.stopping = threading.Event()
        self.item, self.begun = item, self.pool.submit(begin)

    def alone(self) -> None:
        """The server is short of memory: let the agent finish, and start nothing more in this run."""
        self.allowed = False
        if self.begun:
            wait_for([self.begun])

    def take(self) -> tuple[Item, Future]:
        found, self.item, self.begun = (self.item, self.begun), None, None
        return found

    def stop(self) -> None:
        """End the agent. It saves what it has done so far."""
        self.stopping.set()
        if self.item:
            item, begun = self.take()
            wait_for([begun])
            item.cleanup()

def process(cfg, gh, data: Path, quota: Quota, item: Item, begun: Future | None = None, echo=print) -> str:
    """`begun` is the work of an agent that has started on this item already."""
    slug, entry, logs = item.slug, item.entry, item.logs
    number, start, before = entry["number"], time.monotonic(), quota.state()
    outcome, code, reason, details, why = "merged", "", "", "", ""
    try:
        item.deliver(begun and begun.result)
    except Stop as stop:
        outcome, code, reason, details, why = "stopped", stop.code, stop.reason, stop.details, stop.why
        if code == "withdrawn":
            outcome = code
    except (GitHubError, GitError) as exc:
        outcome, code, reason = "error", "github", str(exc)  # stays queued for the next run
    except (Unavailable, proc.LowSpace) as exc:
        if not isinstance(exc, proc.LowSpace):
            record(data, slug, entry, "unavailable", code="agent", reason=str(exc))
        raise
    except Exception as exc:
        (logs / "error.log").write_text(proc.redact(traceback.format_exc()))
        outcome, code, reason = "stopped", "internal", f"Unexpected {type(exc).__name__}. See the run log (error.log)."
    pull = item.pull["number"] if item.pull else None
    notes = "".join(f"\n- {clean(note)}" for note in item.notes)
    used, short = quota.taken(before, WEEK), quota.taken(before, SHORT)  # whatever else was used meanwhile counts too
    steps = item.owner_steps()
    record(data, slug, entry, outcome, code=code, reason=reason, why=why, pull=pull, head=item.head, steps=steps,
           notes=item.notes, model=item.model, effort=item.effort, used=used, short=short, implementer=item.writer, reviewer=item.reviewer,
           corrections=item.corrections, tokens=item.tokens, minutes=round((time.monotonic() - start) / 60, 1))
    echo(f"  {outcome}{': ' + reason if reason else ''}")
    try:
        if outcome == "merged":
            left = "\nLeft for you:" + "".join(f"\n- {step}" for step in steps) + "\n" if steps else ""
            gh.comment(slug, pull, f"**Nightshift merged this.** {item.checks}\n{left}{notes}\n\n{MARKER}")
            close_merged(gh, cfg.label, slug, number, item.branch)
            leave_steps(gh, slug, pull, steps)
        elif outcome == "withdrawn" and pull and pull != number:
            gh.comment(slug, pull, f"**Nightshift stopped:** {reason} This PR stays as it is.\n\n{MARKER}")
        elif outcome == "stopped":
            text = f"**Nightshift stopped:** {reason.replace('@', '@' + chr(0x200b))}\n"
            if details:
                text += (f"\n<details>\n<summary>Details</summary>\n\n<pre>\n{clean(proc.tail(details))}\n</pre>\n"
                         "</details>\n")
            text += f"\nAlso worth knowing:\n{notes}\n" if notes else ""
            text += f"\nTo try again, add the label `{cfg.label}`. Comments here are part of the next attempt."
            gh.comment(slug, pull or number, f"{text}\n\n{MARKER}")
            gh.add_label(slug, number, f"{cfg.label}-stopped")
            for old in (cfg.label, f"{cfg.label}-next"):
                gh.remove_label(slug, number, old)
    except GitHubError as exc:
        echo(f"  could not update GitHub: {exc}")
        return "error"
    return outcome

def queue(cfg, gh, only: str = "", echo=print) -> list[tuple[str, dict]]:
    """The persisted global order, filtered only after all repositories have been read."""
    _, _, found = queue_mod.pending(cfg, gh, lambda slug, exc: echo(f"{slug}: {exc}"))
    return [(slug, entry) for slug, entry in found if not only or slug == only]

def wait(until: float, stopped=lambda: False) -> None:
    while (left := until - time.time()) > 0 and not stopped():
        time.sleep(min(left, 1))

@contextmanager
def locked(data: Path):
    """Only one process may work with the clones. Yields False if another one does."""
    data.mkdir(parents=True, exist_ok=True)
    data.chmod(0o700)
    with (data / "lock").open("a") as lock:
        for attempt in range(10):  # the board holds the lock for an instant when it looks for a run
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                time.sleep(0.1)
        else:
            yield False
            return
        lock.truncate(0)
        lock.write(datetime.now(timezone.utc).isoformat(timespec="seconds"))  # for the board: older records are not of this run
        lock.flush()
        yield True

def run(cfg, gh, data: Path, only: str = "", echo=print, spare: bool = False) -> int:
    with locked(data) as mine:
        if not mine:
            echo("Another run is active.")
            return 1

        with control.run_state(data) as state:
            state.clear()
            state.update(id=uuid.uuid4().hex, stop_after_pr=False, ending=False)
        (data / "status").write_text("")

        def say(text: str) -> None:
            (data / "status").write_text(text.strip())  # for the board
            echo(text)

        ahead = Ahead()
        completed = False
        try:
            result = work(cfg, gh, data, only, say, spare, ahead)
            completed = True
            return result
        except KeyboardInterrupt:
            (data / "status").write_text("Run ended: Stopped, or the server shut down.")
            raise
        finally:
            with control.run_state(data) as state:
                state["ending"] = True
                planned = completed and result == 0 and state["stop_after_pr"]
            ahead.stop()
            if planned:
                control.set_spare(data, control.spare(data)["on"], control.PAUSE)
                say("Run ended: Stopped after current PR.")

def work(cfg, gh, data: Path, only: str, echo, spare: bool, ahead: Ahead) -> int:
    """Take the next item until nothing is left. Items queued during the run are included. With `spare`, every item
    needs capacity that would expire otherwise, and the run ends instead of waiting for more."""
    if "local" in config_mod.stored(data / "roles.json", {}).values() and not cfg.local.model:
        echo("OpenCode is no longer configured. Restore local.model or choose another agent on the board.")
        return 1
    deadline, quota = time.time() + cfg.max_hours * 3600, Quota(cfg, data, spare)
    quota.new_run()
    if problem := sandbox_problem(cfg):
        echo(f"{WARNING}{problem}")
    known: dict[tuple, dict] = {}  # recorded before any result is known, so the report cannot cherry-pick
    finished: dict[tuple, str] = {}
    retry: tuple[str, int] | None = None  # an interrupted item may still use a free fallback after a stop request

    def ended() -> bool:
        with control.run_state(data) as state:
            if not state["stop_after_pr"]:
                return False
            state["ending"] = True  # cancellation cannot overtake the committed boundary
        return True

    def waiting(slug: str, entry: dict, claim: bool = False) -> bool:
        outcome = finished.get((slug, entry["number"]))
        if claim or (outcome and outcome != "error"):  # Recheck labels before claiming, or an item before retrying.
            try:
                entry = {**entry, "labels": gh.pages(f"repos/{slug}/issues/{entry['number']}/labels")} if claim else gh.issue(slug, entry["number"])
            except GitHubError:
                return claim  # An unavailable claim lookup must not stop known queued work.
        return outcome != "error" and entry["state"] == "open" and has_label(entry, cfg.label)

    def queued() -> list[tuple[str, dict]]:
        items = [(slug, entry) for slug, entry in queue(cfg, gh, only, echo) if waiting(slug, entry)]
        for slug, entry in items:
            if (slug, entry["number"]) not in known:
                record(data, slug, entry, "queued")
                known[slug, entry["number"]] = entry
        return items

    def fits(entry: dict) -> bool:
        return bool(entry.get("pull_request")) or quota.fits(effort_of(entry))

    def begin_next(current: Item) -> None:
        """Begin the first fitting queued item when the current tests start.
        Whatever names the current item probably builds on it and waits."""
        if ahead.item or not ahead.allowed or time.time() >= deadline or control.stopping(data):
            return
        quota.refresh(60)
        for slug, entry in queued():
            named = f"#{entry['number']} {entry.get('body')}"
            if (slug != current.slug or not re.search(rf"#{current.number}\b", named)) and fits(entry):
                with control.run_state(data) as state:
                    if not state["stop_after_pr"] and waiting(slug, entry, claim=True):
                        ahead.start(prepare(cfg, gh, data, quota, slug, entry,
                                            lambda text: echo(f"  meanwhile #{entry['number']}: {text.strip()}")))
                return

    while True:
        if not retry and ended():
            return 0
        items = queued()
        if not items:
            for key in known.keys() - finished.keys():
                record(data, key[0], known[key], "withdrawn")
            echo("Finished. Nothing else is queued." if finished else "Nothing is queued.")
            return 0
        left = f"{len(items)} item(s) stay queued."
        if time.time() >= deadline:
            echo(f"Time limit reached; {left}")
            return 0
        quota.refresh(60)
        if ahead.item and (ahead.item.slug, ahead.item.number) not in [(s, e["number"]) for s, e in items]:
            ahead.stop()  # closed or taken back meanwhile
        if ahead.item:
            slug, entry = ahead.item.slug, ahead.item.entry
        else:
            slug, entry = next((i for i in items if fits(i[1])), items[0])
        if not ahead.item and (slug, entry) != items[0]:
            echo(f"{items[0][0]}#{items[0][1]['number']} needs more than is left now, so another item goes first.")
        try:
            with control.run_state(data) as state:
                if state["stop_after_pr"]:
                    found = next((i for i in items if (i[0], i[1]["number"]) == retry), None)
                    if not found:
                        retry = None
                        continue
                    slug, entry = found
                if not waiting(slug, entry, claim=True):
                    continue
                taking = ahead.item and (ahead.item.slug, ahead.item.number) == (slug, entry["number"])
                item, begun = ahead.take() if taking else (prepare(cfg, gh, data, quota, slug, entry, echo), None)
                retry = None
            if begun:
                echo(f"{slug} #{entry['number']}: {entry['title']}")
            item.echo, item.testing, item.alone = echo, partial(begin_next, item), ahead.alone
            finished[slug, entry["number"]] = process(cfg, gh, data, quota, item, begun, echo)
        except proc.LowSpace as exc:
            echo(f"Run ended: {exc} {left}")
            return 1
        except Unavailable as exc:  # the same item again, with other agents or once the limit has reset
            echo(f"  {exc}")
            if exc.provider:
                quota.block(exc.provider, exc.until)
                retry = (slug, entry["number"])
            elif ended():
                return 0
            elif exc.until < deadline:
                echo(f"  waiting until {datetime.fromtimestamp(exc.until).astimezone():%H:%M %Z}")
                wait(exc.until + 60, partial(control.stopping, data))
            else:
                echo(f"Run ended: {exc} {left}")
                return 1

def report(data: Path, since: str = "", echo=print) -> None:
    last, stopped = {}, set()
    for line in records(data):
        key = (line["repo"], line["number"])
        if line["outcome"] == "stopped":
            stopped.add(key)
        if line["at"] >= since and (line["outcome"] != "queued" or key not in last):
            last[key] = line
    pending = [key for key, row in last.items() if row["outcome"] in ("queued", "started", "unavailable")]
    last = {key: row for key, row in last.items() if key not in pending and row["outcome"] != "withdrawn"}
    if pending:
        echo("Not finished, so not counted: " + ", ".join(f"{slug}#{number}" for slug, number in pending))
    if not last:
        return echo("No items recorded.")
    merged = {key for key, row in last.items() if row["outcome"] == "merged"}
    total, direct = len(last), len(merged - stopped)
    echo(f"{len(merged)} of {total} items merged ({100 * len(merged) / total:.0f} %).")
    echo(f"{direct} of {total} merged without a recorded stop ({100 * direct / total:.1f} %). Goal: 80 % of at least 20.")
    reasons = Counter(r.get("code") or r["outcome"] for r in last.values() if r["outcome"] != "merged")
    for code, count in reasons.most_common():
        echo(f"  {count} x {code}")
    spent = [r["tokens"] for r in last.values() if r.get("tokens") and None not in r["tokens"].values()]
    if every := sum(sum(t.values()) for t in spent):
        parts = [f"{100 * sum(t.get(kind, 0) for t in spent) / every:.0f} % {kind}"
                 for kind in ("implementation", "corrections", "reviews")]
        echo(f"  about {every / len(spent):,.0f} tokens for each of {len(spent)} items: {', '.join(parts)}")
    found = results(last.values())
    for r in found["models"]:
        share = "" if r["used"] is None else f", about {r['used']:.1f} % of the week each"
        echo(f"  {r['agent']}, {r['model'] or 'default model'}{', effort ' + r['effort'] if r['effort'] else ''}: "
             f"{r['merged']} of {r['items']} merged, {r['corrections']:.1f} corrections each{share}")
    for r in found["weeks"]:
        share = "" if r["used"] is None else f", about {r['used']:.1f} % of the implementer's week each"
        echo(f"  {r['week']}: {r['merged']} of {r['items']} merged, {r['corrections']:.1f} corrections each{share}")
    for (slug, number), row in last.items():
        if row["outcome"] != "merged":
            echo(f"  {slug}#{number}: {row.get('reason') or 'not reached yet'}")
        elif row.get("notes"):
            echo(f"  {slug}#{number}: merged. " + " ".join(row["notes"]))

def check_local(cfg) -> int:
    """Prove that the selected model can use a tool without exposing a project."""
    if not cfg.local.llama_url:
        raise config_mod.ConfigError("Set local.llama_url and local.model first.")
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        marker = os.urandom(12).hex()
        (root / "probe.txt").write_text(marker)
        agent = Agent("local", cfg.local, config_mod.RepoConfig(test=""), proc.child_env(root), 120)
        try:
            answer = agent.run("Read probe.txt with the read tool. Reply with only its contents.",
                               root, write=False, log=root / "result.log")
        except (AgentError, Unavailable):
            raise config_mod.ConfigError("Check opencode on PATH, llama-server, the port and model alias.") from None
        if marker not in answer:
            raise config_mod.ConfigError("OpenCode did not read probe.txt. Check the model's tool support and chat template.")
    print("ok  OpenCode read a temporary file through llama.cpp")
    return 0

def check(cfg, gh, echo=print) -> int:
    problems = 0

    def line(good: bool, text: str) -> None:
        nonlocal problems
        problems += not good
        echo(f"{'ok  ' if good else 'FAIL'} {text}")

    used = [name for name in cfg.providers() if name in (*cfg.implementer, *cfg.reviewer)]
    tools = ["git", "gh", "bash", *dict.fromkeys("opencode" if name in OPENCODE else name for name in used)]
    if sys.platform.startswith("linux") and "claude" in used:
        tools += ["bwrap", "socat"]  # Claude's sandbox
    for tool in tools:
        line(shutil.which(tool) is not None, tool)
    if problem := sandbox_problem(cfg):
        line(False, problem)
    for key in ("user.name", "user.email"):
        line(proc.run(["git", "config", "--global", key]).ok, f"git {key}")
    for slug in cfg.repos:
        try:
            line(bool((gh.repo(slug).get("permissions") or {}).get("push")), f"{slug}: write access")
        except GitHubError as exc:
            line(False, f"{slug}: {exc}")
    return 1 if problems else 0

def try_tests(cfg, gh, data: Path, only: str = "", echo=print) -> int:
    """What a run would do before and after an agent, on the default branch. It uses no quota."""
    failed = 0
    for slug in cfg.repos:
        if only and slug != only:
            continue
        (data / "logs").mkdir(parents=True, exist_ok=True)
        logs = Path(tempfile.mkdtemp(prefix=f"test-{slug.replace('/', '-')}-", dir=data / "logs"))
        git = Git(data / "repos" / f"{slug.replace('/', '--')}.git", gh.url(slug))
        item = Item(slug, {"number": 0}, cfg, cfg.repos[slug], gh, git, logs, echo)
        try:
            item.prepare_env()
            item.base_name = gh.repo(slug)["default_branch"]
            base, _ = git.fetch(item.base_name)
            git.checkout(logs / "tree", base)
            item.plan(base)
            echo(f"{slug}: {item.rules.text()}")
            problem = "\n\n".join(filter(None, [item.rules_problem, *item.failing(base, item.rules.checks, True).values()]))
        except (GitError, GitHubError) as exc:
            problem = str(exc)
        finally:
            item.cleanup()
        echo(f"FAIL {slug}\n{problem}" if problem else f"ok   {slug}")
        failed += bool(problem)
    return 1 if failed else 0

def show_quota(cfg, data: Path, echo=print) -> None:
    quota = Quota(cfg, data)
    quota.refresh()
    for name, state in quota.overview().items():
        parts = [f"{w['name']}: {100 - w['used']:.0f} % left"
                 + (f" until {datetime.fromtimestamp(w['resets']):%a %H:%M}" if w["resets"] else "")
                 for w in state["windows"]]
        if state["max_usd"] is not None:
            parts = [f"${state['usd']:.2f} of ${state['max_usd']:.2f} in the last run"]
        need = quota.need(name, "implementer", "")
        takes = " and ".join(f"{need[w['minutes']]:.0f} % of {w['name']}" for w in state["windows"] if w["minutes"] in need)
        echo(f"{name}: {', '.join(parts) or 'not known before the first call'}")
        if takes:
            echo(f"  an item takes about {takes}")

def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="nightshift", description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("check", help="check tools, logins and repository access")
    adding = commands.add_parser("add", help="add a repository; without a test command, it is detected")
    adding.add_argument("slug", metavar="OWNER/NAME")
    adding.add_argument("test", nargs="?", default="", metavar="TEST COMMAND")
    adding.add_argument("--setup", default="", metavar="COMMAND")
    adding.add_argument("--no-merge", action="store_true", help="leave the merge of finished items to you")
    merging = commands.add_parser("automerge", help="whether finished items of a repository are merged without you")
    merging.add_argument("slug", metavar="OWNER/NAME")
    merging.add_argument("value", choices=("on", "off"))
    commands.add_parser("remove", help="remove a repository").add_argument("slug", metavar="OWNER/NAME")
    for name, text in (("test", "run setup and tests on the default branch, without an agent"),
                       ("list", "show the queue"), ("run", "work through the queue once")):
        command = commands.add_parser(name, help=text)
        command.add_argument("--repo", default="", metavar="OWNER/NAME")
        if name == "run":
            command.add_argument("--spare", action="store_true", help="only with capacity that would expire otherwise")
    commands.add_parser("check-local", help="test OpenCode and llama.cpp with a temporary file")
    commands.add_parser("quota", help="what is left of each subscription")
    commands.add_parser("report", help="merge rate and reasons").add_argument(
        "--since", default="", metavar="YYYY-MM-DD")
    commands.add_parser("board", help="serve the board").add_argument(
        "--url", action="store_true", help="print the private link and exit")
    args = parser.parse_args(argv)
    os.umask(0o077)
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(line_buffering=True)  # progress must reach a log while the run is active
    if args.command == "run":
        signal.signal(signal.SIGTERM, signal.default_int_handler)  # a stopped run cleans up and saves its work
    data = config_mod.data_dir()
    try:
        if args.command in ("add", "remove", "automerge"):
            print(add(GitHub(), args.slug, args.test, args.setup, not args.no_merge) if args.command == "add" else
                  remove(args.slug) if args.command == "remove" else automerge(args.slug, args.value == "on"))
            for action in ("enable", "restart"):  # the first repository starts the board
                proc.run(["systemctl", "--user", action, "nightshift-board"], timeout=30)
            return 0
        if args.command == "report":
            report(data, args.since)
            return 0
        cfg, gh = config_mod.load(), GitHub()
        if args.command == "board":
            if args.url:
                print(board_mod.url(cfg, data))
                return 0
            try:
                httpd = board_mod.server(cfg, gh, data)
            except OSError as exc:
                raise config_mod.ConfigError(f"board on {cfg.board_host}:{cfg.board_port}: {exc.strerror}") from None
            print(f"Board on {cfg.board_host}:{cfg.board_port}. Link: nightshift board --url")
            watch_clock(data, httpd.start_spare)
            httpd.serve_forever()
        if args.command == "quota":
            show_quota(cfg, data)
            return 0
        if args.command == "check-local":
            return check_local(cfg)
        if args.command == "check":
            return check(cfg, gh)
        if args.repo and args.repo not in cfg.repos:
            raise config_mod.ConfigError(f"{args.repo} is not configured")
        if args.command == "test":
            with locked(data) as mine:
                if not mine:
                    raise config_mod.ConfigError("a run is active, try again later")
                return try_tests(cfg, gh, data, args.repo)
        if args.command == "list":
            for slug, entry in queue(cfg, gh, args.repo):
                print(f"{slug} {'PR' if entry.get('pull_request') else 'issue'} #{entry['number']}: {entry['title']}")
            return 0
        return run(cfg, gh, data, args.repo, spare=args.spare)
    except (config_mod.ConfigError, GitHubError) as exc:
        print(f"nightshift: {exc}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print("Interrupted. Unfinished items stay queued.", file=sys.stderr)
        return 130
