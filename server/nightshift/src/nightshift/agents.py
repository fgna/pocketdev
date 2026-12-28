"""Claude Code, Codex and models that run through opencode as writing agent or read-only reviewer."""
from __future__ import annotations

import json
import os
import re
import sys
import tempfile
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path

from nightshift import proc
from nightshift.config import OPENCODE, ProviderConfig, RepoConfig

# Hidden from Claude's file tools and from its sandboxed commands.
CREDENTIALS = ("~/.ssh", "~/.gnupg", "~/.config/gh", "~/.config/nightshift", "~/.git-credentials", "~/.netrc",
               "~/.aws", "~/.azure", "~/.config/gcloud", "~/.kube", "~/.docker", "~/.npmrc", "~/.pypirc",
               "~/.claude/.credentials.json", "~/.codex", "~/.local/share/opencode", "~/.gradle/gradle.properties")
UNAVAILABLE = ("usage limit", "session limit", "weekly limit", "quota exceeded", "rate limit", "insufficient_quota",
               "credit balance is too low", "insufficient credits", "requires more credits", "model not found",
               "cannot start ", "sandbox")
LOGIN = ("invalid api key", "no auth credentials", "not logged in", "please run /login", "authentication_error",
         "oauth token", "oauth session", "failed to authenticate", "401 unauthorized")

def sandbox_problem(cfg) -> str:
    """Claude's sandbox opens a namespace inside that of bwrap, which a host may refuse. Trying it costs no quota."""
    if not sys.platform.startswith("linux") or "claude" not in cfg.implementer:
        return ""
    result = proc.run(["bwrap", "--ro-bind", "/", "/", "--dev", "/dev", "--proc", "/proc", "--unshare-pid",
                       "unshare", "--user", "--map-root-user", "true"], timeout=20)
    return "" if result.ok else f"Claude cannot run commands in its sandbox here: {result.err.strip()[-200:]}"

class Unavailable(RuntimeError):
    """Quota, login or installation: nothing about the item, which stays queued.
    `provider` waits until `until` (None: this whole run). Without a provider, no agents are free before `until`.
    """

    def __init__(self, reason: str, provider: str = "", until: float | None = float("inf")):
        super().__init__(reason)
        self.provider, self.until = provider, until

class AgentError(RuntimeError):
    pass

