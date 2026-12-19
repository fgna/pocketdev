"""Issue #155 entry point for the real ViewModel/preferences regression suite.

The issue-scoped Kotlin companion is also discovered by ./gradlew test.
Robolectric supplies Android preferences without a device or SSH connection.
"""
from pathlib import Path
import subprocess
import unittest


class Issue155ProjectEditorRegressionTest(unittest.TestCase):
    def test_save_reopen_recreation_validation_and_failed_save(self):
        root = Path(__file__).resolve().parents[1]
        subprocess.run(
            [str(root / "gradlew"), "testDebugUnitTest", "--tests",
             "de.fgna.pocketdev.Issue155ProjectEditorTest"],
            cwd=root,
            stdin=subprocess.DEVNULL,
            check=True,
            timeout=300,
        )


if __name__ == "__main__":
    unittest.main()
