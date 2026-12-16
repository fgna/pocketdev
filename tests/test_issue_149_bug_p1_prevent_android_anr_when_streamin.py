"""Issue #149's model-free JVM regression suite, callable from Python or Gradle.

The executable scenarios live in Issue149CommandOutputTest so the repository's
required ./gradlew test gate also discovers them. No Android device, SSH server,
model, real diagnostic output or credentials are used.
"""
from pathlib import Path
import subprocess
import unittest


class Issue149OutputRegressionTest(unittest.TestCase):
    def test_synthetic_output_pipeline(self):
        root = Path(__file__).resolve().parents[1]
        subprocess.run(
            [str(root / "gradlew"), "testDebugUnitTest", "--tests",
             "de.fgna.pocketdev.ssh.Issue149CommandOutputTest"],
            cwd=root,
            stdin=subprocess.DEVNULL,
            check=True,
            timeout=180,
        )


if __name__ == "__main__":
    unittest.main()
