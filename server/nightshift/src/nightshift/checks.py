"""Which tests fit a change. The rules are the repository's `.pocketdev/checks.json`, shared with PocketDev."""
from __future__ import annotations

import json
import re
from dataclasses import dataclass, field

from nightshift.proc import tail

FILE = ".pocketdev/checks.json"


@dataclass(frozen=True)
class Check:
    name: str
    command: str
    paths: tuple[str, ...] = ()  # empty: for every change
    required: bool = False


@dataclass
class Rules:
    checks: list[Check]
    setup: str = ""
    low_risk: list[str] = field(default_factory=list)
    risky: list[str] = field(default_factory=list)

    def fitting(self, files: list[str]) -> list[Check]:
        if not files or FILE in files or any(matches(p, f) for p in self.risky for f in files):
            return self.checks
        if all(any(matches(p, f) for p in self.low_risk) for f in files):
            return []
        return [c for c in self.checks if not c.paths or any(matches(p, f) for p in c.paths for f in files)]

    def text(self) -> str:
        return ", ".join(f"`{c.command}`" + f" (if {', '.join(c.paths)} changed)" * bool(c.paths) for c in self.checks)

    def scripts(self, files: list[str]) -> list[str]:
        """Those of these files that decide how a change is tested: the rules and the shell scripts they start."""
        words = {w.removeprefix("./") for c in self.checks for w in re.findall(r"[\w./-]+\.sh\b", c.command)}
        return [f for f in files if f == FILE or f in words]


FAILURE = re.compile(r"\bFAILED\b(?! \()|^\s*[✕✖✘×●]|^\s*(--- )?FAIL\b|^\s*ERROR\b|^\s*not ok\b")
# What differs from run to run: durations, line numbers, progress, counters and pytest's messages.
CHANGING = re.compile(r"\(?\b[\d.]+ ?(ms|[hms])\b( \d+ ?(ms|[ms])\b)*\)?|:\d+(:\d+)?|\[ *\d+%\]|"
                      r"(?<=not ok )\d+|(?<=[✕✖✘×●]) *\d+(?= )")


ERROR = re.compile(r"^e: |\berror\b", re.I)  # what compilers say


def failures(output: str, naming: re.Pattern = FAILURE) -> set[str]:
    """The lines with which test tools name what failed, in a form that is the same in every run."""
    lines = [re.sub(r"^(FAILED \S+) - .*", r"\1", line) for line in re.sub(r"\x1b\[[\d;]*m", "", output).splitlines()]
    return {" ".join(CHANGING.sub("", line).split())[:300] for line in lines if naming.search(line)}


PASSED = re.compile(r"\bPASSED\b|^\s*[✓✔√]|^\s*(--- )?PASS\b|^\s*ok\b|^> Task \S+( (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE))?$|^[.sx]+ *(\[ *\d+%\])?$")


def condensed(output: str, limit: int = 6000) -> str:
    """Test output for an agent: first what failed, then the end of the output without what passed."""
    lines = [line for line in re.sub(r"\x1b\[[\d;]*m", "", output).splitlines() if not PASSED.search(line)]
    text, named = "\n".join(lines), list(dict.fromkeys(line.strip()[:300] for line in lines if FAILURE.search(line)))
    if len(text) <= limit:
        return text
    first = "Failed:\n" + "\n".join(named[:40]) + "\n\n" if named else ""
    return first + tail(text, max(limit // 2, limit - len(first)))


def matches(pattern: str, path: str) -> bool:
    """`*` stays in a folder, `**` crosses folders, a pattern without `/` fits in any folder."""
    pattern = pattern.removeprefix("/") if "/" in pattern else "**/" + pattern
    if pattern.endswith("/"):
        pattern += "**"
    rules = {"**/": "(?:.*/)?", "**": ".*", "*": "[^/]*", "?": "[^/]"}
    parts = re.split(r"(\*\*/|\*\*|\*|\?)", pattern)
    return re.fullmatch("".join(rules.get(p) or re.escape(p) for p in parts), path, re.S) is not None


def parse(text: str) -> Rules:
    """Raise ValueError for anything not understood: a misspelled rule must not silently change what is tested."""
    def need(good: bool, problem: str) -> None:
        if not good:
            raise ValueError(problem)

    def known(table: object, *names: str) -> dict:
        need(isinstance(table, dict) and set(table) <= set(names), f"only {', '.join(names)} are known")
        for name, value in table.items():
            if name in ("paths", "lowRisk", "risky"):
                need(isinstance(value, list) and all(isinstance(v, str) and v for v in value), f"{name} is no list")
            elif name in ("setup", "id", "name", "command"):
                need(isinstance(value, str), f"{name} is no text")
            elif name in ("required", "quick"):
                need(isinstance(value, bool), f"{name} is no boolean")
        return table

    data = known(json.loads(text), "version", "setup", "checks", "lowRisk", "risky")
    need(data.get("version") == 1 and isinstance(data.get("checks"), list), "version 1 and checks are needed")
    entries = [known(e, "id", "name", "command", "required", "quick", "paths") for e in data["checks"]]
    need(all(e.get("id") and e.get("command", "").strip() for e in entries), "a check has no id or command")
    checks = [Check(e.get("name") or e["id"], e["command"], tuple(e.get("paths", ())), e.get("required", False)) for e in entries]
    need(0 < len(checks) == len({c.name for c in checks}), "checks need different names")
    return Rules(checks, data.get("setup", ""), data.get("lowRisk", []), data.get("risky", []))
