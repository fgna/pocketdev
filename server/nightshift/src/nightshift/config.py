"""One TOML file. Unknown keys are errors, so a typo never silently changes a run."""
from __future__ import annotations

import json
import os
import re
import tomllib
from dataclasses import dataclass, field, fields, replace
from pathlib import Path

from nightshift.proc import FORBIDDEN

PAID = ("openrouter",)  # billed per use, unlike the subscriptions
SUBSCRIPTIONS = ("claude", "codex")
OPENCODE = ("local", *PAID)  # models that run through opencode; each needs a model name
PROVIDERS = (*SUBSCRIPTIONS, *OPENCODE)
EFFORTS = ("instant", "medium", "high")  # labels `effort: …`, from the simplest task to the hardest
PROTECTED = (".github/workflows", "AGENTS.md", "CLAUDE.md", ".claude", ".codex", ".agents", ".mcp.json",
             "opencode.json", "opencode.jsonc", ".opencode", ".env", ".env.*")


class ConfigError(ValueError):
    pass


@dataclass
class RepoConfig:
    test: str
    setup: str = ""
    protected: list[str] = field(default_factory=list)  # added to PROTECTED
    authors: list[str] = field(default_factory=list)  # empty: owner, members and collaborators
    pass_env: list[str] = field(default_factory=list)
    agent_write: list[str] = field(default_factory=list)  # e.g. ~/.gradle
    agent_domains: list[str] = field(default_factory=list)  # hosts that its commands may reach
    merge: bool = True


SAME = "same"  # as review_model: no other model, also if `model` is the default without a name


@dataclass
class ProviderConfig:
    model: str = ""
    review_model: str = ""  # set: may review its own work, with this model or, for SAME, with `model`
    args: list[str] = field(default_factory=list)
    models: dict = field(default_factory=dict)  # effort -> model that writes

    def writes_with(self, effort: str, stronger: int = 0) -> str:
        """The model for a task of this effort. A missing effort is covered by the next higher one."""
        fitting = [self.models[e] for e in EFFORTS[EFFORTS.index(effort):] if e in self.models] if effort else []
        fitting = list(dict.fromkeys(fitting))
        return fitting[min(stronger, len(fitting) - 1)] if fitting else self.model


@dataclass
class LocalConfig(ProviderConfig):
    llama_url: str = ""  # OpenAI-compatible llama-server on the development host


@dataclass
class PaidConfig(ProviderConfig):
    max_usd: float = 5  # per run; no new item starts above it


@dataclass
class Config:
    repos: dict[str, RepoConfig]
    label: str = "nightshift"
    implementer: list[str] = field(default_factory=lambda: ["claude", "codex"])
    reviewer: list[str] = field(default_factory=lambda: ["codex", "claude"])
    reserve: int = 10  # percent of every subscription window left for your own work
    corrections: int = 2
    agent_minutes: int = 45
    test_minutes: int = 30
    merge_wait_minutes: int = 20
    max_hours: float = 7
    board_host: str = "127.0.0.1"
    board_port: int = 8790
    claude: ProviderConfig = field(default_factory=ProviderConfig)
    codex: ProviderConfig = field(default_factory=ProviderConfig)
    local: LocalConfig = field(default_factory=LocalConfig)
    openrouter: PaidConfig = field(default_factory=PaidConfig)

    def can_review(self, reviewer: str, worked: set[str]) -> bool:
        return reviewer not in worked or bool(getattr(self, reviewer).review_model)

    def providers(self) -> list[str]:
        """Everything that can be chosen."""
        return [name for name in PROVIDERS if name not in OPENCODE or getattr(self, name).model]


def _build(cls, table: object, where: str):
    if not isinstance(table, dict):
        raise ConfigError(f"{where} must be a table")
    known = {f.name: f for f in fields(cls)}
    if unknown := sorted(set(table) - set(known)):
        raise ConfigError(f"{where}: unknown setting {', '.join(unknown)}")
    kinds = {"str": str, "bool": bool, "int": int, "float": (int, float)}
    for key, value in table.items():
        kind = known[key].type
        if kind == "list[str]":
            good = isinstance(value, list) and all(isinstance(v, str) and v for v in value)
        elif kind in kinds:
            good = isinstance(value, kinds[kind]) and (kind == "bool" or not isinstance(value, bool))
            good = good and (kind not in ("int", "float") or value >= 0)
        else:
            continue
        if not good:
            raise ConfigError(f"{where}.{key} must be a {kind}")
    try:
        return cls(**table)
    except TypeError as exc:
        raise ConfigError(f"{where}: {exc}") from None


