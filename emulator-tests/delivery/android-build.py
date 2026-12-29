"""Run the real Gradle wrapper, recording only successful checks of the exact source tree."""
import json
import os
import pathlib
import subprocess
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path.cwd()
home = pathlib.Path(os.environ["HOME"])
tasks = {arg.rsplit(":", 1)[-1] for arg in sys.argv[1:]}
assert tasks & {"testDebugUnitTest", "test", "assembleDebug"}, f"Unsupported fixture task: {tasks}"
tree = subprocess.check_output(["git", "rev-parse", "HEAD^{tree}"], text=True).strip()
env = {**os.environ, "GRADLE_USER_HOME": os.environ.get("POCKETDEV_DELIVERY_GRADLE_HOME", str(home / ".gradle"))}
subprocess.run(["sh", "./gradlew-real", "--no-daemon", "--console=plain", *sys.argv[1:]], env=env, check=True)


def record(check):
    if (home / "android-delivery.pr.json").is_file():
        with (home / "android-delivery.checks.jsonl").open("a") as out:
            out.write(json.dumps({"check": check, "tree": tree}) + "\n")


if tasks & {"testDebugUnitTest", "test"}:
    result = root / "app/build/test-results/testDebugUnitTest/TEST-de.fgna.pocketdev.delivery.DeliveryStatusTest.xml"
    suite = ET.parse(result).getroot()
    assert int(suite.attrib["tests"]) > 0 and int(suite.attrib["failures"]) == 0
    assert int(suite.attrib["errors"]) == 0 and int(suite.attrib["skipped"]) == 0
    record("unit")
if "assembleDebug" in tasks:
    apk = root / "app/build/outputs/apk/debug/app-debug.apk"
    assert apk.is_file(), "Gradle did not produce the debug APK"
    sdk = pathlib.Path(os.environ["ANDROID_HOME"])
    signer = sorted((sdk / "build-tools").glob("*/apksigner"))[-1]
    subprocess.run([signer, "verify", apk], check=True)
    record("build")
