#!/usr/bin/env python3
"""Production shell replay for fast swipes during a delayed Focus render."""
import argparse
from pathlib import Path
from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
args = parser.parse_args()
assets = Path(__file__).resolve().parents[2] / "app/src/main/assets/genui"
css = "\n".join((assets / n).read_text() for n in ("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css", "openui.css"))

def page_html(active="", order=("", "garden", "trip"), neighbor=True, protected=False, launch_route=False):
    buttons = []
    for key in order:
        buttons.append(f'<button class="tab{" on" if active==key else ""}" role="tab" data-id="{key}" data-action="{"focus.open" if key else "focus.exit"}">{key or "Home"}</button>')
    neighbor_html = ""
    if neighbor:
        protected_item = ('<div class="focus-row" style="width:100%;touch-action:pan-x"><div style="width:800px;min-width:800px;height:220px">Scrolling child</div></div>'
                          if protected else '<p>Empty Focus</p>')
        neighbor_html = '<template data-focus-neighbor="garden">' + protected_item + '</template>'
    route_html = ('<button id="open-other" data-open="thread" type="button">Thread</button>'
                  '<section class="page" data-page-id="thread" hidden>Thread</section>') if launch_route else ""
    return ('<section class="page" data-page-id="home">'
            '<div class="section tabs-row"><nav class="tabs" role="tablist">' + "".join(buttons) + '</nav></div>'
            '<div class="focus-swipe-track"><p>Empty lane for gestures</p></div></section>' + neighbor_html + route_html)

bridge = """window.events = [];
window.Lumo = {nativeFocusSwipes:() => true, action:(kind, body) => {
  const {id,from,step} = JSON.parse(body);
  if (kind === 'focus.open') events.push([kind,id]);
  if (kind === 'focus.replay_swipe') {
    const tabs = [...document.querySelectorAll('.tabs .tab')];
    const current = tabs.findIndex(tab => tab.classList.contains('on'));
    events.push([kind,from,step,tabs[current+step]?.dataset.id]);
  }
}};"""

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    # First exercise the reported failure. Remaining cases guard transaction semantics.
    for case in ("after release", "during drag", "latest pin order", "new touch", "cancel", "stale commit", "timeout", "navigation", "scroller"):
        context = browser.new_context(viewport={"width":360,"height":740},is_mobile=True,has_touch=True)
        page=context.new_page()
        page.add_init_script(bridge)
        shell=(assets/"shell.html").read_text().replace("{{CSS}}",css).replace("{{CONTENT}}",page_html(protected=case=="scroller", launch_route=case=="navigation")).replace("{{OPENUI}}","")
        page.route("https://fixture.example.test/home", lambda route: route.fulfill(content_type="text/html",body=shell))
        page.goto("https://fixture.example.test/home")

        def packet(phase,x,y=260):
            page.evaluate("([phase,x,y])=>lumoNativeSwipe(phase,x/document.documentElement.clientWidth,y/innerHeight)",[phase,x,y])

        def first():
            packet(0,265)
            packet(1,180)
            packet(2,95)

        def reverse(release=True,y=260):
            packet(0,90,y)
            packet(1,165,y)
            if release: packet(2,240,y)

        first()
        assert page.evaluate("events") == [["focus.open","garden"]]
        page.wait_for_selector(".focus-swipe-peek")
        assert page.locator(".focus-swipe-peek").get_attribute("inert") == ""
        # Animation finish event runs after visual placement. Leave a real async render interval.
        page.wait_for_timeout(285)
        assert abs(page.locator(".focus-swipe-peek").bounding_box()["x"]) < 1
        assert page.locator(".tab.on").inner_text() == "Home"
        reverse(release=case not in ("during drag","cancel"),y=115 if case=="scroller" else 260)
        assert page.evaluate("events") == [["focus.open","garden"]], f"{case}: replayed before real commit"
        if case == "cancel":
            packet(3,0)
        elif case == "new touch":
            page.touchscreen.tap(180,420)
        elif case == "navigation":
            page.evaluate("document.querySelector('#open-other').click()")
        elif case == "timeout":
            page.wait_for_timeout(1180)
        order=("", "trip", "garden") if case=="latest pin order" else ("","garden","trip")
        page.evaluate("html => lumoPatch(html)",page_html("trip" if case=="stale commit" else "garden",order,neighbor=False,launch_route=case=="navigation"))
        if case == "during drag":
            packet(2,240)
        if case in ("after release","during drag","latest pin order"):
            assert page.evaluate("events") == [["focus.open","garden"],["focus.replay_swipe","garden",-1,"trip" if case=="latest pin order" else ""]], case
            # Duplicated payload/refresh must not fire the same queued intent twice.
            page.evaluate("html => lumoPatch(html)",page_html("garden",order,neighbor=False))
            assert len(page.evaluate("events")) == 2, case
        else:
            assert page.evaluate("events") == [["focus.open","garden"]], case
        context.close()
    browser.close()
print("Fast reversal replay passed: before/after commit, latest order, stale commit, cancel, new touch, timeout, navigation, and scroll lane.")
