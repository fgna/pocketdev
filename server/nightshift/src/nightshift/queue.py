"""One GitHub-backed order for the board and worker. Labels still decide membership."""
from __future__ import annotations

import hashlib
import json

from nightshift.github import GitHubError, has_label


def pending(cfg, gh, problem, read=None) -> tuple[str, list[tuple], list[tuple[str, dict]]]:
    """The revision, the whole order and the queued items in it. A repository that cannot be read keeps its places. If
    the order itself cannot be read or saved, work goes on without it. `problem` hears of both."""
    if not cfg.repos:
        return "", [], []
    home, found, missing = next(iter(cfg.repos)), [], set()
    for slug in cfg.repos:
        try:
            items = read(slug) if read else gh.queue(slug, cfg.label)
            found += [(slug, i) for i in sorted(items, key=lambda i: (not i.get("pull_request"), i["number"]))]
        except GitHubError as exc:
            missing.add(slug)
            problem(slug, exc)
    # Preserve the old priority on first use; subsequently unseen labels join at the bottom.
    found.sort(key=lambda pair: not has_label(pair[1], f"{cfg.label}-next"))
    entries, order, revision = {(slug, item["number"]): (slug, item) for slug, item in found}, [], ""
    try:
        revision, saved = gh.read_order(home)
        order = [key for key in map(tuple, saved) if key in entries or key[0] in missing]
        order += [key for key in entries if key not in order]
        if [list(key) for key in order] != saved:
            revision = gh.write_order(home, revision, order)
    except GitHubError as exc:
        problem(home, exc)
    order = order or list(entries)
    return revision, order, [entries[key] for key in order if key in entries]


def token(revision: str, keys: list[tuple]) -> str:
    return hashlib.sha256(json.dumps([revision, keys]).encode()).hexdigest()
