"""What is left of each subscription, and who implements and reviews next."""
from __future__ import annotations

import json
import os
import re
import select
import subprocess
import time
from dataclasses import replace
from datetime import datetime, timedelta
from math import ceil
from pathlib import Path
from statistics import median
from zoneinfo import ZoneInfo

from nightshift.agents import Unavailable, window
from nightshift.config import OPENCODE, PAID, SUBSCRIPTIONS, Config, check_models, stored
from nightshift.records import records

ROLES = ("implementer", "reviewer")
WEEK, SHORT = 10080, 300  # minutes of the windows of a subscription
WEEK_SECONDS = WEEK * 60
DAY = 86400  # so long before its reset, the reserve of the week starts to shrink, because it would expire
FIT = 75  # with so much left, an item may start whatever earlier ones took
CODEX_SECONDS = 8  # Codex answers without using a model


def read_codex() -> dict:
    """Ask the Codex CLI for the account's limits and models. Empty if it cannot tell its limits."""
    messages = ({"id": 1, "method": "initialize", "params": {"clientInfo": {"name": "nightshift", "version": "0"}}},
                {"method": "initialized"}, {"id": 2, "method": "account/rateLimits/read"},
                {"id": 3, "method": "model/list", "params": {}})
    try:
        process = subprocess.Popen(["codex", "app-server"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.DEVNULL)
    except OSError:
        return {}
    try:
        process.stdin.write("".join(json.dumps(m) + "\n" for m in messages).encode())
        process.stdin.flush()  # stdin stays open: Codex would end before the answer
        text, end, answers = b"", time.monotonic() + CODEX_SECONDS, {}
        while not {2, 3} <= answers.keys() and select.select([process.stdout], [], [], max(0, end - time.monotonic()))[0]:
            if not (chunk := os.read(process.stdout.fileno(), 65536)):
                break
            text += chunk
            answers = {a.get("id"): a.get("result") or {} for a in map(json.loads, text.split(b"\n")[:-1])}
        limits = (answers[2].get("rateLimitsByLimitId") or {}).get("codex") or answers[2].get("rateLimits") or {}
        return {"windows": [window(w["windowDurationMins"], w["usedPercent"], w.get("resetsAt"))
                            for w in (limits.get("primary"), limits.get("secondary"))
                            if w and w.get("windowDurationMins")],
                "models": [{"id": m["model"], "name": m.get("displayName") or m["model"]}
                           for m in answers.get(3, {}).get("data", []) if not (m.get("hidden") or m.get("upgrade"))]}
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return {}
    finally:
        process.kill()
        process.communicate()


class Quota:
    """Snapshots are files, so the board can show what a run has learned."""

    def __init__(self, cfg: Config, data: Path, spare: bool = False):
        self.cfg, self.data = cfg, data
        self.only_spare = spare  # start an item only with capacity that would expire otherwise
        self.blocked: dict[str, float] = {}  # provider -> time; only for this run

    def _path(self, provider: str) -> Path:
        return self.data / f"quota-{provider}.json"

    def snapshot(self, provider: str) -> dict:
        return stored(self._path(provider), {})

    def fresh(self, provider: str) -> bool:
        seen = self.snapshot(provider)
        return 0 <= time.time() - seen.get("at", 0) <= (900 if provider == "codex" else DAY)

    def save(self, provider: str, **values) -> None:
        self.data.mkdir(parents=True, exist_ok=True)
        path = self._path(provider)
        temporary = path.with_suffix(f".{os.getpid()}.{time.monotonic_ns()}")
        temporary.write_text(json.dumps({"at": time.time(), **values}))
        temporary.replace(path)

    def refresh(self, max_age: float = 0) -> None:
        if "codex" in self.cfg.providers() and time.time() - self.snapshot("codex").get("at", 0) >= max_age:
            if (seen := read_codex()).get("windows"):
                self.save("codex", **seen)

    def learn(self, provider: str, windows: list[dict], usd: float) -> None:
        """Called after every agent call."""
        if windows:
            self.save(provider, windows=windows)
        if usd:
            self.save(provider, usd=self.snapshot(provider).get("usd", 0) + usd)

    def new_run(self) -> None:
        for provider in PAID:
            self._path(provider).unlink(missing_ok=True)

    def block(self, provider: str, until: float | None) -> None:
        """A limit or failure ended a call. None disables the provider for this run, regardless of quota resets."""
        if until == float("inf"):
            self.refresh()  # Codex names its reset only here
            until = max((w["resets"] for w in self.windows(provider) if w["used"] >= 100 and w["resets"]), default=until)
        elif until is not None and (own := self.own_reset(provider, time.time())):
            until = min(until, own)  # the reported time may be too late
        self.blocked[provider] = max(time.time() + 300, float("inf") if until is None else until)

    def own_reset(self, provider: str, after: float) -> float:
        """The first weekly reset after a time, if the owner has set one: always at the same local time, also when the
        clocks change. Otherwise 0."""
        if not (own := stored(self.data / "weeks.json", {}).get(provider)):
            return 0
        local = datetime.fromtimestamp(after, ZoneInfo(own["zone"]))
        hour, minute = map(int, own["at"].split(":"))
        first = local.replace(hour=hour, minute=minute, second=0, microsecond=0, fold=0)
        first += timedelta(days=(own["day"] - local.isoweekday()) % 7)
        return (first if first.timestamp() > after else first + timedelta(days=7)).timestamp()

    def windows(self, provider: str) -> list[dict]:
        """What is used, and when it is reset. After a reset nothing is used, until the subscription says otherwise."""
        now, seen, found = time.time(), self.snapshot(provider), []
        for w in seen.get("windows", []):
            again = 0
            if w["minutes"] == WEEK and (first := self.own_reset(provider, seen["at"])):
                w, again = {**w, "resets": first, "set": True}, self.own_reset(provider, now)
            elif w["minutes"] == WEEK and w["resets"]:
                again = w["resets"] + max(0, (now - w["resets"]) // WEEK_SECONDS + 1) * WEEK_SECONDS
            found.append({**w, "used": 0, "resets": again} if w["resets"] and w["resets"] <= now else w)
        return found

    def planned(self, provider: str) -> list[dict]:
        """The windows to plan with. Claude tells its limits only while it works, and the owner may have used a limit
        reset since. So on the last day of the week, one item is tried instead of trusting an old value."""
        old = self.only_spare and provider == "claude" and time.time() - self.snapshot(provider).get("at", 0) > DAY
        return [{**w, "used": 0} if old and w["minutes"] == WEEK and 0 < w["resets"] - time.time() < DAY else w
                for w in self.windows(provider)]

    def state(self) -> dict[tuple[str, int], dict]:
        """The windows of all subscriptions, where they are known."""
        self.refresh()
        return {(name, w["minutes"]): w for name in SUBSCRIPTIONS for w in self.windows(name)}

    def taken(self, before: dict, minutes: int) -> dict[str, float]:
        """What was used of each window since `before`. After a reset nothing can be said."""
        return {name: round(w["used"] - old["used"], 1) for (name, length), w in self.state().items()
                if length == minutes and (old := before.get((name, length))) and w["used"] >= old["used"]
                and (not old["resets"] or abs(w["resets"] - old["resets"]) < 600)}

    def need(self, provider: str, role: str, effort: str | None) -> dict[int, float]:
        """What an item will probably take of each window: the median of the last ones that were merged, with the same
        effort if there are any. Empty without them, or if `effort` is None."""
        rows = [] if effort is None else [
            r for r in records(self.data) if r["outcome"] == "merged" and r.get(role) == provider
            and (role == "implementer" or r.get("implementer") != provider)]
        rows = [r for r in rows if r.get("effort") == effort] or rows
        found = {minutes: [r[key][provider] for r in rows if provider in r.get(key, {})][-10:]
                 for minutes, key in ((WEEK, "used"), (SHORT, "short"))}
        return {minutes: median(values) for minutes, values in found.items() if values}

    def waits(self, pair: tuple[str, str], effort: str | None) -> dict[str, float]:
        """When implementer and reviewer may start this item, 0 for now. Who does both needs it only once."""
        return {name: self.free_at(name, self.need(name, role, effort)) for name, role in zip(pair[::-1], ROLES[::-1])}

    def fits(self, effort: str | None) -> bool:
        times = self.times(set(), effort)
        return not times or not min(times.values())

    def opens(self, w: dict, need: dict[int, float]) -> float:
        """0 if enough of a window is left, otherwise when it will be. An item that runs beyond the reset needs only a
        part of it before. The reserve of the week shrinks on its last day, that of the short window never does."""
        left, reserve = 100 - w["used"], self.cfg.reserve
        ahead = w["resets"] - time.time() if w["resets"] else float("inf")
        kept = reserve * min(1, max(0, ahead) / DAY) if w["minutes"] == WEEK else reserve
        needed = need.get(w["minutes"], 0) * min(1, max(0, ahead) / 1800)
        if left > max(kept, min(FIT, kept + needed)):
            return 0
        early = max(0, left - needed) / reserve * DAY if w["minutes"] == WEEK and reserve else 0
        return w["resets"] - min(early, DAY) if w["resets"] else float("inf")

    def free_at(self, provider: str, need: dict[int, float]) -> float:
        """0 if the provider may start an item now that needs so much of its windows, otherwise when it may."""
        times = [self.blocked.get(provider, 0)]
        if provider in PAID and self.snapshot(provider).get("usd", 0) >= getattr(self.cfg, provider).max_usd:
            times.append(float("inf"))
        times += [self.opens(w, need) for w in self.planned(provider)]
        return max(times) if max(times) > time.time() else 0

    def expiring_at(self, provider: str) -> float:
        """When a run has to start so that what is left of the week just fits into the 5-hour windows before its reset:
        0 for now, or infinity if the weekly limit is not known."""
        rows = [r for r in records(self.data) if r.get("short", {}).get(provider) and provider in r.get("used", {})][-20:]
        week, short = (sum(r[key][provider] for r in rows) for key in ("used", "short"))
        # How much of the week a full 5-hour window takes, less the reserve. Too little only means an early start.
        share = min(1, max(0.05, week / short if short >= 50 else 0.1)) * (100 - self.cfg.reserve)
        for w in self.planned(provider):
            if w["minutes"] == WEEK and w["resets"]:
                at = w["resets"] - ceil(max(0, 100 - w["used"]) / share) * SHORT * 60
                return at if at > time.time() else 0
        return float("inf")

    def spare(self, provider: str) -> float:
        """What is left of the week compared to the time left. Above 1, some of it would expire unused. The 5-hour
        window has no say: it only decides whether an item fits now."""
        for w in self.planned(provider):
            if w["minutes"] == WEEK and w["resets"]:
                return (100 - w["used"]) / 100 / min(1, max(0.02, (w["resets"] - time.time()) / WEEK_SECONDS))
        return 1.0  # not known: neutral

    def times(self, authors: set[str], effort: str | None = None) -> dict[tuple[str, str], float]:
        """Every possible implementer and reviewer, and when they may start: 0 for now."""
        writers, reviewers = roles(self.cfg, self.data)
        pairs: list[tuple[str, str]] = []
        options = [(writers, reviewers)]
        if writers != ["local"] or not self.cfg.local.llama_url:
            options.append((reviewers, writers))  # never silently replace an explicitly chosen llama.cpp writer
        for first, second in options:
            pairs = pairs or [(w, r) for w in first for r in second if self.cfg.can_review(r, {w, *authors})]
        if self.only_spare:
            return {p: float("inf") if {*p} & {*PAID} else
                    max(self.expiring_at(p[0]), *self.waits(p, effort).values())
                    for p in pairs}
        return {pair: max(self.waits(pair, effort).values()) for pair in pairs}

    def pick(self, authors: set[str], effort: str | None = None) -> tuple[str, str] | None:
        """Implementer and reviewer for one item, or None if nobody independent is left to review.

        `authors` already worked on the branch. They review it only if a `review_model` allows it, and only if
        no other subscription is free. Subscriptions come before a local model, and that
        comes before paid models. The subscription with the most to spare of its week implements, because that needs far
        more than a review. With `effort`, the item must also fit into what is left.
        """
        self.refresh()
        if not (times := self.times(authors, effort)):
            return None
        if now := [pair for pair in times if not times[pair]]:
            return min(now, key=lambda p: (sum(10 * (name in PAID) + (name in OPENCODE) for name in p),
                                          p[1] in {p[0], *authors},
                                          -self.spare(p[0]), -self.spare(p[1])))
        if self.only_spare:
            raise Unavailable("No capacity to spare now.")
        names = ", ".join(sorted({name for pair in times for name, at in self.waits(pair, effort).items() if at}))
        empty = all(max(self.waits(pair, None).values()) for pair in times)
        small = "" if empty else " The next item probably needs more than is left."
        raise Unavailable(f"Not available now: {names}.{small}", until=min(times.values()))

    def overview(self) -> dict:
        return {name: {"windows": self.windows(name), "usd": self.snapshot(name).get("usd", 0),
                       "max_usd": getattr(self.cfg, name).max_usd if name in PAID else None,
                       "at": self.snapshot(name).get("at"),
                       "reset": stored(self.data / "weeks.json", {}).get(name)} for name in self.cfg.providers()}


def choice(cfg: Config, data: Path) -> dict[str, str]:
    """What the owner chose on the board: a provider or `auto` for each role."""
    chosen = stored(data / "roles.json", {})
    return {role: chosen.get(role) if chosen.get(role) in cfg.providers() else "auto" for role in ROLES}


def roles(cfg: Config, data: Path) -> tuple[list[str], list[str]]:
    chosen = choice(cfg, data)
    return tuple(getattr(cfg, role) if chosen[role] == "auto" else [chosen[role]] for role in ROLES)


def choose(cfg: Config, data: Path, implementer: object, reviewer: object) -> None:
    if not {implementer, reviewer} <= {"auto", *cfg.providers()}:
        raise ValueError("This agent is not configured.")
    if implementer == reviewer != "auto" and not cfg.can_review(reviewer, {implementer}):
        raise ValueError(f"To review its own work, {reviewer} needs a model for reviews. Choose it first, it may be the same one.")
    wanted = {"implementer": implementer, "reviewer": reviewer}
    writers, reviewers = (getattr(cfg, r) if wanted[r] == "auto" else [wanted[r]] for r in ROLES)
    if not any(cfg.can_review(r, {w}) for w in writers for r in reviewers):
        raise ValueError("The automatic choice has no different agent for the other role.")
    (data / "roles.json").write_text(json.dumps(wanted))


def choose_models(cfg: Config, data: Path, name: str, model: str, review_model: str,
                  models: dict | None = None) -> None:
    """The models of a subscription, empty for the default and for no review of its own work. `models` are those for
    each effort, None leaves them as they are. A run reads all of them once."""
    # No leading dash: the name becomes an argument of the agent.
    if name not in SUBSCRIPTIONS or not all(re.fullmatch(r"([A-Za-z0-9][\w.:/\[\]-]{0,99})?", str(m), re.ASCII)
                                            for m in (model, review_model, *(models or {}).values())):
        raise ValueError("This is not the name of a model.")
    wanted = {"model": model, "review_model": review_model} | ({} if models is None else {"models": models})
    settings = replace(getattr(cfg, name), **wanted)
    choose(check_models(replace(cfg, **{name: settings})), data, **choice(cfg, data))  # the roles must still work
    old = stored(data / "models.json", {})
    (data / "models.json").write_text(json.dumps({**old, name: {**old.get(name, {}), **wanted}}))
    setattr(cfg, name, settings)


def choose_reset(data: Path, name: str, day: int, at: str, zone: str) -> None:
    """The weekly reset of a subscription as weekday (Monday is 1), time and time zone. Without a time, the reported
    one counts again."""
    if name not in SUBSCRIPTIONS or not (at == "" or 1 <= day <= 7 and re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", at, re.ASCII)):
        raise ValueError("This is not a weekday and a time like 09:00.")
    try:
        at and ZoneInfo(zone)
    except (KeyError, ValueError, OSError):
        raise ValueError(f"The server does not know the time zone {zone[:50]}.") from None
    others = {key: own for key, own in stored(data / "weeks.json", {}).items() if key != name}
    own = {name: {"day": day, "at": at, "zone": zone}} if at else {}
    (data / "weeks.json").write_text(json.dumps({**others, **own}))
