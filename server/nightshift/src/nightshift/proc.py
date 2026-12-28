"""Bounded subprocesses, the environment agents and tests receive, and redaction."""
from __future__ import annotations

import os
import re
import shutil
import signal
import subprocess
import tempfile
import threading
import time
from dataclasses import dataclass
from pathlib import Path

ALLOWED = {
    "PATH", "HOME", "USER", "LOGNAME", "SHELL", "LANG", "LANGUAGE", "TZ", "TERM", "TMPDIR",
    "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "http_proxy", "https_proxy", "no_proxy",
    "SSL_CERT_FILE", "SSL_CERT_DIR", "REQUESTS_CA_BUNDLE", "NODE_EXTRA_CA_CERTS",
    "CODEX_HOME", "CLAUDE_CONFIG_DIR", "JAVA_HOME", "ANDROID_HOME", "ANDROID_SDK_ROOT",
    "PLAYWRIGHT_BROWSERS_PATH",
}
FORBIDDEN = {"GH_TOKEN", "GITHUB_TOKEN", "GH_ENTERPRISE_TOKEN", "GITHUB_ENTERPRISE_TOKEN", "SSH_AUTH_SOCK"}
SECRETS = [re.compile(p) for p in (
    r"\bgh[pousr]_[A-Za-z0-9]{20,}\b",
    r"\bgithub_pat_[A-Za-z0-9_]{20,}\b",
    r"\bsk-[A-Za-z0-9_\-]{20,}",
    r"\bAKIA[0-9A-Z]{16}\b",
    r"-----BEGIN [A-Z ]*PRIVATE KEY-----",
)]

here = threading.local()  # `stop`: an event that ends what this thread runs, like the signal does in the main thread

class LowSpace(RuntimeError):
    pass

def require_space(*folders: Path) -> None:
    for folder in (Path(tempfile.gettempdir()), *folders):
        existing = folder
        while not existing.exists():
            existing = existing.parent
        if (free := shutil.disk_usage(existing).free) < 1024**3:
            raise LowSpace(f"Too little disk space in {folder}: {free / 1024**2:.0f} MiB left (need 1024 MiB).")

@dataclass
class Result:
    code: int
    out: str
    err: str = ""
    timed_out: bool = False

    @property
    def ok(self) -> bool:
        return self.code == 0 and not self.timed_out

def run(argv: list[str], *, cwd: Path | None = None, env: dict | None = None,
        stdin: str = "", timeout: float = 120) -> Result:
    """Run without a shell. The whole process group ends with the command or the timeout.

    Output goes to files instead of pipes, so a surviving grandchild cannot keep us waiting.
    """
    tmp = (env or {}).get("TMPDIR")
    with tempfile.TemporaryFile(dir=tmp) as inp, tempfile.TemporaryFile(dir=tmp) as out, tempfile.TemporaryFile(dir=tmp) as err:
        inp.write(stdin.encode())
        inp.seek(0)
        try:
            process = subprocess.Popen(argv, cwd=cwd, env=env, stdin=inp, stdout=out, stderr=err,
                                       start_new_session=True)
        except OSError as exc:
            return Result(127, "", f"cannot start {argv[0]}: {exc.strerror}")
        timed_out = False
        try:
            _wait(process, timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            _signal(process.pid, signal.SIGTERM)
            time.sleep(0.5)
        finally:
            _signal(process.pid, signal.SIGKILL)
            process.wait()
        texts = []
        for stream in (out, err):
            stream.seek(0)
            texts.append(stream.read().decode(errors="replace"))
        return Result(process.returncode, *texts, timed_out)

def _wait(process: subprocess.Popen, timeout: float) -> None:
    end = time.monotonic() + timeout
    while stop := getattr(here, "stop", None):
        if stop.is_set():
            here.stop = None  # saving the work must still be possible
            raise KeyboardInterrupt
        try:
            process.wait(min(0.5, timeout))
            return
        except subprocess.TimeoutExpired:
            if time.monotonic() >= end:
                raise
    process.wait(timeout)

def _signal(group: int, sig: int) -> None:
    try:
        os.killpg(group, sig)
    except (ProcessLookupError, PermissionError):
        pass

def killed_for_memory() -> int:
    """How many processes of this run Linux has ended for lack of memory. 0 if the system does not tell."""
    try:
        group = re.search(r"^0::(.+)$", Path("/proc/self/cgroup").read_text(), re.M)[1]
        return int(re.search(r"^oom_kill (\d+)$", Path(f"/sys/fs/cgroup{group}/memory.events").read_text(), re.M)[1])
    except (OSError, TypeError):
        return 0

def child_env(empty_dir: Path, extra: tuple[str, ...] = ()) -> dict[str, str]:
    """Environment for agents and repository commands: no GitHub login, no SSH agent, Git settings of their own."""
    env = {k: v for k, v in os.environ.items()
           if k not in FORBIDDEN and (k in ALLOWED or k in extra or k.startswith(("LC_", "XDG_")))}
    sdk = Path.home() / "Android/Sdk"  # a fresh worktree has no local.properties
    if "ANDROID_HOME" not in env and "ANDROID_SDK_ROOT" not in env and sdk.is_dir():
        env["ANDROID_HOME"] = str(sdk)
    env.update(GH_CONFIG_DIR=str(empty_dir), GIT_CONFIG_GLOBAL=str(empty_dir / "gitconfig"), GIT_TERMINAL_PROMPT="0",
               GIT_AUTHOR_NAME="nightshift", GIT_AUTHOR_EMAIL="nightshift@localhost",
               GIT_COMMITTER_NAME="nightshift", GIT_COMMITTER_EMAIL="nightshift@localhost")
    return env

def has_secret(text: str) -> bool:
    return any(p.search(text) for p in SECRETS)

def redact(text: str) -> str:
    """For logs and GitHub: no secrets, and no path that names the account on this machine."""
    text = text.replace(f"{Path.home()}/", "~/")
    for pattern in SECRETS:
        text = pattern.sub("[REDACTED]", text)
    return text

def tail(text: str, limit: int = 6000) -> str:
    return text if len(text) <= limit else "[...]\n" + text[-limit:]
