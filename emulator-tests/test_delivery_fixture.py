"""Fast self-test for the isolated Git/gh fixture; does not replace the emulator run."""
import getpass
import json
import os
import runpy
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

HERE = Path(__file__).resolve().parent
delivery = runpy.run_path(str(HERE / "run.py"))


class DeliveryFixtureTest(unittest.TestCase):
    def command(self, *args, cwd=None, succeeds=True):
        result = subprocess.run([str(x) for x in args], cwd=cwd, capture_output=True, text=True)
        self.assertEqual(result.returncode == 0, succeeds, result.stderr)
        return result.stdout

    def test_merge_absence_scans_down_to_the_page_end(self):
        class ScreenSequence:
            def __init__(self, pages):
                self.pages, self.index = pages, 0

            def screen(self):
                return [{"text": text} for text in self.pages[self.index]]

            def scroll(self, direction):
                assert direction == 1
                self.index = min(self.index + 1, len(self.pages) - 1)

        check = delivery["Phone"].assert_absent_to_end
        with self.assertRaisesRegex(delivery["Failed"], "Unexpected control"):
            check(ScreenSequence([["Run checks"], ["Merge into main"]]), "Merge into main")
        check(ScreenSequence([["Run checks"], ["End of page"]]), "Merge into main")
        with self.assertRaisesRegex(delivery["Failed"], "page end was not reached"):
            check(ScreenSequence([[]]), "Merge into main")

    def test_ssh_login_shell_uses_installed_browser(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            env = {"PLAYWRIGHT_BROWSERS_PATH": str(root / "browser cache"), "POCKETDEV_CHROMIUM": str(root / "chromium")}
            with patch.dict(os.environ, env):
                server = delivery["Server"](root, root / "sdk")
                try:
                    host_key = (root / "host.pub").read_text().split()
                    known = root / "known_hosts"
                    known.write_text(f"[127.0.0.1]:{server.port} {host_key[0]} {host_key[1]}\n")
                    command = """bash -lc 'printf "%s\\n" "$HOME" "$PLAYWRIGHT_BROWSERS_PATH" "$POCKETDEV_CHROMIUM"; command -v gh'"""
                    output = self.command(
                        "ssh", "-F", "/dev/null", "-i", root / "client-ed25519", "-p", server.port,
                        "-o", "StrictHostKeyChecking=yes", "-o", f"UserKnownHostsFile={known}",
                        "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes", "-o", "ConnectTimeout=10",
                        getpass.getuser() + "@127.0.0.1", command,
                    )
                    self.assertEqual([str(server.home), env["PLAYWRIGHT_BROWSERS_PATH"],
                                      env["POCKETDEV_CHROMIUM"], str(server.home / "tools/gh")], output.splitlines())
                finally:
                    server.close()

    def test_android_candidate_is_real_gradle_project(self):
        with tempfile.TemporaryDirectory() as folder:
            home = Path(folder)
            project = delivery["prepare_delivery"](home, "android")
            work = home / "candidate"
            self.command("git", "clone", "-q", home / "android-delivery.git", work)
            self.command("git", "checkout", "delivery", cwd=work)
            self.assertEqual((HERE.parent / "gradle/wrapper/gradle-wrapper.jar").read_bytes(),
                             (work / "gradle/wrapper/gradle-wrapper.jar").read_bytes())
            self.assertIn("versionCode = 2", (work / "app/build.gradle.kts").read_text())
            self.assertNotIn("COMPILE_SDK", (work / "app/build.gradle.kts").read_text())
            status = work / "app/src/main/java/de/fgna/pocketdev/delivery/DeliveryStatus.java"
            compiled = home / "classes"
            compiled.mkdir()
            smoke = home / "Smoke.java"
            smoke.write_text('public class Smoke { public static void main(String[] args) { '
                             'if (!"Delivery ready".equals(de.fgna.pocketdev.delivery.DeliveryStatus.message())) '
                             'throw new AssertionError("Wrong candidate"); } }')
            self.command("java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-d", compiled, status, smoke)
            self.command("java", "-cp", compiled, "Smoke")

    def test_isolated_git_and_owner_question(self):
        with tempfile.TemporaryDirectory() as folder:
            home = Path(folder)
            (home / "tools").mkdir()
            gh = home / "tools" / "gh"
            shutil.copy(HERE / "delivery" / "gh.py", gh)
            project = delivery["prepare_delivery"](home, "web")
            origin = home / "web-delivery.git"
            work = home / "candidate"
            self.command("git", "clone", "-q", origin, work)
            self.command("git", "checkout", "delivery", cwd=work)
            self.command(sys.executable, "web-check.py", "unit", cwd=work, succeeds=False)
            head = delivery["delivery_commit"](project, "delivery", {"message.json": '{"message":"Delivery ready"}'})
            self.command("git", "pull", "--ff-only", cwd=work)
            self.command(sys.executable, "web-check.py", "unit", cwd=work)
            name = "example/web-delivery"
            record = f"repos/{name}/issues/7"
            query = ["api", "--paginate", "-X", "GET", "search/issues", "-f", f"q=is:pull-request repo:{name}"]
            self.assertEqual([], json.loads(self.command(sys.executable, gh, *query)))
            old = delivery["delivery_ref"](project, "main")
            self.command(sys.executable, gh, "pr", "merge", "7", "--repo", name, "--merge", "--match-head-commit", "wrong", succeeds=False)
            self.assertEqual(old, delivery["delivery_ref"](project, "main"))
            self.command(sys.executable, gh, "pr", "merge", "7", "--repo", "real/repo", "--merge", "--match-head-commit", head, succeeds=False)
            self.command(sys.executable, gh, "pr", "merge", "7", "--repo", name, "--merge", "--match-head-commit", head)
            state = delivery["delivery_state"](project)
            self.assertEqual("MERGED", state["state"])
            self.assertEqual(delivery["delivery_ref"](project, "main"), state["commit"])
            self.assertNotEqual(old, state["commit"])
            self.assertEqual(7, json.loads(self.command(sys.executable, gh, *query))[0]["number"])
            body = home / "answer"
            body.write_text(state["body"].replace("- [ ]", "- [x]"))
            self.command(sys.executable, gh, "api", "-X", "PATCH", record, "-F", f"body=@{body}", "--silent")
            self.command(sys.executable, gh, "api", record + "/comments", "-F", f"body=@{body}", "--silent")
            state = delivery["delivery_state"](project)
            self.assertIn("- [x]", state["body"])
            self.assertEqual(1, len(state["comments"]))


if __name__ == "__main__":
    unittest.main()
