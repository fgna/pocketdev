"""Actual unit, HTTP integration and Playwright checks of the checked source tree."""
import http.server
import json
import os
import pathlib
import subprocess
import sys
import threading
import urllib.request

def record(check):
    home = pathlib.Path(os.environ["HOME"])
    if (home / "web-delivery.pr.json").is_file():
        tree = subprocess.check_output(["git", "rev-parse", "HEAD^{tree}"], text=True).strip()
        with (home / "web-delivery.checks.jsonl").open("a") as out:
            out.write(json.dumps({"check": check, "tree": tree}) + "\n")


ROOT = pathlib.Path.cwd()
EXPECTED = "Delivery ready"
assert json.loads((ROOT / "message.json").read_text())["message"] == EXPECTED
if sys.argv[1] == "unit":
    assert "<button" in (ROOT / "index.html").read_text()
    print("unit passed")
    record("unit")
    sys.exit(0)

server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), http.server.SimpleHTTPRequestHandler)
thread = threading.Thread(target=server.serve_forever, daemon=True)
thread.start()
url = f"http://127.0.0.1:{server.server_port}"
try:
    with urllib.request.urlopen(url + "/message.json") as response:
        assert json.load(response)["message"] == EXPECTED
    from playwright.sync_api import expect, sync_playwright
    with sync_playwright() as playwright:
        options = {"executable_path": os.environ["POCKETDEV_CHROMIUM"]} if os.environ.get("POCKETDEV_CHROMIUM") else {}
        # The fixture contains no external assets, and page traffic is restricted to this server.
        browser = playwright.chromium.launch(**options)
        try:
            page = browser.new_page()
            page.route("**/*", lambda route: route.continue_() if route.request.url.startswith(url + "/") else route.abort())
            page.goto(url)
            page.get_by_role("button", name="Show status").click()
            expect(page.get_by_role("status")).to_have_text(EXPECTED, timeout=5000)
        finally:
            browser.close()
    print("HTTP integration and Playwright passed")
    record("browser")
finally:
    server.shutdown()
    server.server_close()