@dataclass
class Agent:
    name: str
    settings: ProviderConfig
    repo: RepoConfig
    env: dict[str, str]
    timeout: float
    learn: Callable = field(default=lambda provider, windows, usd: None)
    blocked: bool = False  # the last call could not run a single command
    session: str = ""  # of the last call, to continue it; empty if the agent cannot do that
    tokens: int | None = None  # of the last call without cached input; Codex counts its whole session

    def argv(self, tree: Path, write: bool, answer: Path, resume: str = "") -> list[str]:
        model = ["--model", self.settings.model] if self.settings.model else []
        roots = [str(Path(p).expanduser()) for p in self.repo.agent_write]
        if self.name == "codex":
            argv = ["codex", "exec", "--sandbox", "workspace-write" if write else "read-only", "--cd", str(tree),
                    "--color", "never", "--output-last-message", str(answer), *model]
            if write and roots:
                argv += ["-c", f"sandbox_workspace_write.writable_roots={json.dumps(roots)}"]
            # The filter allows local connections, which Gradle needs, and these hosts. Without it, all would be open.
            if write and self.repo.agent_domains and "network_proxy" in proc.run(["codex", "features", "list"]).out:
                hosts = ", ".join(f'{json.dumps(host)} = "allow"' for host in self.repo.agent_domains)
                argv += ["-c", "sandbox_workspace_write.network_access=true",
                         "-c", f"features.network_proxy={{enabled = true, domains = {{{hosts}}}}}"]
            return [*argv, *self.settings.args, *(["resume", resume] if resume else []), "-"]
        if self.name in OPENCODE:
            name = self.settings.model
            if self.name == "local" and self.settings.llama_url:
                name = f"llamacpp/{name}"
            if self.name == "openrouter":
                name = f"openrouter/{name.removeprefix('openrouter/')}"
            # A fixed title: opencode would otherwise pay a second model to invent one.
            return ["opencode", "--print-logs", "--log-level", "ERROR", "run", "--format", "json",
                    "--agent", "build", "--title", "nightshift", "--dir", str(tree),
                    "--model", name, *self.settings.args]
        settings = {
            "permissions": {"deny": [f"Read({p}{suffix})" for p in CREDENTIALS for suffix in ("", "/**")]},
            "sandbox": {
                "enabled": True, "failIfUnavailable": True, "autoAllowBashIfSandboxed": True,
                "allowUnsandboxedCommands": False,
                "filesystem": {"denyRead": list(CREDENTIALS), "allowWrite": roots},
                "network": {"allowedDomains": self.repo.agent_domains, "strictAllowlist": True},
            },
        }
        # Project settings are not loaded: a branch must not bring its own hooks or MCP servers.
        argv = ["claude", "-p", "--output-format", "stream-json", "--verbose",
                "--setting-sources", "user", "--strict-mcp-config",
                "--tools", "Bash,Read,Edit,Write,Grep,Glob" if write else "Read,Grep,Glob",
                "--permission-mode", "acceptEdits" if write else "dontAsk"]
        if write:
            argv += ["--allowedTools", "Bash"]
            argv += ["--settings", json.dumps(settings)]
        else:
            argv += ["--settings", json.dumps({"permissions": settings["permissions"]})]
        return [*argv, *model, *(["--resume", resume] if resume else []), *self.settings.args]

    def environment(self, write: bool) -> dict[str, str]:
        if self.name not in OPENCODE:
            return self.env
        # opencode has no sandbox, so the model gets no shell and no network, only files in the worktree.
        rules = {"*": "deny", "read": "allow", "glob": "allow", "grep": "allow", "list": "allow",
                 "external_directory": "deny", **({"edit": "allow"} if write else {})}
        config = {"autoupdate": False, "share": "disabled", "permission": rules,
                  "agent": {"build": {"permission": rules}}}
        key = {k: v for k, v in os.environ.items() if k == "OPENROUTER_API_KEY" and self.name == "openrouter"}
        if self.name == "local" and self.settings.llama_url:
            alias = self.settings.model
            config.update(enabled_providers=["llamacpp"], small_model=f"llamacpp/{alias}",
                          provider={"llamacpp": {"npm": "@ai-sdk/openai-compatible", "name": "llama.cpp",
                                    "options": {"baseURL": self.settings.llama_url},
                                    "models": {alias: {"name": alias, "tool_call": True}}}})
            key = {"NO_PROXY": "127.0.0.1", "no_proxy": "127.0.0.1", "OPENCODE_DISABLE_MODELS_FETCH": "1"}
        return {**self.env, **key, "OPENCODE_CONFIG_CONTENT": json.dumps(config),
                "OPENCODE_PERMISSION": json.dumps(rules),
                "OPENCODE_DISABLE_PROJECT_CONFIG": "1", "OPENCODE_DISABLE_AUTOUPDATE": "1"}

    def run(self, prompt: str, tree: Path, *, write: bool, log: Path, resume: str = "") -> str:
        """Return the final message. `resume` continues this earlier session.
        A writer that times out returns too: its edits may be complete."""
        with tempfile.TemporaryDirectory(dir=self.env.get("TMPDIR")) as tmp:
            answer = Path(tmp) / "answer"
            result = proc.run(self.argv(tree, write, answer, resume), cwd=tree, env=self.environment(write), stdin=prompt,
                              timeout=self.timeout)
            seen = Seen(failed=not result.ok)
            if self.name == "codex":
                seen.text = answer.read_text(errors="replace") if answer.exists() else ""
                if header := re.search(r"^session id: ([\w-]+)$", result.err, re.M):
                    seen.session = header[1]
                if used := re.findall(r"^tokens used:?\s+([\d.,]+)$", result.err, re.M):
                    seen.tokens = int(re.sub(r"\D", "", used[-1]))
            else:
                (read_claude if self.name == "claude" else read_opencode)(events(result.out), seen)
            if seen.failed or not result.ok:
                proc.require_space(Path(tmp), tree, log.parent)
            log.write_text(proc.redact(f"exit {result.code} timeout {result.timed_out}\n{result.out}\n{result.err}"))
        self.blocked, self.session, self.tokens = seen.blocked, seen.session, seen.tokens
        self.learn(self.name, seen.windows, seen.usd)
        if self.name == "local" and self.settings.llama_url and (seen.failed or not result.ok):
            raise AgentError(f"Local OpenCode ended unexpectedly (exit code {result.code}). Run nightshift check-local to check llama.cpp and the model.")
        if result.timed_out:
            if write:
                return "The agent reached its time limit."
            raise AgentError(f"{self.name} did not finish within {self.timeout / 60:.0f} minutes")
        if seen.failed or not result.ok:
            errors = re.findall(r"^ERROR: (.+)$", result.err, re.M)  # earlier errors may quote the repository
            if self.name == "codex" and errors and re.search(
                    r"model_not_found|model_not_in_accessible_catalog|model is not supported", errors[-1], re.I):
                raise Unavailable(f"{self.name}: model {self.settings.model or '(default)'} was refused. "
                                  "Choose another under More → Nightshift.", self.name, None)
            detail = re.split(r"^ERROR: ", result.err, flags=re.M)[-1].strip() if errors else (
                seen.text.strip() if self.name != "codex" else "")
            detail = re.split(r"^Warning: no last agent message.*", detail, flags=re.M)[0].strip()
            detail = detail or "\n".join(line for line in result.err.splitlines()
                                       if line.lower().startswith((*LOGIN, *UNAVAILABLE[:-1], "you've hit ", "sandbox:")))
            if "ProviderModelNotFoundError" in result.err:  # opencode says this without a login, too
                raise Unavailable(f"{self.name}: no login, or unknown model {self.settings.model}", self.name)
            login = "Login missing or expired. " if any(marker in detail.lower() for marker in LOGIN) else ""
            if login or seen.until or any(marker in detail.lower() for marker in UNAVAILABLE):
                raise Unavailable(f"{self.name}: {login}{proc.tail(proc.redact(detail), 600)}", self.name, seen.until or float("inf"))
            raise AgentError(f"{self.name} failed: {proc.tail(proc.redact(detail), 600)}" if detail else
                             f"{self.name} ended unexpectedly (exit code {result.code})")
        return seen.text.strip()

