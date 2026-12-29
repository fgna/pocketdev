"""Uses PocketDev like a person would: it reads the screen, taps and types. The server side is real too.

Each scenario checks what happened on the server or in Android, not only what the app says.
"""
import argparse
import getpass
import hashlib
import json
import os
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "build" / "emulator-tests"
APP = "de.fgna.pocketdev"
SAMPLE = "de.fgna.pocketdev.sample"
DELIVERY_APP = "de.fgna.pocketdev.delivery"
DELIVERY_FIXTURES = ROOT / "emulator-tests" / "delivery"
# An update from this release must keep everything. Its screens are described in update().
OLD_RELEASE = "v1.2.0"
HOST = "10.0.2.2"  # this machine, seen from the emulator


class Failed(Exception):
    pass


def run(*command, timeout=120, check=True, **kwargs) -> str:
    done = subprocess.run([str(c) for c in command], capture_output=True, text=True, errors="replace", timeout=timeout, **kwargs)
    if check and done.returncode:
        raise Failed(f"{Path(str(command[0])).name} failed: {(done.stderr or done.stdout).strip()[-2500:]}")
    return done.stdout


def wait(what: str, condition, seconds: float = 30, pause: float = 0.5):
    end = time.monotonic() + seconds
    while True:
        if result := condition():
            return result
        if time.monotonic() > end:
            raise Failed(f"Did not happen within {seconds:.0f} s: {what}")
        time.sleep(pause)


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Server:
    """A throwaway SSH server on the loopback address with its own keys and home directory."""

    def __init__(self, folder: Path, sdk: Path):
        self.folder, self.home, self.port = folder, folder / "home", free_port()
        self.home.mkdir()
        tools = self.home / "tools"
        tools.mkdir()
        shutil.copy(DELIVERY_FIXTURES / "gh.py", tools / "gh")
        (tools / "gh").chmod(0o755)
        path = f"{tools}:{os.environ['PATH']}"
        # The SSH process has a different HOME. Use the runner's installed browser,
        # without forwarding the rest of the runner's environment or credentials.
        browsers = os.environ.get("PLAYWRIGHT_BROWSERS_PATH") or str(Path.home() / ".cache/ms-playwright")
        browser_env = {"PLAYWRIGHT_BROWSERS_PATH": browsers}
        if os.environ.get("POCKETDEV_CHROMIUM"):
            browser_env["POCKETDEV_CHROMIUM"] = os.environ["POCKETDEV_CHROMIUM"]
        ssh_env = {"HOME": str(self.home), "ANDROID_HOME": str(sdk), "PATH": path, **browser_env}
        if os.environ.get("POCKETDEV_DELIVERY_GRADLE_HOME"):
            ssh_env["POCKETDEV_DELIVERY_GRADLE_HOME"] = os.environ["POCKETDEV_DELIVERY_GRADLE_HOME"]
        # OpenSSH's SetEnv accepts quoted NAME=value arguments, including paths with spaces.
        set_env = " ".join('"' + f"{key}={value}".replace("\\", "\\\\").replace('"', '\\"') + '"' for key, value in ssh_env.items())
        for profile in (".profile", ".bash_profile"):
            (self.home / profile).write_text(f"export PATH={shlex.quote(path)}\n")
        program = next((p for p in ("/usr/sbin/sshd", "/usr/bin/sshd") if os.access(p, os.X_OK)), None)
        if not program:
            raise Failed("The OpenSSH server is not installed. It is only used as a program and needs no running service.")
        if os.geteuid() == 0:
            Path("/run/sshd").mkdir(exist_ok=True)
        for name in ("host", "client"):  # the old release knows only RSA
            run("ssh-keygen", "-q", "-t", "rsa", "-b", "2048", "-m", "PEM", "-N", "", "-f", folder / name)
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", folder / "client-ed25519")
        self.key = (folder / "client-ed25519").read_text().strip()
        # The old release cannot use an RSA key in the PEM format on Android, so it gets the same key in OpenSSH's own.
        shutil.copy(folder / "client", folder / "client-openssh")
        run("ssh-keygen", "-q", "-p", "-N", "", "-f", folder / "client-openssh")
        self.openssh_key = (folder / "client-openssh").read_text().strip()
        self.fingerprint = run("ssh-keygen", "-l", "-E", "sha256", "-f", folder / "host.pub").split()[1]
        # The old release still shows the older kind.
        self.old_fingerprint = run("ssh-keygen", "-l", "-E", "md5", "-f", folder / "host.pub").split()[1].removeprefix("MD5:")
        (folder / "config").write_text(f"""ListenAddress 127.0.0.1
Port {self.port}
HostKey {folder}/host
PidFile none
AuthorizedKeysFile {folder}/client.pub {folder}/client-ed25519.pub
PermitRootLogin yes
PasswordAuthentication no
StrictModes no
MaxStartups 50
LogLevel VERBOSE
SetEnv {set_env}
Subsystem sftp internal-sftp
""")
        self.log = open(folder / "log", "w")
        self.process = subprocess.Popen([program, "-D", "-e", "-f", folder / "config"], stdout=self.log, stderr=self.log)
        wait("the SSH server starts", self.reachable, 10)

    def reachable(self) -> bool:
        with socket.socket() as s:
            return s.connect_ex(("127.0.0.1", self.port)) == 0

    def children(self) -> list[int]:
        """The server and its connections, without the commands that run in them."""
        table = [line.split(None, 2) for line in run("ps", "-eo", "pid=,ppid=,comm=").splitlines()]
        found = {self.process.pid}
        for _ in table:
            more = {int(pid) for pid, parent, name in table if int(parent) in found and name.startswith("sshd")}
            if more <= found:
                break
            found |= more
        return sorted(found)

    def silence(self, seconds: float) -> None:
        """Like a dead network: the connection stays open, but nothing answers."""
        stopped = self.children()
        try:
            for pid in stopped:
                os.kill(pid, signal.SIGSTOP)
            time.sleep(seconds)
        finally:
            for pid in stopped:
                try:
                    os.kill(pid, signal.SIGCONT)
                except ProcessLookupError:
                    pass

    def close(self) -> None:
        for pid in self.children():
            try:
                os.kill(pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
        self.process.wait(10)
        self.log.close()
        # The app keeps an agent for Git keys alive on purpose. End the one below this home.
        for line in run("ps", "-eo", "pid=,args=").splitlines():
            pid, _, command = line.strip().partition(" ")
            if command.startswith("ssh-agent") and str(self.home) in command:
                os.kill(int(pid), signal.SIGTERM)


class Phone:
    def __init__(self, sdk: Path, image: str, folder: Path):
        self.sdk, self.adb_path = sdk, sdk / "platform-tools" / "adb"
        self.env = {**os.environ, "ANDROID_AVD_HOME": str(folder), "ANDROID_HOME": str(sdk), "ANDROID_SDK_ROOT": str(sdk)}
        avd = folder / "pocketdev.avd"
        avd.mkdir(parents=True)
        # Written by hand, so avdmanager is not needed.
        (folder / "pocketdev.ini").write_text(f"avd.ini.encoding=UTF-8\npath={avd}\ntarget={image.split(';')[1]}\n")
        (avd / "config.ini").write_text(f"""avd.ini.encoding=UTF-8
AvdId=pocketdev
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=2
hw.ramSize=3072
hw.lcd.width=1080
hw.lcd.height=2280
hw.lcd.density=420
hw.keyboard=yes
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
disk.dataPartition.size=4G
image.sysdir.1={image.replace(';', '/')}/
tag.id={image.split(';')[2]}
PlayStore.enabled=false
""")
        taken = run(self.adb_path, "devices")
        self.port = next(p for p in range(5580, 5680, 2) if f"emulator-{p}" not in taken and not self.used(p) and not self.used(p + 1))
        self.serial = f"emulator-{self.port}"
        self.log = open(RESULTS / "emulator.log", "w")
        self.process = subprocess.Popen(
            [sdk / "emulator" / "emulator", "-avd", "pocketdev", "-port", str(self.port), "-no-window", "-no-audio", "-no-boot-anim",
             "-gpu", "swiftshader_indirect", "-no-snapshot", "-no-metrics", "-camera-back", "none"],
            env=self.env, stdout=self.log, stderr=self.log, start_new_session=True)

    @staticmethod
    def used(port: int) -> bool:
        with socket.socket() as s:
            return s.connect_ex(("127.0.0.1", port)) == 0

    def boot(self) -> None:
        def booted():
            if self.process.poll() is not None:
                raise Failed(f"The emulator ended by itself, see {RESULTS / 'emulator.log'}")
            return self.shell("getprop sys.boot_completed", check=False).strip() == "1"
        wait("the emulator starts", booted, 300, 2)
        wait("Android is ready", lambda: "package:" in self.shell("pm path android", check=False), 60, 1)
        for scale in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            self.shell(f"settings put global {scale} 0")
        self.shell("settings put secure show_ime_with_hard_keyboard 0")
        self.shell("svc power stayon true; wm dismiss-keyguard")

    def adb(self, *args, **kwargs) -> str:
        return run(self.adb_path, "-s", self.serial, *args, **kwargs)

    def shell(self, command: str, **kwargs) -> str:
        return self.adb("shell", command, **kwargs)

    def close(self) -> None:
        self.adb("emu", "kill", check=False)
        try:
            self.process.wait(30)
        except subprocess.TimeoutExpired:
            os.killpg(self.process.pid, signal.SIGKILL)
        self.log.close()

    # What is on the screen

    def screen(self) -> list[dict]:
        """Everything visible with its text, from top to bottom."""
        self.shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
        xml = self.shell("cat /sdcard/ui.xml", check=False)
        if not xml.startswith("<?xml"):
            return []
        found = []

        def walk(node, field):
            box = [int(n) for n in re.findall(r"-?\d+", node.get("bounds", ""))]
            entry = {"text": node.get("text") or node.get("content-desc") or "", "class": node.get("class", ""), "box": box,
                     "enabled": node.get("enabled") == "true", "hint": node.get("hint") or "", "labels": []}
            if entry["class"].endswith("EditText"):
                field = entry
            elif field:
                field["labels"].append(entry["text"])
            if len(box) == 4 and box[2] > box[0] and box[3] > box[1]:
                found.append(entry)
            for child in node:
                walk(child, field)

        for child in ET.fromstring(xml):
            walk(child, None)
        return found

    def texts(self) -> str:
        text = "\n".join(n["text"] for n in self.screen() if n["text"])
        return re.sub(r"-----BEGIN [^-]*-----.*?(-----END [^-]*-----|$)", "(private key)", text, flags=re.S)

    def find(self, text: str, exact: bool = True, enabled: bool = True):
        wanted = text.lower()
        for node in self.screen():
            if (node["enabled"] or not enabled) and (node["text"].lower() == wanted if exact else wanted in node["text"].lower()):
                return node
        return None

    def assert_absent_to_end(self, text: str) -> None:
        """Check the current viewport and every following viewport through the page end."""
        previous, stable = None, 0
        for _ in range(25):
            nodes = self.screen()
            if not nodes:
                stable, previous = 0, None
            else:
                if any(node["text"].lower() == text.lower() for node in nodes):
                    raise Failed(f"Unexpected control before checks: {text}")
                stable = stable + 1 if nodes == previous else 0
                if stable >= 2:
                    return
                previous = nodes
            self.scroll(1)
        raise Failed(f"Could not prove absence of {text}: page end was not reached.")

    def see(self, text: str, seconds: float = 30, exact: bool = False):
        """Waits for a text and scrolls down and up again to look for it."""
        end, direction, still, before = time.monotonic() + seconds, 1, 0, ""
        while True:
            if node := self.find(text, exact):
                return node
            if time.monotonic() > end:
                raise Failed(f"Not on the screen within {seconds:.0f} s: {text}\nIt shows:\n{self.texts()}")
            now = self.texts()
            still = still + 1 if now == before else 0
            before = now
            if still:
                direction, still = -direction, 0
            self.scroll(direction)

    def scroll(self, direction: int) -> None:
        start, stop = (1500, 900) if direction > 0 else (900, 1500)
        self.shell(f"input swipe 540 {start} 540 {stop} 400")

    def tap(self, text: str, seconds: float = 30, exact: bool = True) -> None:
        self.tap_node(self.see(text, seconds, exact))

    def tap_node(self, node: dict) -> None:
        left, top, right, bottom = node["box"]
        self.shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")

    def field(self, label: str):
        def matches(node):
            names = [node["hint"], *node["labels"], node["text"]]
            return node["class"].endswith("EditText") and any(n == label or n.startswith(label + " (") for n in names)
        return next((n for n in self.screen() if matches(n)), None)

    def type(self, label: str, value: str) -> None:
        for attempt in range(12):
            if node := self.field(label):
                break
            if attempt < 4:  # the page may still be opening
                time.sleep(1)
            else:
                self.scroll(1)
        else:
            raise Failed(f"No field {label} on the screen. It shows:\n{self.texts()}")
        self.tap_node(node)
        if old := (node["text"] if node["text"] not in node["labels"] + [label] else ""):
            self.shell("input keyevent KEYCODE_MOVE_END " + " ".join(["KEYCODE_DEL"] * len(old)))
        if "\n" in value:
            for start in range(0, len(value), 300):  # in pieces, so that a mistake costs only a little
                self.write(value[start:start + 300])
                self.check_key(label, value[:start + 300])
        else:
            self.write(value)
        # The keyboard covers buttons that the screen still lists. Back closes only the keyboard while it is open.
        time.sleep(0.5)
        if "mInputShown=true" in self.shell("dumpsys input_method", check=False):
            self.shell("input keyevent KEYCODE_BACK")
            time.sleep(0.5)

    def write(self, value: str) -> None:
        for number, line in enumerate(value.split("\n")):
            if number:
                self.shell("input keyevent KEYCODE_ENTER")
            if line:
                self.shell(f"input text {shlex.quote(line.replace(' ', '%s'))}")

    def check_key(self, label: str, value: str) -> None:
        """On a busy machine, Android gets some letters wrong in a text as long as a key."""
        for _ in range(20):
            for _ in range(5):  # the last letters may still be on their way
                # A long key pushes the label of its field out of view.
                node = self.field(label) or next((n for n in self.screen() if n["class"].endswith("EditText") and "-----" in n["text"]), None)
                if node and node["text"] == value:
                    return
                time.sleep(1)
            if not node:
                raise Failed(f"The field {label} cannot be read after typing. It shows:\n{self.texts()}")
            typed = node["text"]
            right = len(os.path.commonprefix([typed, value]))
            print(f"Note: {label} was typed wrong after {right} of {len(value)} characters", flush=True)
            for start in range(right, len(typed), 200):
                self.shell("input keyevent " + " ".join(["KEYCODE_DEL"] * min(len(typed) - start, 200)))
            self.write(value[right:])
        raise Failed(f"{label} could not be typed without mistakes.")

    def running_note(self) -> bool:
        """Whether the app shows its notification for running work."""
        return bool(re.search(rf"ServiceRecord.*{re.escape(APP)}/.CommandKeepAliveService", self.shell("dumpsys activity services " + APP)))

    def start(self) -> None:
        self.shell(f"monkey -p {APP} -c android.intent.category.LAUNCHER 1")

    def sha256(self, path: str) -> str:
        return self.shell(f"sha256sum {shlex.quote(path)}", check=False).split(" ")[0]

    def installed(self, package: str) -> bool:
        return f"package:{package}\n" in self.shell("pm list packages") + "\n"

    def install(self, apk: Path) -> None:
        self.adb("install", "-r", "-g", apk, timeout=300)  # with the permissions a user would allow

    def evidence(self, name: str) -> None:
        """The screen and Android's log. The keys in there exist only for this run."""
        with open(RESULTS / f"{name}.png", "wb") as target:
            subprocess.run([self.adb_path, "-s", self.serial, "exec-out", "screencap", "-p"], stdout=target, timeout=60)
        (RESULTS / f"{name}.txt").write_text(self.texts())
        (RESULTS / f"{name}.log").write_text(self.adb("logcat", "-d", "-t", "3000", check=False))


PULLED = "✓ git switch main"  # only a command that ended with exit code 0 gets the check mark


class Scenarios:
    def __init__(self, phone: Phone, server: Server, new: Path, old: Path | None):
        self.phone, self.server, self.new, self.old = phone, server, new, old
        self.project = server.home / "sample"

    def sign_in(self, key_label: str, key: str | None = None) -> None:
        phone = self.phone
        phone.type("Host", HOST)
        phone.type("Port", str(self.server.port))
        phone.type("Username", getpass.getuser())
        phone.tap("Private key")
        phone.type(key_label, key or self.server.key)

    def calls(self) -> str:
        path = self.server.home / "calls"
        return path.read_text() if path.exists() else ""

    def update(self) -> None:
        """Settings and the trusted server survive an update from the last release."""
        phone = self.phone
        phone.adb("uninstall", APP, check=False)
        phone.install(self.old)
        phone.start()
        phone.tap("Server")
        self.sign_in("Private key", self.server.openssh_key)
        phone.tap("Save")
        phone.tap("Add first project")
        phone.tap("New")
        phone.tap("Advanced")
        phone.type("Name", "Kept project")
        phone.type("Remote path", str(self.project))
        phone.tap("Save project")
        phone.tap("Git status")
        if phone.find("Run Git status?"):
            phone.tap("Run")
        phone.see(self.server.old_fingerprint)
        phone.tap("Trust and connect")
        phone.see("exit 0", 60)

        phone.install(self.new)
        phone.start()
        phone.tap("Kept project", 60)
        phone.tap("Pull main")
        phone.see(PULLED, 60)
        if phone.find("Trust this server?"):
            raise Failed("The update forgot the trusted server.")

    def setup(self) -> None:
        """A new user reaches a working connection and a project, and both survive a restart of the app."""
        phone = self.phone
        phone.adb("uninstall", APP, check=False)
        phone.install(self.new)
        phone.start()
        phone.see("Set up PocketDev", 60)
        self.sign_in("Private key")
        phone.tap("Save and test")
        phone.see("Trust this server?")
        phone.see(self.server.fingerprint)
        phone.tap("Trust and connect")
        phone.see("SSH server · Connected", 60)
        phone.tap("Next")
        phone.see("First project (optional)")
        phone.see("SSH is enough for terminal and file transfers.", 10)
        phone.tap("Add or import project")
        phone.tap("Advanced")
        phone.type("Name", "Sample")
        phone.type("Remote path", str(self.project))
        phone.tap("Save project")
        phone.see("Get APK", 60)
        # A new process knows only what was stored.
        phone.shell("am force-stop " + APP)
        phone.start()
        phone.tap("Sample", 60)
        phone.tap("Pull main")
        phone.see(PULLED, 60)

    def apk(self) -> None:
        """Get APK tests, builds, fetches and hands the app to Android's installer."""
        phone = self.phone
        phone.tap("Workspace")
        phone.tap("Get APK", 60)
        phone.see("Open APK", 180)
        if "test" not in self.calls() or "assembleDebug" not in self.calls():
            raise Failed(f"The server saw only these calls:\n{self.calls()}")
        # As if the user had allowed it before. Shortly after an installation Android may still reset this.
        phone.shell(f"appops set {APP} REQUEST_INSTALL_PACKAGES allow")
        wait("PocketDev may install apps", lambda: "allow" in phone.shell(f"appops get {APP} REQUEST_INSTALL_PACKAGES"), 10)
        phone.tap("Open APK")
        phone.tap("Install", 60)
        wait("Android installs the app", lambda: phone.installed(SAMPLE), 60)
        phone.see("APK is installed")
        path = phone.shell(f"pm path {SAMPLE}").strip().removeprefix("package:")
        if phone.sha256(path) != sha256(self.server.home / "sample.apk"):
            raise Failed("The installed app is not the file that was built on the server.")

    def background(self) -> None:
        """A build continues with the screen off and through a silent connection."""
        phone, hold = self.phone, self.server.home / "hold"
        (self.project / "change").write_text(str(time.time()))
        hold.touch()
        before = self.calls()
        try:
            phone.tap("Get APK")
            wait("the tests start on the server", lambda: self.calls() != before, 60)
            wait("the notification appears", phone.running_note)
            phone.shell("input keyevent KEYCODE_SLEEP")
            self.server.silence(20)
        finally:
            hold.unlink()
        wait("the build runs while the screen is off", lambda: "assembleDebug" in self.calls()[len(before):], 120)
        phone.shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
        wait("the notification disappears", lambda: not phone.running_note(), 120)
        phone.see("APK is installed", 60)  # the build has not changed the app

    def stop(self) -> None:
        """Stop ends the command on the server, not only its display."""
        phone, hold = self.phone, self.server.home / "hold"
        (self.project / "change").write_text(str(time.time()))
        hold.touch()
        before = self.calls()

        def alive() -> bool:
            return "emulator-test-gradle" in run("ps", "-eo", "args=")
        try:
            phone.tap("Get APK")
            wait("the tests start on the server", lambda: self.calls() != before and alive(), 60)
            phone.tap("Stop · Ctrl-C")
            # Its loop starts a process every second, so one look between two of them proves nothing.
            wait("the command ends on the server", lambda: not any(alive() or time.sleep(0.3) for _ in range(8)))
            phone.see("Stopped")
        finally:
            hold.unlink()
        time.sleep(5)  # a build that is still to come needs a moment
        if "assembleDebug" in self.calls()[len(before):]:
            raise Failed("The build started although the tests were stopped.")

    def add_delivery_project(self, kind: str) -> Path:
        phone = self.phone
        project = prepare_delivery(self.server.home, kind)
        phone.tap("More")
        phone.tap("Projects")
        phone.tap("Add project")
        phone.tap("Advanced")
        phone.type("Name", kind + " delivery")
        phone.type("Remote path", str(project))
        phone.type("GitHub repository (optional)", "example/" + project.name)
        phone.tap("Save project")
        phone.tap("Workspace")
        phone.see("Project options")
        return project

    def project_option(self, name: str) -> None:
        self.phone.tap("Project options")
        self.phone.tap(name)

    def verify_merge(self, project: Path, previous: str, checked: bool = True) -> str:
        phone = self.phone
        phone.tap("Merge into main", 60)
        phone.tap("Merge")
        wait("synthetic pull request was merged", lambda: delivery_state(project)["state"] == "MERGED", 120)
        phone.see("The merged files are the checked ones." if checked else "All checks skipped", 120)
        actual = delivery_ref(project, "main")
        if actual == previous:
            raise Failed("The origin did not receive the checked merge.")
        state = delivery_state(project)
        if state["state"] != "MERGED" or state["commit"] != actual:
            raise Failed("The synthetic PR and actual Git origin disagree.")
        return actual

    def android_delivery(self) -> None:
        """Check and merge an Android source change, build with Gradle, install and exercise the UI."""
        project = self.add_delivery_project("android")
        phone = self.phone
        previous = delivery_ref(project, "main")
        self.project_option("Checks before merge")
        phone.tap("#7 Delivery change")
        phone.tap("Run checks", 90)
        phone.see("Nothing stands in the way of a merge", 600)
        merged = self.verify_merge(project, previous)
        evidence = delivery_evidence(project, merged, {"unit", "build"})
        phone.tap("Get APK", 90)
        phone.see("Open APK", 600)
        # Get APK must have updated the actual checkout and produced the changed application.
        if run("git", "-C", project, "rev-parse", "HEAD").strip() != merged:
            raise Failed("APK build did not use the merged checkout.")
        apk = project / "app/build/outputs/apk/debug/app-debug.apk"
        if not apk.is_file():
            raise Failed("No real SDK-built APK was produced.")
        phone.shell(f"appops set {APP} REQUEST_INSTALL_PACKAGES allow")
        wait("PocketDev may install apps", lambda: "allow" in phone.shell(f"appops get {APP} REQUEST_INSTALL_PACKAGES"), 10)
        phone.tap("Open APK")
        phone.tap("Install", 60)
        wait("delivery APK installed", lambda: phone.installed(DELIVERY_APP), 60)
        phone.see("APK is installed", 60)
        path = phone.shell(f"pm path {DELIVERY_APP}").strip().removeprefix("package:")
        if phone.sha256(path) != sha256(apk):
            raise Failed("Installed bytes differ from the merged checkout's APK.")
        if "versionCode=2" not in phone.shell(f"dumpsys package {DELIVERY_APP}"):
            raise Failed("The installed APK is not the changed version.")
        phone.shell(f"am start -n {DELIVERY_APP}/.MainActivity")
        phone.see("Delivery ready", 30, exact=True)
        phone.shell(f"am force-stop {DELIVERY_APP}")
        phone.start()
        (RESULTS / "android-delivery.json").write_text(json.dumps({
            "merge": merged, "tree": run("git", "-C", project, "rev-parse", "HEAD^{tree}").strip(),
            "checked_tree": evidence, "installed_sha256": sha256(apk),
            "github_service": "local CLI double", "android_build": "real Gradle Android project",
            "installed_ui": "Delivery ready",
        }, indent=2))

    def web_delivery(self) -> None:
        """Exercise required check failures, stale evidence, a real browser check and owner validation."""
        project = self.add_delivery_project("web")
        phone = self.phone
        previous = delivery_ref(project, "main")
        self.project_option("Owner checks")
        phone.see("No open questions.", 60)
        phone.tap("Workspace")
        self.project_option("Checks before merge")
        phone.tap("#7 Delivery change")
        phone.see("Run checks")
        phone.assert_absent_to_end("Merge into main")
        phone.tap("Run checks", 90)
        phone.see("Failed: Unit", 90)
        for _ in range(10):
            button = phone.find("Merge into main", enabled=False)
            if button:
                # UIAutomator may mark the Text child of a disabled Compose button
                # as enabled. Exercise the visible control instead of trusting it.
                phone.tap_node(button)
                time.sleep(1)
                if phone.find("Merge #7 into main?", enabled=False):
                    raise Failed("A required failure still opened the merge confirmation.")
                phone.see("Failed: Unit", 20)
                break
            phone.scroll(1)
        else:
            raise Failed("The disabled merge control was not found after the required failure.")
        if delivery_ref(project, "main") != previous or delivery_state(project)["state"] != "OPEN":
            raise Failed("A failed required check changed the origin.")
        delivery_commit(project, "delivery", {"message.json": '{"message":"Delivery ready"}'})
        phone.tap("Refresh")
        phone.see("For an earlier state", 60)
        phone.tap("Run checks", 90)
        phone.see("Nothing stands in the way of a merge", 180)
        # Change main after the check: the stale merge must be refused by the actual production path.
        delivery_commit(project, "main", {"concurrent.txt": "base changed"})
        changed = delivery_ref(project, "main")
        phone.tap("Merge into main")
        phone.tap("Merge")
        phone.see("A branch changed", 90)
        if delivery_ref(project, "main") != changed or delivery_state(project)["state"] != "OPEN":
            raise Failed("Stale evidence allowed a merge.")
        calls = (project.parent / (project.name + ".gh.log")).read_text().splitlines()
        if any(json.loads(call)[:2] == ["pr", "merge"] for call in calls):
            raise Failed("PocketDev sent a merge request despite missing, failed or stale checks.")
        phone.tap("Refresh")
        phone.tap("Run checks", 90)
        phone.see("Nothing stands in the way of a merge", 180)
        merged = self.verify_merge(project, changed)
        evidence = delivery_evidence(project, merged, {"unit", "browser"})
        phone.tap("Workspace")
        phone.tap("Pull main")
        phone.see(PULLED, 60)
        self.project_option("Owner checks")
        phone.see("1 to check", 60)
        phone.tap("Start")
        phone.see("Is the delivery usable?")
        phone.tap("Passed")
        # Answering the last question opens the report automatically.
        phone.see("Comment on #7", 30)
        phone.tap("Post comment and tick 1")
        phone.see("Saved to #7", 60)
        state = delivery_state(project)
        if "- [x]" not in state["body"] or len(state.get("comments", [])) != 1:
            raise Failed("Owner question result was not written exactly once.")
        # A low-risk docs-only revision may skip checks; the required failure above was never skippable.
        checks_log = project.parent / (project.name + ".checks.jsonl")
        before_skip = checks_log.read_bytes()
        delivery_commit(project, "documentation", {"docs/note.md": "Documentation only"})
        delivery_set_pr(project, "documentation", 8)
        phone.tap("Workspace")
        self.project_option("Checks before merge")
        phone.tap("#8 Delivery change")
        phone.see("Recommended: Skip")
        phone.tap("Record as skipped")
        phone.see("Nothing stands in the way of a merge", 90)
        docs_merge = self.verify_merge(project, merged, checked=False)
        if checks_log.read_bytes() != before_skip:
            raise Failed("Skipping a low-risk revision unexpectedly executed required checks.")
        (RESULTS / "web-delivery.json").write_text(json.dumps({
            "checked_merge": merged, "checked_tree": evidence, "docs_merge": docs_merge, "stale_base": changed,
            "owner_question_saved": True, "github_service": "local CLI double",
            "checks": "real unit, loopback HTTP and Playwright Chromium",
        }, indent=2))

    def files(self) -> None:
        """Files go from the phone to the server and back, using Android's own folder choice."""
        phone, folder = self.phone, self.server.home / "Downloads" / "PocketDevTransfer"
        folder.mkdir(parents=True)
        (folder / "news.bin").write_bytes(os.urandom(3_000_000))
        phone.shell("mkdir -p /sdcard/0-files && echo from-the-phone > /sdcard/0-files/hello.txt")
        # The digit puts the folder first, because Android describes only a part of a long list to other programs.
        phone.tap("More")
        phone.tap("Files")
        phone.tap("Choose folder")
        # Android opens the phone's storage, its last used place or, in old versions, an empty list.
        wait("the folder choice opens", lambda: phone.find("Use this folder", enabled=False) or phone.find("Show roots"), 30)
        time.sleep(2)
        if not phone.find("0-files") and phone.find("Show roots"):
            if not phone.find("Use this folder", enabled=False):  # Android 8 hides the phone's storage at first
                phone.tap("More options")
                wait("the menu opens", lambda: phone.find("internal storage", exact=False), 10)
                if phone.find("Show internal storage"):
                    phone.tap("Show internal storage")
                else:
                    phone.shell("input keyevent KEYCODE_BACK")
            phone.tap("Show roots")
            phone.tap(phone.shell("getprop ro.product.model").strip(), exact=False)
        phone.tap("0-files")
        time.sleep(1)
        if phone.find("Use this folder"):
            phone.tap("Use this folder")
            phone.tap("Allow")
        else:  # Android 8 calls it differently and asks nothing more
            phone.tap("Select")
        phone.tap("hello.txt", exact=False)
        phone.tap("Phone → Server")
        target = folder / "hello.txt"
        wait("the file arrives on the server", target.exists, 60)
        wait("the file is complete", lambda: target.read_text() == "from-the-phone\n")
        phone.see("Upload completed")
        phone.tap("news.bin", exact=False)
        phone.tap("Server → Phone")
        wait("the file arrives complete on the phone", lambda: phone.sha256("/sdcard/0-files/news.bin") == sha256(folder / "news.bin"), 60)


def sha256(file: Path) -> str:
    return hashlib.sha256(file.read_bytes()).hexdigest()


def tool(sdk: Path, name: str) -> Path:
    found = sorted((sdk / "build-tools").glob(f"*/{name}"))
    if not found:
        raise Failed(f"{name} is missing in the Android SDK. Install build-tools.")
    return found[-1]


def sample_apk(sdk: Path, folder: Path) -> Path:
    """An app without code, enough for Android's installer."""
    folder.mkdir()
    (folder / "AndroidManifest.xml").write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{SAMPLE}"
  android:versionCode="1" android:versionName="1"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>
  <application android:label="Sample" android:hasCode="false"><activity android:name="android.app.Activity" android:exported="true">
  <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
  </activity></application></manifest>""")
    platform = sorted((sdk / "platforms").glob("*/android.jar"))[-1]
    apk = folder / "sample.apk"
    run(tool(sdk, "aapt2"), "link", "-o", apk, "-I", platform, "--manifest", folder / "AndroidManifest.xml")
    run("keytool", "-genkeypair", "-keystore", folder / "keys", "-storepass", "android", "-alias", "sample", "-keyalg", "RSA",
        "-validity", "10000", "-dname", "CN=Sample")
    run(tool(sdk, "apksigner"), "sign", "--ks", folder / "keys", "--ks-pass", "pass:android", apk)
    return apk


def sample_project(server: Server, apk: Path) -> None:
    """A Git project whose Gradle takes a second. `hold` in the home directory keeps it running."""
    shutil.copy(apk, server.home / "sample.apk")
    project, origin = server.home / "sample", server.home / "origin.git"
    (project / "app").mkdir(parents=True)
    (project / "settings.gradle").write_text("include ':app'\n")
    (project / "app" / "build.gradle").write_text("plugins { id 'com.android.application' }\n")
    (project / ".gitignore").write_text("build/\n")
    gradle = project / "gradlew"
    gradle.write_text("""#!/bin/sh
echo "gradle $*"
echo "$*" >> "$HOME/calls"
while [ -e "$HOME/hold" ]; do sh -c 'sleep 1' emulator-test-gradle; done
case "$*" in *assembleDebug*)
  mkdir -p app/build/outputs/apk/debug && cp "$HOME/sample.apk" app/build/outputs/apk/debug/app-debug.apk ;;
