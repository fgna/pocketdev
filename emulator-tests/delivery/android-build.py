"""Build the exact manifest under test with real Android SDK tools and an ephemeral test key."""
import json
import os
import pathlib
import subprocess
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path.cwd()
manifest = root / "app" / "AndroidManifest.xml"
ns = "{http://schemas.android.com/apk/res/android}"
parsed = ET.parse(manifest).getroot()
assert parsed.attrib["package"] == "de.fgna.pocketdev.delivery"
assert int(parsed.attrib[ns + "versionCode"]) > 0
def record(check):
    home = pathlib.Path(os.environ["HOME"])
    if (home / "android-delivery.pr.json").is_file():
        tree = subprocess.check_output(["git", "rev-parse", "HEAD^{tree}"], text=True).strip()
        with (home / "android-delivery.checks.jsonl").open("a") as out:
            out.write(json.dumps({"check": check, "tree": tree}) + "\n")


tasks = {arg.rsplit(":", 1)[-1] for arg in sys.argv[1:]}
assert tasks & {"testDebugUnitTest", "test", "assembleDebug"}, f"Unsupported fixture task: {tasks}"
if tasks & {"testDebugUnitTest", "test"}:
    assert parsed.find("application").attrib[ns + "label"] == "Delivery ready"
    print("Manifest contract passed")
    record("unit")
if "assembleDebug" in tasks:
    sdk = pathlib.Path(os.environ["ANDROID_HOME"])
    tools = sorted((sdk / "build-tools").glob("*/aapt2"))[-1].parent
    platform = sorted((sdk / "platforms").glob("*/android.jar"))[-1]
    apk = root / "app/build/outputs/apk/debug/app-debug.apk"
    apk.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run([tools / "aapt2", "link", "-o", apk, "-I", platform, "--manifest", manifest], check=True)
    subprocess.run([tools / "apksigner", "sign", "--ks", pathlib.Path(os.environ["HOME"]) / "delivery-test.jks",
                    "--ks-pass", "pass:android", apk], check=True)
    subprocess.run([tools / "apksigner", "verify", apk], check=True)
    record("build")
