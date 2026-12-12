#!/usr/bin/env python3
"""Exercise the packaged shape-only probe with synthetic page content and no network."""
import argparse
import json
from pathlib import Path
from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
code = (root / "app/src/main/java/com/sudhansh6/lumo/IsolatedBrowserStructure.kt").read_text()
template = code.split('val script = """', 1)[1].split('"""', 1)[0]
actual = "https://isolated.example.test/"
label = "Fixture list"

def script(url=actual, name=label):
    return template.replace("${JSONObject.quote(page)}", json.dumps(url)).replace(
        "${JSONObject.quote(label)}", json.dumps(name))

with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    page = browser.new_page()
    visits = []
    def intercept(route):
        visits.append(route.request.url)
        if route.request.url == actual:
            route.fulfill(content_type="text/html", body="<main>Signed out</main>")
        else:
            route.abort()
    page.route("**/*", intercept)
    page.goto(actual)
    assert page.evaluate(script()) is None
    markup = '<section role="grid" aria-label="Fixture list">' + (
        '<div role="row">Private text must not be copied</div>' * 3) + '</section>'
    page.set_content(markup)
    assert page.evaluate(script()) == "ROWS:3"
    assert page.evaluate(script(actual + "other")) is None
    assert page.evaluate(script(name="Other list")) is None
    page.set_content(markup + markup)
    assert page.evaluate(script()) is None
    page.set_content(markup.replace('role="row"', 'role="row" hidden'))
    assert page.evaluate(script()) is None
    page.set_content('<section role="grid" aria-label="Fixture list">' + '<div role="row">Test</div>' * 51 + '</section>')
    assert page.evaluate(script()) is None
    assert visits == [actual]
    browser.close()
print("Verified: shape-only count, signed-out denial, wrong document, ambiguous list, hidden rows, and count cap.")
