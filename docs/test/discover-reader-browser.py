#!/usr/bin/env python3
"""Headless synthetic test for browser-derived, not supplied, reader recipes."""
import argparse
import base64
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
    def dated_page(ids, date):
        return page_of(ids).replace('</h2>', '</h2><time datetime="' + date + '">Publication date</time>')
    date = "2026-12-13T10:55:00Z"
    page.set_content(dated_page(["01","02","03"], date))
    timed = probe("discover")
    assert timed["recipe"]["primary"]["time"] == "time"
    assert date not in json.dumps(timed)
    assert all(row["time"] == date for row in probe("read", timed["recipe"]["primary"])["rows"])
    page.set_content(page_of(["01","02","03"]))
    assert all("time" not in row for row in probe("read", timed["recipe"]["primary"])["rows"])
    page.set_content(dated_page(["01","02","03"], "12/13/26"))
    assert probe("discover")["recipe"]["primary"]["time"] == ""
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
    # Exact Android snapshot policy, synthetic evidence only. External page script, script
    # attributes, resource loads and a page-provided base must not execute or change the recipe.
    snapshot = "https://lumo-reader.invalid/snapshot"
    isolated = browser.new_page()
    requested = []
    hostile = (
        '<base href="https://wrong.example.test/">'
        '<script>document.body.innerHTML = "bad"; window.probePwned = true;</script>'
        '<script src="https://wrong.example.test/script.js"></script>'
        '<img src="https://wrong.example.test/image.png" onerror="window.probePwned=true">'
        '<iframe src="https://wrong.example.test/frame"></iframe>'
    )
    def offline_response(route):
        requested.append(route.request.url)
        if route.request.url == snapshot:
            route.fulfill(status=200, headers={
                "Content-Type": "text/html; charset=UTF-8",
                "Content-Security-Policy": (assets / "snapshot.csp").read_text().strip(),
                "Cache-Control": "no-store",
                "X-DNS-Prefetch-Control": "off",
            }, body=hostile + page_of(["01","02","03"]))
        else:
            route.abort()
    isolated.route("**/*", offline_response)
    isolated.goto(snapshot, wait_until="load")
    assert not isolated.evaluate("Boolean(window.probePwned)")
    assert isolated.evaluate("document.baseURI") == snapshot
    observed = isolated.evaluate(
        "var LUMO_DISCOVERY = " + json.dumps(dict(mode="discover",url=snapshot,source=url)) + ";\n"+candidate
    )
    assert observed == learned
    rows = isolated.evaluate(
        "var LUMO_DISCOVERY = " + json.dumps(dict(mode="read",url=snapshot,source=url,
                                               recipe=observed["recipe"]["primary"])) + ";\n"+candidate
    )
    assert rows["version"] == 1
    assert [row["href"] for row in rows["rows"]] == [origin+"/record/"+i for i in ["01","02","03"]]
    assert isolated.evaluate(
        "var LUMO_DISCOVERY = " + json.dumps(dict(mode="read",url=snapshot,source=origin+"/record/01",
                                               recipe=observed["recipe"]["primary"])) + ";\n"+candidate
    ) is None
    assert requested == [snapshot], requested
    # The production renderer navigates only to a packaged shell. App-provided
    # bytes are inspected in inert template contents and never appear in its DOM.
    local = browser.new_page()
    local_fetches = []
    csp = (assets / "snapshot.csp").read_text().strip()
    shell = '<!doctype html><meta charset="utf-8"><div id="lumo-reader-proof"></div>'
    def packaged_shell(route):
        local_fetches.append(route.request.url)
        if route.request.url == snapshot:
            route.fulfill(status=200, headers={"Content-Type":"text/html; charset=UTF-8",
                "Content-Security-Policy":csp,"Cache-Control":"no-store","X-Content-Type-Options":"nosniff"},
                body=shell)
        else:
            route.abort()
    local.route("**/*", packaged_shell)
    local.goto(snapshot)
    def local_probe(mode, recipe=None, markup=None):
        cfg = json.dumps(dict(mode=mode, url=snapshot, source=url, recipe=recipe))
        evidence = base64.b64encode((markup or hostile + page_of(["01","02","03"])).encode()).decode()
        return local.evaluate(f"""(() => {{
            const LUMO_PUBLIC_HTML = new TextDecoder().decode(Uint8Array.from(atob('{evidence}'), c => c.charCodeAt(0)));
            const LUMO_DISCOVERY = {cfg};
            return {candidate};}})()""")
    static_recipe = local_probe("discover")
    assert static_recipe and static_recipe["verified"] == 3
    assert local_probe("verify", static_recipe["recipe"]["primary"])["verified"] == 3
    assert len(local_probe("read", static_recipe["recipe"]["primary"])["rows"]) == 3
    assert local_probe("discover", markup=page_of(["01","02","bad"])) is None
    assert local_probe("discover", markup=page_of(["01","02","03"]).replace('<article class="inventory-row">','<article class="inventory-row" style="display:none">',1)) is None
    assert local_probe("discover", markup='<form><input type=password></form>'+page_of(["01","02","03"])) is None
    assert not local.evaluate("Boolean(window.probePwned) || !!document.querySelector('article,img,iframe')")
    assert local_fetches == [snapshot], local_fetches
    browser.close()
print("Observed ordinary browser markup, derived selectors, proved held-out extraction, rejected wrong scopes and re-derived after layout change.")