esac
""")
    gradle.chmod(0o755)
    git = ["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false"]
    run("git", "init", "-q", "--bare", "-b", "main", origin)
    run("git", "init", "-q", "-b", "main", project)
    run(*git, "-C", project, "add", "-A")
    run(*git, "-C", project, "commit", "-q", "-m", "Sample")
    run("git", "-C", project, "remote", "add", "origin", origin)
    run("git", "-C", project, "push", "-q", "-u", "origin", "main")


def delivery_ref(project: Path, branch: str) -> str:
    return run("git", "-C", project.parent / (project.name + ".git"), "rev-parse", "refs/heads/" + branch).strip()


def delivery_evidence(project: Path, merged: str, expected: set[str]) -> str:
    tree = run("git", "-C", project.parent / (project.name + ".git"), "rev-parse", merged + "^{tree}").strip()
    log = project.parent / (project.name + ".checks.jsonl")
    records = [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []
    actual = {entry["check"] for entry in records if entry["tree"] == tree}
    if not expected <= actual:
        raise Failed(f"Merged tree {tree} lacks executed check evidence: {expected - actual}")
    return tree


def delivery_state(project: Path) -> dict:
    return json.loads((project.parent / (project.name + ".pr.json")).read_text())


def delivery_set_pr(project: Path, branch: str, number: int) -> None:
    (project.parent / (project.name + ".pr.json")).write_text(json.dumps({
        "number": number, "branch": branch, "title": "Delivery change", "state": "OPEN",
        "body": "## Owner question\n\n- [ ] **Delivery:** Is the delivery usable?\n",
    }))


def delivery_commit(project: Path, branch: str, files: dict[str, str]) -> str:
    origin = project.parent / (project.name + ".git")
    with tempfile.TemporaryDirectory(dir=project.parent) as folder:
        run("git", "clone", "-q", origin, folder)
        refs = run("git", "-C", origin, "for-each-ref", "--format=%(refname)", "refs/heads/").splitlines()
        if "refs/heads/" + branch in refs:
            run("git", "-C", folder, "checkout", "-q", branch)
        else:
            run("git", "-C", folder, "checkout", "-q", "-b", branch)
        for name, content in files.items():
            path = Path(folder) / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        run("git", "-C", folder, "add", "-A")
        run("git", "-C", folder, "-c", "user.name=Delivery Test", "-c", "user.email=test@example.invalid",
            "-c", "commit.gpgsign=false", "commit", "-qm", "Synthetic delivery change")
        run("git", "-C", folder, "push", "-q", "origin", "HEAD")
    return delivery_ref(project, branch)


def prepare_delivery(home: Path, kind: str) -> Path:
    project = home / (kind + "-delivery")
    origin = home / (project.name + ".git")
    project.mkdir()
    (project / ".pocketdev").mkdir()
    (project / ".gitignore").write_text("build/\n")
    python = shlex.quote(sys.executable)
    if kind == "android":
        # Reuse the app's pinned wrapper and plugin versions; no dependency on a
        # preinstalled Gradle, or on an unrelated project from the user's account.
        fixture = DELIVERY_FIXTURES / "android"
        shutil.copytree(fixture, project / "app")
        shutil.copytree(ROOT / "gradle/wrapper", project / "gradle/wrapper")
        shutil.copy(ROOT / "gradlew", project / "gradlew-real")
        (project / "settings.gradle.kts").write_text((ROOT / "settings.gradle.kts").read_text().replace('"PocketDev"', '"PocketDevDelivery"'))
        plugin = next(line for line in (ROOT / "build.gradle.kts").read_text().splitlines() if 'id("com.android.application")' in line)
        (project / "build.gradle.kts").write_text("plugins {\n" + plugin + "\n}\n")
        compile_sdk = re.search(r"compileSdk = (\d+)", (ROOT / "app/build.gradle.kts").read_text())[1]
        gradle_file = project / "app/build.gradle.kts"
        gradle_file.write_text(gradle_file.read_text().replace("COMPILE_SDK", compile_sdk))
        (project / ".gitignore").write_text("build/\n.gradle/\nlocal.properties\n")
        shutil.copy(DELIVERY_FIXTURES / "android-build.py", project / "android-build.py")
        (project / "gradlew").write_text(f'#!/bin/sh\nexec {python} android-build.py "$@"\n')
        (project / "gradlew").chmod(0o755)
        run("keytool", "-genkeypair", "-keystore", home / "delivery-test.jks", "-storepass", "android",
            "-alias", "delivery", "-keyalg", "RSA", "-validity", "10000", "-dname", "CN=Delivery Test")
        commands = [("unit", "Unit", "./gradlew testDebugUnitTest"), ("build", "Build", "./gradlew assembleDebug")]
        status = "app/src/main/java/de/fgna/pocketdev/delivery/DeliveryStatus.java"
        test = "app/src/test/java/de/fgna/pocketdev/delivery/DeliveryStatusTest.java"
        changed = {
            "app/build.gradle.kts": gradle_file.read_text().replace("versionCode = 1", "versionCode = 2").replace('versionName = "1"', 'versionName = "2"'),
            status: (project / status).read_text().replace("Previous delivery", "Delivery ready"),
            test: (project / test).read_text().replace("Previous delivery", "Delivery ready"),
        }
    else:
        (project / "index.html").write_text("""<!doctype html><button>Show status</button><div role="status"></div>
