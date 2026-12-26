"""What is left of each subscription, and who implements and reviews next."""
from __future__ import annotations

import json
import os
import re
import select
import subprocess
import time
from dataclasses import replace
from pathlib import Path
from statistics import median

from nightshift.agents import Unavailable, window
from nightshift.config import OPENCODE, PAID, SUBSCRIPTIONS, Config, check_models, stored
from nightshift.records import records

ROLES = ("implementer", "reviewer")
WEEK, SHORT = 10080, 300  # minutes of the windows of a subscription
DAY = 86400  # so long before its reset, the reserve of the week starts to shrink, because it would expire
FIT = 75  # with so much left, an item may start whatever earlier ones took
CODEX_SECONDS = 8  # Codex answers without using a model


def read_codex() -> list[dict]:
    """Ask the Codex CLI for the account's limits. Empty if it cannot tell."""
    messages = ({"id": 1, "method": "initialize", "params": {"clientInfo": {"name": "nightshift", "version": "0"}}},
                {"method": "initialized"}, {"id": 2, "method": "account/rateLimits/read"})
    try:
        process = subprocess.Popen(["codex", "app-server"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.DEVNULL)
    except OSError:
        return []
    try:
        process.stdin.write("".join(json.dumps(m) + "\n" for m in messages).encode())
        process.stdin.flush()  # stdin stays open: Codex would end before the answer
        text, end = b"", time.monotonic() + CODEX_SECONDS
        while select.select([process.stdout], [], [], max(0, end - time.monotonic()))[0]:
            chunk = os.read(process.stdout.fileno(), 65536)
            text += chunk
            for line in text.split(b"\n")[:-1]:
                answer = json.loads(line)
                if answer.get("id") == 2:
                    result = answer.get("result") or {}
                    limits = (result.get("rateLimitsByLimitId") or {}).get("codex") or result.get("rateLimits") or {}
                    return [window(w["windowDurationMins"], w["usedPercent"], w.get("resetsAt"))
                            for w in (limits.get("primary"), limits.get("secondary"))
                            if w and w.get("windowDurationMins")]
            if not chunk:
                break
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        pass
    finally:
        process.kill()
        process.communicate()
    return []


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

    def save(self, provider: str, **values) -> None:
        self.data.mkdir(parents=True, exist_ok=True)
        path = self._path(provider)
        temporary = path.with_suffix(f".{os.getpid()}.{time.monotonic_ns()}")
        temporary.write_text(json.dumps({"at": time.time(), **values}))
        temporary.replace(path)

    def refresh(self, max_age: float = 0) -> None:
        if "codex" in self.cfg.providers() and time.time() - self.snapshot("codex").get("at", 0) >= max_age:
            if windows := read_codex():
                self.save("codex", windows=windows)

    def learn(self, provider: str, windows: list[dict], usd: float) -> None:
        """Called after every agent call."""
        if windows:
            self.save(provider, windows=windows)
        if usd:
            self.save(provider, usd=self.snapshot(provider).get("usd", 0) + usd)

    def new_run(self) -> None:
        for provider in PAID:
            self._path(provider).unlink(missing_ok=True)

    def block(self, provider: str, until: float) -> None:
        """A limit or failure ended a call. Without a known reset, the provider is out for this run."""
        if until == float("inf"):
            self.refresh()  # Codex names its reset only here
            until = max([w["resets"] for w in self.windows(provider) if w["used"] >= 100 and w["resets"]],
                        default=until)
        self.blocked[provider] = max(until, time.time() + 300)  # never retry in a tight loop

    def windows(self, provider: str) -> list[dict]:
        now = time.time()
        return [{**w, "used": 0, "resets": 0} if w["resets"] and w["resets"] <= now else w
                for w in self.snapshot(provider).get("windows", [])]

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
        times += [self.opens(w, need) for w in self.windows(provider)]
        return max(times) if max(times) > time.time() else 0

    def expiring_at(self, provider: str) -> float:
        """0 if more of the week's capacity is left than time until its reset, not counting what is kept of the
        reserve. Otherwise when that will be so if nothing else is used, or infinity if the weekly limit is not known."""
        now, week = time.time(), WEEK * 60
        for w in self.snapshot(provider).get("windows", []):
            if w["minutes"] == WEEK and w["resets"]:
                passed = max(0, (now - w["resets"]) // week + 1)  # an old snapshot: the weeks since are not used yet
                left, reserve = 100 - (0 if passed else w["used"]), self.cfg.reserve
                part = max((left - reserve) / 100, 0)  # of the week; on the last day the reserve shrinks with it
                part = part if part * week >= DAY else left / (100 + reserve * week / DAY)
                at = w["resets"] + passed * week - part * week
                return at if at > now else 0
        return float("inf")

    def spare(self, provider: str) -> float:
        """Capacity left compared to the time left. Above 1, some of it would expire unused."""
        scores = [1.0]  # nothing known: neutral
        if windows := self.windows(provider):
            scores = [(100 - w["used"]) / 100 / min(1, max(0.02, (w["resets"] - time.time()) / 60 / w["minutes"]))
                      if w["resets"] else 1.0 for w in windows]
        return min(scores)

    def times(self, authors: set[str], effort: str | None = None) -> dict[tuple[str, str], float]:
        """Every possible implementer and reviewer, and when they may start: 0 for now."""
        writers, reviewers = roles(self.cfg, self.data)
        pairs: list[tuple[str, str]] = []
        for first, second in ((writers, reviewers), (reviewers, writers)):  # swapped only if necessary
            pairs = pairs or [(w, r) for w in first for r in second if self.cfg.can_review(r, {w, *authors})]
        if self.only_spare:
            return {p: float("inf") if {*p} & {*PAID} else
                    max(self.expiring_at(p[0]), *self.waits(p, effort).values())
                    for p in pairs}
        return {pair: max(self.waits(pair, effort).values()) for pair in pairs}

    def pick(self, authors: set[str], effort: str | None = None) -> tuple[str, str] | None:
        """Implementer and reviewer for one item, or None if nobody independent is left to review.

        `authors` already worked on the branch. They review it only with their other `review_model`, and only if
        no other subscription is free. Subscriptions come before a local model, and that
        comes before paid models. The subscription with the most spare capacity implements, because that needs far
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
                       "at": self.snapshot(name).get("at")} for name in self.cfg.providers()}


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
        raise ValueError(f"To review its own work, {reviewer} needs a second model for reviews. Choose it first.")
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
