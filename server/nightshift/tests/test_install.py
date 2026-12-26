"""The installation that PocketDev starts, with a real board and a stand-in for systemctl."""
import fcntl
import importlib.util
import json
import os
import random
import signal
import socket
import subprocess
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).parents[1]
SCRIPT = ROOT / "setup/nightshift-setup/install.py"
SYSTEMCTL = """#!/bin/bash
echo "$*" >> "$HOME/systemctl"
case "$2" in restart|stop) [ ! -e "$HOME/pid" ] || kill "$(cat "$HOME/pid")" 2>/dev/null; rm -f "$HOME/pid" ;; esac
if [ "$2" = restart ]; then
  # Whoever calls this may end the whole process group afterwards, so the board has to have left it.
  setsid bash -c 'echo $$ > "$HOME/pid"; exec "$HOME/.local/bin/nightshift" board' >"$HOME/board.log" 2>&1 </dev/null &
  until [ -s "$HOME/pid" ]; do sleep 0.02; done
fi
"""
spec = importlib.util.spec_from_file_location("install", SCRIPT)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def free_port() -> int:
    """Not one the system hands out by itself: another connection could take it while the board restarts."""
    for port in random.sample(range(20_000, 30_000), 100):
        with socket.socket() as probe:
            try:
                probe.bind(("127.0.0.1", port))
                return port
            except OSError:
                pass
    raise RuntimeError("no free port")


class Server:
    def __init__(self, home: Path):
        self.home, self.command = home, home / ".local/bin/nightshift"
        self.programs, self.data = home / ".local/lib/nightshift", home / ".local/share/nightshift"
        tools = home / "tools"
        tools.mkdir(parents=True)
        self.tool("systemctl", SYSTEMCTL)
        self.tool("journalctl", "#!/bin/bash\ntail -n 1 \"$HOME/board.log\"\n")
        self.tool("gh", "#!/bin/bash\n[ \"$1\" != auth ] && echo '[]'\n")
        self.tool("loginctl", "#!/bin/bash\necho no\n")
        self.env = {"HOME": str(home), "PATH": f"{tools}:/usr/bin:/bin"}
        self.files = {f"nightshift/{p.name}": p.read_text() for p in (ROOT / "src/nightshift").glob("*.*")}

    def tool(self, name: str, text: str) -> None:
        (self.home / "tools" / name).write_text(text)
        (self.home / "tools" / name).chmod(0o755)

    def configure(self) -> None:
        port = free_port()
        path = self.home / ".config/nightshift/config.toml"
        path.parent.mkdir(parents=True)
        path.write_text(f'board_port = {port}\n[repos."example/weather-app"]\ntest = "true"\n')

    def install(self, files=None, version=None):
        files = files or self.files
        sent = json.dumps({"version": version or module.fingerprint(files), "files": files})
        return subprocess.run([sys.executable, "-c", SCRIPT.read_text()], input=sent, env=self.env, capture_output=True, text=True)

    def run(self, *arguments):
        return subprocess.run([str(self.command), *arguments], env=self.env, capture_output=True, text=True)

    def board(self) -> dict:
        """The version comes from the answer of the board that is running now."""
        address, _, key = self.run("board", "--url").stdout.strip().partition("#")
        answer = subprocess.run(["curl", "--noproxy", "*", "-s", "-H", f"X-Nightshift-Key: {key}", f"{address}api/board"],
                                capture_output=True, text=True, env=self.env)
        return json.loads(answer.stdout)


@pytest.fixture
def server(tmp_path):
    found = Server(tmp_path / "it's home")
    yield found
    if (found.home / "pid").exists():
        try:
            os.kill(int((found.home / "pid").read_text()), signal.SIGTERM)
        except ProcessLookupError:
            pass


def test_first_installation_names_what_is_missing(server):
    result = server.install()
    assert result.returncode == 0, result.stderr
    version = module.fingerprint(server.files)
    assert result.stdout.startswith(f"Nightshift {version} is installed.")
    for hint in ("gh auth login", "loginctl enable-linger", "choose the repositories"):
        assert hint in result.stdout
    assert "no configuration" in server.run("list").stderr
    assert "restart" not in (server.home / "systemctl").read_text(), "without a repository there is no board"


def test_an_earlier_installation_is_taken_over_and_updated(server):
    server.configure()
    checkout = server.home / "projects/nightshift/.venv/bin/nightshift"
    checkout.parent.mkdir(parents=True)
    checkout.write_text("#!/bin/sh\necho old\n")
    checkout.chmod(0o755)
    server.command.parent.mkdir(parents=True)
    server.command.symlink_to(checkout)
    server.data.mkdir(parents=True)
    (server.data / "nightly.json").write_text('"23:00"')
    (server.data / "board-token").write_text("kept")
    result = server.install()
    assert result.returncode == 0, result.stderr
    first = server.board()
    assert first["version"] == module.fingerprint(server.files) and first["nightly"] == "23:00"
    assert server.run("board", "--url").stdout.strip().endswith("#kept")
    assert checkout.read_text() == "#!/bin/sh\necho old\n", "the old folder is left alone"

    newer = {**server.files, "nightshift/records.py": server.files["nightshift/records.py"] + "# newer\n"}
    third = {**newer, "nightshift/git.py": newer["nightshift/git.py"] + "# newer\n"}
    for files in (newer, third):
        assert server.install(files).returncode == 0
        assert server.board()["version"] == module.fingerprint(files)
    assert {p.name for p in server.programs.iterdir()} == {module.fingerprint(newer), module.fingerprint(third)}


def test_a_version_that_fails_changes_nothing(server):
    server.configure()
    assert server.install().returncode == 0
    works, command = server.board()["version"], server.command.read_text()
    source = server.files["nightshift/board.py"]
    broken = {**server.files, "nightshift/board.py": source + "raise RuntimeError('broken')\n"}
    result = server.install(broken)
    assert result.returncode == 4 and "Nothing was changed" in result.stderr and "broken" in result.stderr
    # This one only fails once the board starts.
    late = {**server.files, "nightshift/board.py": source.replace("    board, key = Board(cfg, gh, data), token(data)\n", "    sys.exit('late')\n")}
    assert late != server.files
    late["nightshift/board.py"] = late["nightshift/board.py"].replace("import re\n", "import re\nimport sys\n", 1)
    result = server.install(late)
    assert result.returncode == 4 and "The version before is back" in result.stderr and "late" in result.stderr
    assert server.command.read_text() == command and server.board()["version"] == works


def test_nothing_changes_during_a_run_or_with_damaged_files(server):
    server.data.mkdir(parents=True)
    with (server.data / "lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        assert "a run is active" in server.install().stderr
    assert "changed on the way" in server.install(version="0" * 12).stderr
    outside = {**server.files, "nightshift/../../x.py": ""}
    assert "not those of Nightshift" in server.install(outside).stderr
    server.tool("systemctl", "#!/bin/bash\nexit 1\n")
    assert "systemd" in server.install().stderr
    assert not server.command.exists() and not server.programs.exists()


def test_a_checkout_can_install_itself(server):
    result = subprocess.run([sys.executable, str(SCRIPT), str(ROOT / "src")], env=server.env, capture_output=True, text=True)
    assert result.returncode == 0, result.stderr
    assert module.fingerprint(server.files) in server.command.read_text()
