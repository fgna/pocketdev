"""Start and stop runs from the board, and the optional starts at night or with spare capacity."""
from __future__ import annotations

import fcntl
import json
import re
import sys
import threading
import time
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path

from nightshift import proc
from nightshift.config import stored

UNIT = "nightshift"
PAUSE = 12 * 3600  # after the owner stopped a run


@contextmanager
def run_state(data: Path):
    """Serialize owner requests with item claims, including the overlapping writer's claim."""
    data.mkdir(parents=True, exist_ok=True)
    with (data / "run-control-lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        state = stored(data / "run-control.json", {})
        before = state.copy()
        yield state
        if state != before:
            (data / "run-control.json").write_text(json.dumps(state))


def stop_after(data: Path, run_id: str, wanted: bool) -> None:
    with run_state(data) as state:
        if not run_active(data) or not run_id or state.get("id") != run_id or state.get("ending"):
            raise ValueError("This run has ended. Refresh the board.")
        state["stop_after_pr"] = wanted


def stopping(data: Path) -> bool:
    with run_state(data) as state:
        return state.get("stop_after_pr", False)


def run_active(data: Path) -> bool:
    try:
        with (data / "lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return False
    except BlockingIOError:
        return True
    except FileNotFoundError:
        return False


def start(data: Path, *options: str) -> None:
    """A unit of its own, so a run survives a restart of the board. The login shell finds the agents.

    KillMode=mixed: only Nightshift gets the stop signal, so it can save the work and end the agent itself.
    OOMPolicy=continue: a test that is killed for lack of memory does not end the run.
    """
    if run_active(data):
        raise ValueError("A run is already active.")
    result = proc.run(["systemd-run", "--user", "--collect", f"--unit={UNIT}",
                       "--property=KillMode=mixed", "--property=OOMPolicy=continue", "bash", "-lc",
                       'exec "$0" "$@"', sys.executable, str(Path(__file__).parent), "run", *options], timeout=20)
    if not result.ok:
        raise ValueError(f"The run could not be started: {(result.err or result.out).strip()[-200:]}")


def stop(data: Path) -> None:
    if not run_active(data):
        raise ValueError("No run is active.")
    result = proc.run(["systemctl", "--user", "stop", "--no-block", UNIT], timeout=20)
    if not result.ok:
        raise ValueError("This run was not started from the board. Stop it where it was started.")
    set_spare(data, spare(data)["on"], PAUSE)  # the owner wants quiet, not the next run in an hour


def spare(data: Path) -> dict:
    """Whether runs start by themselves with capacity that would expire, and not before which time."""
    return stored(data / "spare.json", {"on": False, "after": 0})


def set_spare(data: Path, on: bool, pause: float = 0) -> None:
    (data / "spare.json").write_text(json.dumps({"on": on, "after": time.time() + pause if pause else 0}))


def nightly(data: Path) -> str:
    """The daily start time as HH:MM, or an empty string."""
    return str(stored(data / "nightly.json", ""))


def set_nightly(data: Path, at: str) -> None:
    if at and not re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", at):
        raise ValueError("The time must look like 23:00.")
    (data / "nightly.json").write_text(json.dumps(at))


def watch_clock(data: Path, start_spare=lambda: None) -> threading.Thread:
    """Start one run at the chosen minute. A time missed while the host was off is skipped.
    `start_spare` may start one in between."""
    def loop() -> None:
        done = ""
        while True:
            now = datetime.now()
            if f"{now:%H:%M}" == nightly(data) and done != f"{now:%F}":
                done = f"{now:%F}"
                try:
                    start(data)
                except ValueError as exc:
                    print(f"Nightly run: {exc}", flush=True)
            start_spare()
            time.sleep(20)

    thread = threading.Thread(target=loop, daemon=True)
    thread.start()
    return thread
