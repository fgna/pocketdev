"""Install Nightshift or bring it up to date. PocketDev sends the files through standard input; from a checkout, name the
folder that contains the package: python3 setup/nightshift-setup/install.py src

Every version gets a folder of its own. The command and the board only change to it after it has proven that it works,
and change back if the board does not answer. Settings, queue and results are somewhere else and stay as they are.
"""
import fcntl
import hashlib
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from shlex import quote

HOME = Path.home()
PROGRAMS = HOME / ".local/lib/nightshift"
COMMAND = HOME / ".local/bin/nightshift"
BOARD = "nightshift-board"
UNIT = Path(os.environ.get("XDG_CONFIG_HOME") or HOME / ".config") / "systemd/user" / (BOARD + ".service")
SERVICE = """[Unit]
Description=Nightshift board

[Service]
ExecStart=/bin/bash -lc 'exec "$HOME/.local/bin/nightshift" board'
Restart=on-failure
RestartSec=10

[Install]
WantedBy=default.target
"""


class Problem(Exception):
    pass


def fingerprint(files):
    lines = ["{}:{}\n".format(name, hashlib.sha256(text.encode()).hexdigest()) for name, text in sorted(files.items())]
    return hashlib.sha256("".join(lines).encode()).hexdigest()[:12]


def received():
    if len(sys.argv) > 1:
        root = Path(sys.argv[1])
        return {str(p.relative_to(root)): p.read_text() for p in root.glob("nightshift/*") if p.suffix in (".py", ".html")}
    try:
        sent = json.loads(sys.stdin.readline())  # one line, because the connection stays open
        files, version = sent["files"], sent["version"]
    except (ValueError, KeyError, TypeError):
        raise Problem("The files did not arrive completely. Try again.")
    if fingerprint(files) != version:
        raise Problem("The files were changed on the way. Try again.")
    if any(not name.startswith("nightshift/") or ".." in name for name in files):
        raise Problem("The files are not those of Nightshift.")
    return files


def run(*command, **options):
    return subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          universal_newlines=True, timeout=60, **options)


def last_line(result):
    return (result.stdout.strip().splitlines() or ["no message"])[-1]


def replace(path, text, mode):
    path.parent.mkdir(parents=True, exist_ok=True)
    new = path.with_name(path.name + ".new")
    new.write_text(text)
    new.chmod(mode)
    os.replace(str(new), str(path))


def remember(path):
    """A function that brings back what is there now, be it a file, a link or nothing."""
    link = os.readlink(str(path)) if path.is_symlink() else None
    text = path.read_text() if link is None and path.exists() else None

    def restore():
        if text is not None:
            replace(path, text, 0o755 if path == COMMAND else 0o644)
        elif path.is_symlink() or path.exists():
            path.unlink()
        if link is not None:
            path.symlink_to(link)
    return restore


def restart():
    """Starts the board and waits until it answers. Returns the problem, if there is one."""
    for command in (["daemon-reload"], ["enable", BOARD], ["restart", BOARD]):
        result = run("systemctl", "--user", *command)
        if result.returncode:
            return last_line(result)
    answer = run(str(COMMAND), "board", "--url")
    if answer.returncode:
        return last_line(answer)
    # Its own address needs no proxy.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for _ in range(20):
        try:
            opener.open(last_line(answer).partition("#")[0], timeout=2).close()
            return None
        except (OSError, urllib.error.URLError):
            time.sleep(0.5)
    return last_line(run("journalctl", "--user", "-u", BOARD, "-n", "3", "--no-pager", "-o", "cat"))


def advice(configured):
    """What is missing on the server, each with the next step. A login shell finds the same tools as a run."""
    def there(command):
        return run("bash", "-lc", command).returncode == 0

    if not there("command -v git"):
        yield "Git is missing. Install it, for example with: sudo apt install git"
    if not there("command -v gh"):
        yield "The GitHub command line tool is missing. Install gh, then run: gh auth login"
    elif not there("gh auth token"):
        yield "GitHub is not signed in on the server. Run: gh auth login"
    if not there("command -v claude") and not there("command -v codex"):
        yield "No agent was found. Install Claude Code or Codex on the server and sign in there."
    linger = run("loginctl", "show-user", str(os.getuid()), "--property=Linger", "--value") if shutil.which("loginctl") else None
    if linger and linger.stdout.strip() == "no":
        yield "Runs end when you log out of the server. To keep them, run: loginctl enable-linger"
    if not configured:
        yield "Next, choose the repositories."


def install(files):
    version = fingerprint(files)
    folder = PROGRAMS / version
    program = folder / "nightshift"
    data = Path(os.environ.get("XDG_DATA_HOME") or HOME / ".local/share") / "nightshift"
    config = Path(os.environ.get("XDG_CONFIG_HOME") or HOME / ".config") / "nightshift/config.toml"
    data.mkdir(parents=True, exist_ok=True)
    data.chmod(0o700)
    # A run holds this lock, whoever started it. Held to the end, so that none starts meanwhile.
    with (data / "lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Problem("Nothing was changed, because a run is active.")
        if not shutil.which("systemctl") or run("systemctl", "--user", "show-environment").returncode:
            raise Problem("Nothing was changed. Nightshift needs systemd services of your own user on this server.")

        if not folder.is_dir() or any(not (folder / n).is_file() or (folder / n).read_text() != t for n, t in files.items()):
            new = PROGRAMS / (version + ".new")
            shutil.rmtree(str(new), ignore_errors=True)
            for name, text in files.items():
                (new / name).parent.mkdir(parents=True, exist_ok=True)
                (new / name).write_text(text)
            shutil.rmtree(str(folder), ignore_errors=True)
            new.rename(folder)
        configured = config.exists()
        # Reads the settings too, if there are some.
        trial = run(sys.executable, str(program), *(["board", "--url"] if configured else ["--help"]))
        if trial.returncode:
            raise Problem("Nothing was changed. The new version does not work here: " + last_line(trial))

        restores = [remember(COMMAND), remember(UNIT)]
        had_board = UNIT.exists()
        before = os.path.realpath(str(COMMAND)) if COMMAND.is_symlink() else COMMAND.read_text() if COMMAND.exists() else ""
        if COMMAND.is_symlink():
            COMMAND.unlink()  # an earlier installation in a folder of its own; that folder stays
        replace(COMMAND, "#!/bin/sh\nexec {} {} \"$@\"\n".format(quote(sys.executable), quote(str(program))), 0o755)
        replace(UNIT, SERVICE, 0o644)
        problem = restart() if configured else None
        if problem:
            for restore in restores:
                restore()
            if had_board:
                restart()
            else:
                run("systemctl", "--user", "stop", BOARD)
            raise Problem("The board did not start: {}. {}".format(
                problem.rstrip("."), "The version before is back." if before else "Nothing is installed."))
        for old in PROGRAMS.iterdir():
            if old != folder and old.name not in before:
                shutil.rmtree(str(old), ignore_errors=True)
    print("Nightshift {} is installed.".format(version))
    for hint in advice(configured):
        print("hint: " + hint)


def main():
    if sys.version_info < (3, 11):
        raise Problem("Nightshift needs Python 3.11 or newer. This server has {}.{}.".format(*sys.version_info[:2]))
    install(received())


if __name__ == "__main__":
    try:
        main()
    except Problem as problem:
        print(problem, file=sys.stderr)
        sys.exit(4)