def path() -> Path:
    base = os.environ.get("XDG_CONFIG_HOME") or "~/.config"
    return Path(os.environ.get("NIGHTSHIFT_CONFIG") or f"{base}/nightshift/config.toml").expanduser()


def data_dir() -> Path:
    base = os.environ.get("XDG_DATA_HOME") or "~/.local/share"
    return Path(os.environ.get("NIGHTSHIFT_DATA") or f"{base}/nightshift").expanduser()


def stored(path: Path, default):
    """What the owner chose on the board, kept as JSON in the data folder."""
    try:
        return json.loads(path.read_text())
    except (OSError, ValueError):
        return default


def parse(text: str) -> Config:
    try:
        data = tomllib.loads(text)
    except tomllib.TOMLDecodeError as exc:
        raise ConfigError(f"invalid TOML: {exc}") from None
    repos = data.get("repos")
    if not isinstance(repos, dict) or not repos:
        raise ConfigError('add at least one repository, e.g. [repos."owner/name"] with test = "..."')
    data["repos"] = {}
    for slug, table in repos.items():
        if not re.fullmatch(r"[A-Za-z0-9-]+/(?!\.+$)[A-Za-z0-9._-]+", slug):
            raise ConfigError(f"repos.{slug!r} is not owner/name")
        repo = data["repos"][slug] = _build(RepoConfig, table, f"repos.{slug}")
        if not repo.test.strip():
            raise ConfigError(f"repos.{slug}.test must not be empty")
        if bad := set(repo.pass_env) & FORBIDDEN:
            raise ConfigError(f"repos.{slug}.pass_env must not include {', '.join(sorted(bad))}")
    for name in PROVIDERS:
        if name in data:
            cls = {"local": LocalConfig, "openrouter": PaidConfig}.get(name, ProviderConfig)
            data[name] = _build(cls, data[name], name)
    for role in ("implementer", "reviewer"):
        if isinstance(data.get(role), str):
            data[role] = [data[role]]
    config = _build(Config, data, "config")
    if unknown := {*config.implementer, *config.reviewer} - set(config.providers()):
        raise ConfigError(f"implementer and reviewer: {', '.join(sorted(unknown))} is unknown or has no model")
    if config.reserve >= 100:
        raise ConfigError("reserve must be below 100")
    return check_models(config)


def check_models(config: Config) -> Config:
    for name in PROVIDERS:
        settings = getattr(config, name)
        if not isinstance(settings.models, dict) or not all(
                e in EFFORTS and isinstance(m, str) and m for e, m in settings.models.items()):
            raise ConfigError(f"{name}.models needs a model name for {', '.join(EFFORTS)}")
    local = config.local
    if local.llama_url:
        match = re.fullmatch(r"http://127[.]0[.]0[.]1:([1-9][0-9]{0,4})/v1", local.llama_url)
        if not match or int(match[1]) > 65535:
            raise ConfigError("local.llama_url must be http://127.0.0.1:PORT/v1 on the development server")
        if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,127}", local.model) or local.args or local.models or local.review_model:
            raise ConfigError("For llama.cpp use one local.model matching the server alias, without extra arguments or models")
    if not any(config.can_review(r, {w}) for w in config.implementer for r in config.reviewer):
        raise ConfigError("the reviewer must be able to differ from the implementer")
    return config


def merges(slug: str, before: bool) -> bool:
    """What the file says now, because the owner can change it during a run."""
    try:
        return parse(path().read_text()).repos[slug].merge
    except (OSError, KeyError, ConfigError):
        return before


def load() -> Config:
    try:
        config = parse(path().read_text())
        models = stored(data_dir() / "models.json", {})
        return check_models(replace(config, **{n: replace(getattr(config, n), **m) for n, m in models.items()}))
    except FileNotFoundError:
        raise ConfigError(f"no configuration at {path()}") from None
