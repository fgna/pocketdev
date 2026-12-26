"""One line per event in runs.jsonl, for the report and the board."""
from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path


def record(data: Path, slug: str, entry: dict, outcome: str, **more) -> None:
    line = {"at": datetime.now(timezone.utc).isoformat(timespec="seconds"), "repo": slug,
            "number": entry["number"], "outcome": outcome, **more}
    with (data / "runs.jsonl").open("a") as handle:
        handle.write(json.dumps(line) + "\n")


def records(data: Path) -> list[dict]:
    path = data / "runs.jsonl"
    return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []


def share(row: dict) -> float | None:
    """About how much of the implementer's weekly limit an item took, if that is known."""
    return (row.get("used") or {}).get(row.get("implementer"))


def results(rows) -> dict[str, list[dict]]:
    """What the last attempts of all items came to, for the report and the board."""
    models, weeks, repos = {}, {}, {}
    for row in rows:
        if row.get("implementer") and "used" in row:
            models.setdefault((row["implementer"], row["model"], row["effort"]), []).append(row)
        if "corrections" in row and row["outcome"] in ("merged", "stopped"):
            weeks.setdefault((datetime.fromisoformat(row["at"]).strftime("%G week %V"),), []).append(row)
            repos.setdefault((row["repo"],), []).append(row)
    def summary(names: tuple, group: dict) -> list[dict]:
        found = []
        for key, items in sorted(group.items()):
            known = [share(r) for r in items if share(r) is not None]
            found.append({**dict(zip(names, key)), "items": len(items),
                          "merged": sum(r["outcome"] == "merged" for r in items),
                          "corrections": round(sum(r["corrections"] for r in items) / len(items), 1),
                          "used": round(sum(known) / len(known), 1) if known else None})
        return found
    return {"models": summary(("agent", "model", "effort"), models),
            "weeks": summary(("week",), weeks), "repos": summary(("repo",), repos)}
