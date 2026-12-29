"""Fast self-test for the isolated Git/gh fixture; does not replace the emulator run."""
import json
import runpy
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
delivery = runpy.run_path(str(HERE / "run.py"))


class DeliveryFixtureTest(unittest.TestCase):
    def command(self, *args, cwd=None, succeeds=True):
        result = subprocess.run([str(x) for x in args], cwd=cwd, capture_output=True, text=True)
        self.assertEqual(result.returncode == 0, succeeds, result.stderr)
        return result.stdout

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
