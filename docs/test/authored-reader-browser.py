#!/usr/bin/env python3
"""Replay the bundled reader against two synthetic layouts, without visiting a real site."""
import argparse
import json
from pathlib import Path

from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium", help="Path to Chromium if using a locally installed browser")
args = parser.parse_args()
script = (Path(__file__).resolve().parents[2] / "app/src/main/assets/connectors/generic.js").read_text()
reader = {
    "primary": {"row": ".shipment", "title": "h2", "link": "a", "preview": ".detail", "time": "time"},
    "fallback": {"row": "article", "title": ".record", "link": "a", "preview": ".description", "time": "time"},
}
first = '<div class="shipment"><h2>[Test] Parcel 42</h2><p class="detail">Ready</p><time datetime="2030-03-10">Today</time><a href="/record/42">Open</a></div>'
second = '<article><h3 class="record">[Test] Parcel 42</h3><p class="description">Ready</p><time datetime="2030-03-10">Today</time><a href="/record/42">Open</a></article>'
with sync_playwright() as playwright:
    browser = playwright.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    page = browser.new_page()
    page.route("https://fixture.example.test/list", lambda route: route.fulfill(content_type="text/html", body=first))
    page.goto("https://fixture.example.test/list")
    wire = "var LUMO_HINTS = " + json.dumps({"reader": reader}) + ";\n" + script
    initial = page.evaluate(wire)
    assert initial["rows"] == [{"title": "[Test] Parcel 42", "href": "https://fixture.example.test/record/42",
                                "preview": "Ready", "time": "2030-03-10"}]
    assert initial["alternateRows"] == []
    page.set_content(second)
    repaired = page.evaluate(wire)
    assert repaired["rows"] == []
    assert repaired["alternateRows"] == initial["rows"]
    page.set_content('<article><h3 class="record">[Test] No record link</h3><a href="#">Open</a></article>')
    assert page.evaluate(wire)["alternateRows"][0]["href"].endswith("/list#")
    browser.close()
print("Bundled browser reader preserved the same exact record when the layout changed (no network).")