@dataclass
class Seen:
    """What the output of one call says."""
    failed: bool
    text: str = ""
    windows: list[dict] = field(default_factory=list)
    until: float = 0  # when a limit that was hit resets
    usd: float = 0
    blocked: bool = False
    session: str = ""
    tokens: int | None = None

NAMES = {300: "5 h", 10080: "week"}

def window(minutes: int, used: float, resets: float | None) -> dict:
    return {"name": NAMES.get(minutes, f"{minutes} min"), "minutes": minutes, "used": round(used, 1),
            "resets": resets or 0}

def events(output: str) -> list[dict]:
    found = []
    for line in output.splitlines():
        try:
            found.append(json.loads(line))
        except json.JSONDecodeError:
            continue
    return [e for e in found if isinstance(e, dict)]

def read_claude(lines: list[dict], seen: Seen) -> None:
    result: dict = {}
    commands, refused = set(), []
    for event in lines:
        seen.session = str(event.get("session_id") or seen.session)
        content = msg.get("content") if isinstance(msg := event.get("message"), dict) else None
        parts = content if isinstance(content, list) else []
        for part in (p for p in parts if isinstance(p, dict)):
            if part.get("type") == "tool_use" and part.get("name") == "Bash":
                commands.add(part.get("id"))
            elif part.get("type") == "tool_result" and part.get("tool_use_id") in commands:
                answer = json.dumps(part.get("content"))
                refused.append("apply-seccomp:" in answer or "bwrap:" in answer)
        if event.get("type") == "rate_limit_event":
            info = event.get("rate_limit_info") or {}
            windows = info.get("unifiedWindows") or {}
            seen.windows = [
                window(minutes, 100 * (windows[key].get("utilization") or 0), windows[key].get("resetsAt"))
                for key, minutes in (("five_hour", 300), ("seven_day", 10080)) if windows.get(key)] or seen.windows
            seen.until = info.get("resetsAt") or 0 if info.get("status") == "rejected" else 0
        elif event.get("type") == "result":
            result = event
    seen.blocked = bool(refused) and all(refused)
    seen.text = str(result.get("result") or result.get("errors") or "")
    seen.failed = not result or bool(result.get("is_error"))
    if usage := result.get("usage"):
        seen.tokens = sum(usage.get(f"{n}_tokens") or 0 for n in ("input", "cache_creation_input", "output"))

def read_opencode(lines: list[dict], seen: Seen) -> None:
    for event in lines:
        part = event.get("part") or {}
        if event.get("type") == "text":
            seen.text = str(part.get("text") or "")
        elif event.get("type") == "step_finish":
            seen.usd += part.get("cost") or 0
        elif event.get("type") == "error":
            seen.text, seen.failed = json.dumps(event.get("error")), True

@dataclass
class Verdict:
    approved: bool
    findings: list[str]
    notes: list[str] = field(default_factory=list)

def parse_verdict(text: str) -> Verdict | None:
    """The last JSON object with a valid verdict, or None. Contradictions are not an approval."""
    decoder, found = json.JSONDecoder(), None
    position = text.find("{")
    while position != -1:
        try:
            data, end = decoder.raw_decode(text, position)
        except json.JSONDecodeError:
            position = text.find("{", position + 1)
            continue
        if isinstance(data, dict) and data.get("verdict") in ("approve", "request_changes"):
            found = data
        position = text.find("{", end)
    if not found or not isinstance(found.get("findings", []), list):
        return None
    findings = [str(f).strip() for f in found.get("findings", []) if str(f).strip()]
    if (found["verdict"] == "approve") == bool(findings):
        return None
    notes = found.get("notes")
    return Verdict(not findings, findings, [str(n)[:300] for n in notes if n] if isinstance(notes, list) else [])
