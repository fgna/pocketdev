"""One GitHub-backed order for the board and worker. Labels still decide membership."""
from __future__ import annotations

import hashlib
import json

from nightshift.github import has_label


def pending(cfg, gh) -> tuple[str, list[tuple[str, dict]]]:
    if not cfg.repos:
        return "", []
    home = next(iter(cfg.repos))
    revision, saved = gh.read_order(home)
    found = [(slug, item) for slug in cfg.repos for item in gh.queue(slug, cfg.label)]
    # Preserve the old priority on first use; subsequently unseen labels join at the bottom.
    found.sort(key=lambda pair: not has_label(pair[1], f"{cfg.label}-next"))
    entries = {(slug, item["number"]): (slug, item) for slug, item in found}
    order = [tuple(key) for key in saved if tuple(key) in entries]
    order += [key for key in entries if key not in order]
    if [list(key) for key in order] != saved:
        revision = gh.write_order(home, revision, order)
    return revision, [entries[key] for key in order]


def token(revision: str, keys: list[tuple]) -> str:
    return hashlib.sha256(json.dumps([revision, keys]).encode()).hexdigest()
