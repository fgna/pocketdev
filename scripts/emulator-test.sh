#!/usr/bin/env bash
# Runs PocketDev on an Android emulator against a throwaway SSH server. Everything it starts it also ends.
# Needs hardware virtualization (/dev/kvm), python3, git and OpenSSH. See docs/emulator-tests.md.
set -euo pipefail
cd "$(dirname "$0")/.."

# The Android version as an API level. 26 (Android 8) is the oldest supported one.
API="${POCKETDEV_TEST_API:-35}"
IMAGE="system-images;android-$API;default;x86_64"
# The last release cannot connect on Android 8, so an update from it cannot be tested there.
[ "$API" -ge 35 ] || set -- --without-update "$@"

sdk_from_properties() { sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null || true; }
SDK=""
for candidate in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$(sdk_from_properties)" "$HOME/Android/Sdk" "$HOME/android-sdk"; do
  if [ -n "$candidate" ] && [ -d "$candidate/platform-tools" ]; then SDK="$candidate"; break; fi
done
[ -n "$SDK" ] || { echo "No Android SDK found. Set ANDROID_HOME." >&2; exit 1; }
export ANDROID_HOME="$SDK"

for tool in git ssh-keygen keytool; do
  command -v "$tool" >/dev/null || { echo "$tool is not installed." >&2; exit 1; }
done
# A PocketDev SSH command does not activate a virtual environment. Prefer the
# explicitly configured interpreter, then the documented dedicated environment.
VENV="${XDG_CACHE_HOME:-$HOME/.cache}/pocketdev/emulator-venv"
PYTHON="${POCKETDEV_TEST_PYTHON:-}"
if [ -z "$PYTHON" ]; then
  if [ -x "$VENV/bin/python" ]; then PYTHON="$VENV/bin/python"; else PYTHON=python3; fi
fi
if ! command -v "$PYTHON" >/dev/null || ! "$PYTHON" -I - <<'PY'
import os
from playwright.sync_api import sync_playwright
with sync_playwright() as playwright:
    options = {"executable_path": os.environ["POCKETDEV_CHROMIUM"]} if os.environ.get("POCKETDEV_CHROMIUM") else {}
    browser = playwright.chromium.launch(timeout=15000, **options)
    browser.close()
PY
then
  echo "Playwright Chromium is unavailable. Install it once with:" >&2
  printf '  python3 -m venv %q\n  %q -m pip install playwright==1.62.0\n  %q -m playwright install chromium\n' "$VENV" "$VENV/bin/python" "$VENV/bin/python" >&2
  echo "Or set POCKETDEV_TEST_PYTHON to an interpreter with Playwright and Chromium installed." >&2
  exit 1
fi
if [ ! -r /dev/kvm ] || [ ! -w /dev/kvm ]; then
  echo "The emulator needs /dev/kvm. If it exists, allow it once with: sudo usermod -aG kvm \"\$USER\" and sign in again." >&2
  exit 1
fi
if [ ! -x "$SDK/emulator/emulator" ] || [ ! -d "$SDK/${IMAGE//;//}" ]; then
  manager="$(find "$SDK/cmdline-tools" -name sdkmanager 2>/dev/null | sort | tail -1)"
  echo "The emulator is not installed. Install it once (about 3 GB):" >&2
  echo "  ${manager:-sdkmanager} --sdk_root=\"$SDK\" emulator \"$IMAGE\"" >&2
  exit 1
fi

echo "Building PocketDev"
bash ./gradlew assembleDebug --quiet
exec "$PYTHON" -I emulator-tests/run.py --sdk "$SDK" --image "$IMAGE" --apk app/build/outputs/apk/debug/app-debug.apk "$@"
