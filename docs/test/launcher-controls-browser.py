#!/usr/bin/env python3
"""Mobile CSS check for Focus controls; the native Settings/keyboard routes need the device."""
import argparse
from pathlib import Path
from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
args = parser.parse_args()
assets = Path(__file__).resolve().parents[2] / "app/src/main/assets/genui"
read = lambda name: (assets / name).read_text(encoding="utf-8")
css = "\n".join(read(name) for name in ("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css"))


def section(tab_count):
    tabs = ['<button class="tab on" role="tab" aria-selected="true" data-action="focus.exit">Home</button>']
    for n in range(tab_count):
        tabs.append(f'<button class="tab" role="tab" data-action="focus.open" data-id="focus-{n}">Long Focus name number {n}</button>')
    return (
        '<section class="page" data-page-id="home"><div class="section tabs-row">'
        '<nav class="tabs" role="tablist" data-focus-row="tabs">' + "".join(tabs) +
        '</nav><button class="tab-add" type="button" data-action="focus.add" aria-label="Add a focus">'
        '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" '
        'stroke-linecap="round" aria-hidden="true"><path d="M12 5v14M5 12h14"/></svg></button>'
        + ('<button class="focus-options tab-more" data-action="focus.options" data-id="focus-0">⋯</button>' if tab_count else '')
        + '</div></section>'
    )


with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    context = browser.new_context(viewport={"width": 320, "height": 540}, is_mobile=True, has_touch=True)
    page = context.new_page()
    page.add_init_script("""window.taps = []; window.Lumo = {
      action: (kind, body) => { if (kind === 'focus.add') taps.push(kind); }
    };""")
    shell = read("shell.html").replace("{{CSS}}", css).replace("{{CONTENT}}", section(0)).replace("{{OPENUI}}", "")
    page.route("https://fixture.example.test/home", lambda route: route.fulfill(content_type="text/html", body=shell))
    page.goto("https://fixture.example.test/home")
    plus = page.get_by_role("button", name="Add a focus")
    assert page.get_by_role("tab").count() == 1
    assert plus.is_visible()
    plus.tap()
    assert page.evaluate("taps") == ["focus.add"], "a tap must reach the production shell’s action bridge"

    for theme in ("light", "dark"):
        page.evaluate("input => { lumoTheme(input[0]); lumoPatch(input[1]); }", [theme, section(9)])
        tabs = page.get_by_role("tablist")
        tabs.evaluate("node => { node.scrollLeft = node.scrollWidth; }")
        assert tabs.evaluate("node => node.scrollLeft") > 0, "the test must actually overflow"
        box = plus.bounding_box()
        assert box and box["width"] >= 48 and box["height"] >= 48
        assert 0 <= box["x"] and box["x"] + box["width"] <= page.viewport_size["width"]
        assert not tabs.evaluate("node => node.contains(document.querySelector('.tab-add'))")
        ratio = plus.evaluate("""node => {
          const parts = v => v.match(/[\\d.]+/g).map(Number);
          const light = rgb => rgb.slice(0,3).map(x => x/255)
            .map(x => x <= .04045 ? x/12.92 : ((x+.055)/1.055)**2.4)
            .reduce((n,x,i) => n + x*[.2126,.7152,.0722][i],0);
          const style = getComputedStyle(node), blend = parts(style.backgroundColor);
          const base = style.getPropertyValue('--canvas').trim().slice(1).match(/../g).map(x => parseInt(x,16));
          const alpha = blend[3] ?? 1;
          const bg = blend.slice(0,3).map((x,i) => alpha*x + (1-alpha)*base[i]);
          const a = light(parts(style.color)), b = light(bg);
          return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);
        }""")
        assert ratio >= 3, f"the {theme} plus icon needs at least 3:1 contrast, got {ratio:.2f}"
        plus.tap()
    assert page.evaluate("taps") == ["focus.add"] * 3
    browser.close()
print("Add Focus remained readable, tappable and onscreen at 320 CSS px in dark and light, with one or ten tabs.")
