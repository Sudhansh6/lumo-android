#!/usr/bin/env python3
"""Headless synthetic test for browser-derived, not supplied, reader recipes."""
import argparse
import json
from pathlib import Path
from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
args = parser.parse_args()
assets = Path(__file__).resolve().parents[2] / "app/src/main/assets/connectors"
candidate = (assets / "discover.js").read_text()
read = (assets / "generic.js").read_text()
origin = "https://inventory.example.test"
url = origin + "/safe-list"

def page_of(ids, tag="article", css="inventory-row", title_tag="h2", wrong=False):
    rows = []
    for i in ids:
        link = "https://wrong.example.test/leak" if i == "bad" else f"/record/{i}"
        rows.append(f'<{tag} class="{css}"><{title_tag}>Synthetic {i} never leaves probe</{title_tag}><a href="{link}">Open</a></{tag}>')
    return "<main><section>" + "".join(rows) + "</section></main>"

with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    page = browser.new_page()
    page.route("**/*", lambda route: route.fulfill(content_type="text/html", body=page_of(["01","02","03"])) if route.request.url == url else route.abort())
    page.goto(url)
    def probe(mode, recipe=None, grant=url):
        return page.evaluate("var LUMO_DISCOVERY = "+json.dumps(dict(mode=mode,recipe=recipe,url=grant))+";\n"+candidate)
    learned = probe("discover")
    assert learned and learned["verified"] == 3
    assert "Synthetic" not in json.dumps(learned) and "/record/" not in json.dumps(learned)
    assert probe("discover", grant=origin+"/another") is None
    assert probe("discover", grant="not-a-url") is None
    page.set_content(page_of(["04","05","06","07"]))
    assert probe("verify", learned["recipe"]["primary"]) == dict(version=1,verified=4)
    extracted = page.evaluate("var LUMO_HINTS = "+json.dumps({"reader":learned["recipe"]})+";\n"+read)
    assert [x["href"] for x in extracted["rows"]] == [origin+"/record/"+i for i in ["04","05","06","07"]]
    page.set_content(page_of(["01","01","03"]))
    assert probe("discover") is None
    page.set_content(page_of(["01","02","bad"]))
    assert probe("discover") is None
    page.set_content("<main>"+page_of(["1","2","3"],css="one")[6:-7]+page_of(["4","5","6"],css="two")[6:-7]+"</main>")
    assert probe("discover") is None
    page.set_content(page_of(["01","02","03"],tag="li",css="retitled",title_tag="h3"))
    assert probe("verify", learned["recipe"]["primary"]) is None
    repaired = probe("discover")
    assert repaired and repaired != learned
    assert probe("verify", repaired["recipe"]["primary"])["verified"] == 3
    page.set_content(page_of(["01","02","03"]).replace('<article class="inventory-row">','<article class="inventory-row" hidden>',1))
    assert probe("discover") is None
    page.set_content('<form><input type=password></form>'+page_of(["01","02","03"]))
    assert probe("discover") is None
    browser.close()
print("Observed ordinary browser markup, derived selectors, proved held-out extraction, rejected wrong scopes and re-derived after layout change.")