<script>document.querySelector('button').onclick=async()=>{document.querySelector('[role=status]').textContent=(await (await fetch('message.json')).json()).message;}</script>""")
        (project / "message.json").write_text('{"message":"Delivery ready"}')
        shutil.copy(DELIVERY_FIXTURES / "web-check.py", project / "web-check.py")
        commands = [("unit", "Unit", f"{python} web-check.py unit"), ("browser", "Browser", f"{python} web-check.py browser")]
        changed = {"message.json": '{"message":"broken"}', "index.html": "<h1>Delivery demo</h1>\n" + (project / "index.html").read_text()}
    checks = [{"id": id, "name": name, "command": command, "required": True} for id, name, command in commands]
    checks.append({"id": "optional", "name": "Optional", "command": "echo optional"})
    (project / ".pocketdev/checks.json").write_text(json.dumps({"version": 1, "lowRisk": ["docs/**"], "checks": checks}))
    run("git", "init", "-q", "--bare", "-b", "main", origin)
    run("git", "init", "-q", "-b", "main", project)
    run("git", "-C", project, "add", "-A")
    run("git", "-C", project, "-c", "user.name=Delivery Test", "-c", "user.email=test@example.invalid",
        "-c", "commit.gpgsign=false", "commit", "-qm", "Fixture")
    run("git", "-C", project, "remote", "add", "origin", origin)
    run("git", "-C", project, "push", "-q", "-u", "origin", "main")
    delivery_commit(project, "delivery", changed)
    delivery_set_pr(project, "delivery", 7)
    return project


def signer(sdk: Path, apk: Path) -> str:
    return re.search(r"certificate SHA-256 digest: (\w+)", run(tool(sdk, "apksigner"), "verify", "--print-certs", apk))[1]


def old_apk(sdk: Path, new: Path) -> Path:
    """The last release, built here so that it has the same debug key as the new build. Kept for the next run."""
    cache = Path(os.environ.get("XDG_CACHE_HOME") or Path.home() / ".cache") / "pocketdev" / "emulator"
    apk = cache / f"{OLD_RELEASE}-{signer(sdk, new)[:12]}.apk"
    if not apk.exists():
        print(f"Building {OLD_RELEASE} once for the update test", flush=True)
        cache.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="pocketdev-old-") as folder:
            if not run("git", "-C", ROOT, "tag", "-l", OLD_RELEASE).strip():
                raise Failed(f"The tag {OLD_RELEASE} is missing. Fetch it with: git fetch --tags")
            archive = Path(folder) / "source.tar"
            run("git", "-C", ROOT, "archive", "-o", archive, OLD_RELEASE)
            run("tar", "-xf", archive, "-C", folder)
            for pause in (60, 180, None):
                try:
                    run("bash", "./gradlew", "assembleDebug", "--quiet", cwd=folder, timeout=1800)
                    break
                except Failed as error:
                    # The public repositories limit how fast they answer. Any other failure is final.
                    if pause is None or not re.search(r"status code (429|5\d\d)", str(error)):
                        raise
                    print(f"A download was refused for now, next try in {pause} s", flush=True)
                    time.sleep(pause)
            part = apk.with_suffix(".part")
            shutil.copy(Path(folder) / "app/build/outputs/apk/debug/app-debug.apk", part)
            part.replace(apk)
    return apk


def main() -> int:
    names = ["update", "setup", "apk", "background", "stop", "files", "android_delivery", "web_delivery"]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, required=True)
    parser.add_argument("--image", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--without-update", action="store_true", help="skip the update from the last release")
    parser.add_argument("--delivery-only", action="store_true", help="run setup and the two delivery scenarios only")
    options = parser.parse_args()
    if options.delivery_only:
        names = ["setup", "android_delivery", "web_delivery"]
    elif options.without_update:
        names.remove("update")
    shutil.rmtree(RESULTS, ignore_errors=True)
    RESULTS.mkdir(parents=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))  # Stop in PocketDev also cleans up
    signal.signal(signal.SIGHUP, lambda *_: sys.exit(129))
    failed, server, phone = [], None, None
    with tempfile.TemporaryDirectory(prefix="pocketdev-emulator-") as folder:
        work = Path(folder)
        try:
            old = None if "update" not in names else old_apk(options.sdk, options.apk)
            server = Server(work, options.sdk.resolve())
            sample_project(server, sample_apk(options.sdk, work / "sample"))
            print("Starting the emulator", flush=True)
            phone = Phone(options.sdk, options.image, work / "avd")
            phone.boot()
            scenarios = Scenarios(phone, server, options.apk, old)
            for name in names:
                scenario, start = getattr(scenarios, name), time.monotonic()
                try:
                    scenario()
                    seconds = round(time.monotonic() - start, 1)
                    report = RESULTS / f"{name.replace('_', '-')}.json"
                    if report.is_file():
                        data = json.loads(report.read_text())
                        data["elapsed_seconds"] = seconds
                        data["pocketdev_revision"] = run("git", "-C", ROOT, "rev-parse", "HEAD").strip()
                        data["pocketdev_pr_head"] = os.environ.get("POCKETDEV_PR_HEAD_SHA") or None
                        data["automation"] = {
                            "manual_interventions": 0,
                            "manual_minutes": 0,
                            "scope": "Successful unattended scenario; values are by design, not measured human setup or review time.",
                        }
                        report.write_text(json.dumps(data, indent=2))
                    print(f"PASSED {name} ({seconds:.0f} s): {scenario.__doc__}", flush=True)
                except (Failed, subprocess.TimeoutExpired) as error:
                    failed.append(name)
                    print(f"FAILED {name}: {scenario.__doc__}\n{error}", flush=True)
                    phone.evidence(name)
                    shutil.copy(server.folder / "log", RESULTS / f"{name}-server.log")
                    if name == "setup":
                        print("The other scenarios need the setup and did not run.")
                        break
        except Failed as error:
            failed.append("start")
            print(f"FAILED: {error}")
        finally:
            if phone:
                phone.close()
            if server:
                server.close()
    if failed:
        print(f"Screens and logs: {RESULTS}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
