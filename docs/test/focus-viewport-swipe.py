#!/usr/bin/env python3
"""Replay production Focus viewport and tab-strip gesture ownership; no Android device needed."""
import argparse
from pathlib import Path
from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
parser.add_argument("--checkout", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--case", choices=["blank", "compact", "all"], default="all")
args = parser.parse_args()
assets = args.checkout / "app/src/main/assets/genui"
css = "\n".join((assets / n).read_text() for n in ("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css", "openui.css"))

def frame(active, keys=("", "project"), visible=True):
    tabs = []
    for key in keys:
        label = f"[Test] {key}" if key else "Home"
        action = "focus.open" if key else "focus.exit"
        tabs.append(f'<button class="tab{" on" if active==key else ""}" role="tab" data-action="{action}" data-id="{key}">{label}</button>')
    return (f'<section class="page" data-page-id="home" {"" if visible else "hidden"}>'
            '<div class="section tabs-row"><nav class="tabs" role="tablist" data-focus-row="tabs">'
            + "".join(tabs) + '</nav><button class="tab-add" data-action="focus.add">+</button></div>'
            '<div class="focus-swipe-track"><div class="section"><h2 class="section-header">In this focus</h2>'
            '<div class="group"><div class="row">No related items found</div></div></div></div></section>')

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    for width, height in ((320, 550), (360, 620), (480, 730), (720, 880)):
        context = browser.new_context(viewport={"width":width,"height":height}, is_mobile=True, has_touch=True, reduced_motion="reduce")
        page = context.new_page()
        page.add_init_script("""window.activations = []; window.Lumo = {
            nativeFocusSwipes: () => true,
            action: (kind, body) => { if (kind === 'focus.open' || kind === 'focus.exit') activations.push([kind, JSON.parse(body).id]); }
        };""")
        shell = (assets / "shell.html").read_text().replace("{{CSS}}",css).replace("{{CONTENT}}",frame("project")).replace("{{OPENUI}}","")
        page.route("https://fixture.example.test/home", lambda route: route.fulfill(content_type="text/html", body=shell))
        page.goto("https://fixture.example.test/home")

        def swipe(start,end,y):
            page.evaluate("""([x1,x2,y]) => {
                const send = (phase,x) => lumoNativeSwipe(phase, x/document.documentElement.clientWidth, y/innerHeight);
                send(0,x1); send(1,(x1+x2)/2); send(2,x2);
            }""",[start,end,y])

        expected = [["focus.exit",""],["focus.open","project"]]
        if args.case in ("blank", "all"):
            y = height - 7
            assert page.locator(".row").bounding_box()["y"] + page.locator(".row").bounding_box()["height"] < y
            assert page.evaluate("""([x,y]) => !!document.elementFromPoint(x,y)?.closest('.focus-swipe-track')""",[width//2,y]), f"blank bottom hit falls outside the actual track at {width}×{height}"
            swipe(width*.25,width*.75,y)
            assert page.evaluate("activations") == expected[:1]
            page.evaluate("html => lumoPatch(html)",frame(""))
            swipe(width*.75,width*.25,y)
            assert page.evaluate("activations") == expected
            page.evaluate("html => lumoPatch(html)",frame("project",visible=False) + '<section class="page" data-page-id="thread">Another view</section>')
            page.evaluate("document.querySelector('[data-page-id=home]').hidden = true")
            assert page.locator("body").evaluate("(el) => getComputedStyle(el).paddingBottom") == "28px"
            swipe(width*.25,width*.75,y)
            assert len(page.evaluate("activations")) == 2
            page.reload()
        if args.case in ("compact", "all"):
            active = page.locator(".tabs .on").bounding_box()
            x,y = int(active["x"]+active["width"]/2),int(active["y"]+active["height"]/2)
            swipe(x, min(width-2,x+width*.25),y)
            assert page.evaluate("activations") == expected[:1], f"compact tab lane rejected swipe at {width}px"
            page.evaluate("html => lumoPatch(html)",frame(""))
            plus = page.locator(".tab-add").bounding_box()
            px = int(plus["x"]+plus["width"]/2)
            swipe(px,max(1,px-width*.25),y)
            assert len(page.evaluate("activations")) == 1
            keys = ("", "project", "Training", "Woodworking", "Volunteer Work", "Holidays", "Reading")
            page.evaluate("html => lumoPatch(html)",frame("project",keys))
            if width <= 480:
                assert page.locator(".tabs").evaluate("(el) => el.scrollWidth > el.clientWidth")
                active = page.locator(".tabs .on").bounding_box()
                ox = int(active["x"]+active["width"]/2)
                swipe(ox,min(width-2,ox+width*.25),y)
                assert len(page.evaluate("activations")) == 1
        context.close()
    browser.close()
print(f"Production Focus replay passed ({args.case}) at 320×550, 360×620, 480×730, 720×880.")
