#!/usr/bin/env python3
"""Replay production launcher gestures in mobile Chromium (not an S9 frame test)."""
import argparse
import time
from pathlib import Path
from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
args = parser.parse_args()
assets = Path(__file__).resolve().parents[2] / "app/src/main/assets/genui"
read = lambda name: (assets / name).read_text(encoding="utf-8")
css = "\n".join(read(name) for name in ("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css", "openui.css"))

def section(active, keys=("", "garden", "trip"), stamp="fixture", short=False, lane=False):
    tabs = "".join(
        f'<button class="tab {"on" if key == active else ""}" role="tab" data-action="{"focus.open" if key else "focus.exit"}" data-id="{key}">{key or "Home"}</button>'
        for key in keys
    )
    header = f'<section class="page" data-page-id="home"><nav class="tabs" role="tablist">{tabs}</nav>'
    if lane:
        button = f'<button class="row" id="ordinary" data-action="fixture.tap" data-id="{active or "home"}" style="width:100%;height:110px">{"Saved page" if active else "Cue"}</button>'
        content = button if active else '<div class="cue-strip" style="padding:0">' + button + '</div>'
        return header + f'<div class="focus-swipe-track"><div style="height:110px"></div>{content}</div></section>'
    if short:
        return header + '<div class="focus-swipe-track"><div id="blank">empty Focus</div></div></section>'
    return (header + '<div class="focus-swipe-track"><div id="blank" style="height:260px">' + stamp + '</div>'
            '<article data-skill="fixture" id="row" style="height:180px">[Test] existing card</article>'
            '<div class="focus-row" id="side" style="width:220px;overflow-x:auto;touch-action:pan-x">'
            '<div style="width:600px;min-width:600px;height:60px">[Test] locally scrollable row</div></div>'
            '<div id="end" style="height:700px"></div></div></section>')

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])

    def load(active="", keys=("", "garden", "trip"), reduced="no-preference", short=False, native=False, previews="", width=360, lane=False):
        context = browser.new_context(viewport={"width": width, "height": 740}, is_mobile=True,
                                      has_touch=True, reduced_motion=reduced)
        page = context.new_page()
        page.add_init_script("""window.taps = []; window.Lumo = {
          nativeFocusSwipes: () => NATIVE_SWIPE,
          action: (kind, body) => { if (['focus.open','focus.exit','fixture.tap'].includes(kind)) taps.push([kind, JSON.parse(body).id]); }
        };""".replace("NATIVE_SWIPE", "true" if native else "false"))
        shell = read("shell.html").replace("{{CSS}}", css).replace("{{CONTENT}}", section(active, keys, short=short, lane=lane) + previews).replace("{{OPENUI}}", "")
        page.route("https://fixture.example.test/home", lambda route: route.fulfill(content_type="text/html", body=shell))
        page.goto("https://fixture.example.test/home")
        cdp = context.new_cdp_session(page)
        def touch(kind, x=0, y=0):
            points = [] if kind in ("touchCancel", "touchEnd") else [{"x":x, "y":y}]
            cdp.send("Input.dispatchTouchEvent", {"type":kind, "touchPoints":points})
        return context, page, touch

    context, page, touch = load()
    track = page.locator(".focus-swipe-track")
    y = int(page.locator("#blank").bounding_box()["y"]) + 120
    tab_x = page.locator(".tabs").bounding_box()["x"]

    def drag(x1, x2, y=y):
        touch("touchStart", x1, y)
        touch("touchMove", (x1+x2)//2, y)
        touch("touchMove", x2, y)

    def wait_for(predicate, timeout=2.0):
        deadline = time.monotonic() + timeout
        while not page.evaluate("() => " + predicate):
            assert time.monotonic() < deadline, predicate
            time.sleep(0.015)

    # Offset moves with the finger while nav is stationary. Background refresh is held until release.
    drag(288, 137)
    wait_for("document.querySelector('.focus-swipe-track').style.transform.includes('translate3d')")
    assert page.evaluate("taps") == []
    assert page.locator(".tabs").bounding_box()["x"] == tab_x
    assert 27 < abs(track.evaluate("(el) => new DOMMatrix(getComputedStyle(el).transform).m41")) < 64
    page.evaluate("html => lumoPatch(html)", section("", stamp="background"))
    assert page.locator("#blank").inner_text() == "fixture"
    touch("touchEnd")
    assert page.evaluate("taps") == [["focus.open", "garden"]]
    # Simulate Android's asynchronous scope render. No snap back before arrival and no second dispatch.
    page.evaluate("html => lumoPatch(html)", section("", stamp="late background"))
    assert page.locator("#blank").inner_text() == "fixture"
    page.wait_for_timeout(142)
    assert track.evaluate("(el) => new DOMMatrix(getComputedStyle(el).transform).m41") < -55
    page.evaluate("html => lumoPatch(html)", section("garden"))
    wait_for("!document.querySelector('.focus-swipe-track').classList.contains('focus-swipe-live')")
    assert track.evaluate("(el) => getComputedStyle(el).transform") == "none"
    assert page.locator(".tabs").bounding_box()["x"] == tab_x

    drag(80, 198)
    touch("touchEnd")
    assert page.evaluate("taps") == [["focus.open", "garden"], ["focus.exit", ""]]
    page.evaluate("html => lumoPatch(html)", section(""))
    wait_for("!document.querySelector('.focus-swipe-track').classList.contains('focus-swipe-live')")

    # No previous Focus: drag is resisted and returns to rest without another bridge call.
    drag(80, 230)
    wait_for("document.querySelector('.focus-swipe-track').style.transform")
    assert 3 < track.evaluate("(el) => new DOMMatrix(getComputedStyle(el).transform).m41") < 16
    touch("touchEnd")
    wait_for("!document.querySelector('.focus-swipe-track').style.transform")

    # Cancellation releases the transform; vertical scroll, existing card gestures, and rows stay local.
    drag(288, 158)
    touch("touchCancel")
    wait_for("!document.querySelector('.focus-swipe-track').style.transform")
    card_y = int(page.locator("#row").bounding_box()["y"]) + 55
    drag(265, 106, card_y)
    touch("touchEnd")
    side_y = int(page.locator("#side").bounding_box()["y"]) + 25
    drag(197, 47, side_y)
    touch("touchEnd")
    wait_for("document.querySelector('#side').scrollLeft > 0")
    touch("touchStart", 230, y)
    touch("touchMove", 223, y-45)
    touch("touchMove", 220, y-110)
    touch("touchEnd")
    wait_for("window.scrollY > 0")
    assert page.evaluate("taps") == [["focus.open", "garden"], ["focus.exit", ""]]
    context.close()

    context, page, touch = load(keys=("",))
    assert page.locator(".focus-swipe-ready").count() == 0
    drag(250, 110)
    touch("touchEnd")
    assert page.evaluate("taps") == []
    context.close()

    context, page, touch = load()
    # Android shell's injected tool may be left unspecified. Desktop mouse drags do not page.
    for expected_type in ("mouse", ""):
        page.evaluate("""type => {
          const node = document.querySelector('#blank');
          [['pointerdown',270],['pointermove',180],['pointermove',110],['pointerup',110]].forEach(([eventType,x]) => {
            node.dispatchEvent(new PointerEvent(eventType, {bubbles:true,pointerType:type,pointerId:3,
              isPrimary:true,clientX:x,clientY:180,button:0}));
          });
        }""", expected_type)
        assert page.evaluate("taps") == ([] if expected_type else [["focus.open", "garden"]])
    page.evaluate("html => lumoPatch(html)", section("garden"))
    page.evaluate("""() => {
      const node = document.querySelector('#blank');
      [['touchstart',85],['touchmove',160],['touchmove',240],['touchend',240]].forEach(([eventType,x]) => {
        const t = new Touch({identifier:2,target:node,clientX:x,clientY:180});
        node.dispatchEvent(new TouchEvent(eventType, {bubbles:true,
          touches:eventType==='touchend'?[]:[t],changedTouches:[t]}));
      });
    }""")
    assert page.evaluate("taps") == [["focus.open", "garden"], ["focus.exit", ""]]
    context.close()

    context, page, touch = load(short=True)
    assert page.locator(".focus-swipe-track").bounding_box()["height"] > 580
    drag(250, 110, 580)
    touch("touchEnd")
    assert page.evaluate("taps") == [["focus.open", "garden"]]
    context.close()

    context, page, touch = load(reduced="reduce")
    drag(250, 110)
    assert page.locator(".focus-swipe-live").count() == 0
    touch("touchEnd")
    assert page.evaluate("taps") == [["focus.open", "garden"]]
    page.evaluate("html => lumoPatch(html)", section("garden"))
    assert page.locator(".focus-swipe-live").count() == 0
    context, page, touch = load(native=True)
    drag(250, 110)
    touch("touchEnd")
    assert page.evaluate("taps") == []  # Android DOM events are not a second swiper.

    def native(phase, x, y):
        page.evaluate("""([phase,x,y]) => lumoNativeSwipe(phase, x/document.documentElement.clientWidth, y/innerHeight)""",
                      [phase,x,y])

    for action_y in (int(page.locator("#row").bounding_box()["y"]) + 50, 24):
        native(0, 255, action_y)
        native(1, 170, action_y)
        native(2, 85, action_y)
        assert page.evaluate("taps") == []  # Existing cards and tab chrome own their targets.
    native(0, 255, y)
    native(1, 145, y)
    wait_for("document.querySelector('.focus-swipe-track').style.transform")
    assert page.evaluate("taps") == []
    native(3, 0, 0)
    wait_for("!document.querySelector('.focus-swipe-track').style.transform")

    native(0, 255, y)
    native(1, 160, y)
    native(2, 85, y)
    assert page.evaluate("taps") == [["focus.open", "garden"]]
    page.evaluate("html => lumoPatch(html)", section("garden"))
    wait_for("!document.querySelector('.focus-swipe-track').classList.contains('focus-swipe-live')")
    context.close()

    # A real adjacent frame is already visible before release and does not wait for the slow scope render.
    previews = '<template data-focus-neighbor="garden"><article>[Test] next tab</article></template>'
    context, page, touch = load(native=True, previews=previews)
    y = int(page.locator("#blank").bounding_box()["y"]) + 120
    track = page.locator(".focus-swipe-track")
    tabs_x = page.locator(".tabs").bounding_box()["x"]
    native(0, 280, y)
    for x in (250, 220, 180, 128):
        native(1, x, y)
        assert abs(track.evaluate("(el) => new DOMMatrix(getComputedStyle(el).transform).m41") - (x - 280)) < 1
        assert abs(page.locator(".focus-swipe-peek").bounding_box()["x"] - (360 + x - 280)) < 1
    assert page.evaluate("taps") == []
    assert page.locator(".tabs").bounding_box()["x"] == tabs_x
    assert page.locator(".focus-swipe-peek").get_attribute("inert") == ""
    native(2, 128, y)
    assert page.evaluate("taps") == [["focus.open", "garden"]]
    # CSS settles the adjacent frame while native is still rebuilding. The late patch doesn't start a second glide.
    page.evaluate("html => lumoPatch(html)", section("", stamp="old refresh") + previews)
    wait_for("Math.abs(document.querySelector('.focus-swipe-peek').getBoundingClientRect().x) < 1")
    assert page.locator(".tabs [role=tab].on").inner_text() == "Home"
    page.evaluate("html => lumoPatch(html)", section("garden", stamp="[Test] next tab"))
    wait_for("!document.querySelector('.focus-swipe-peek')")
    assert page.locator(".focus-swipe-peek").count() == 0
    assert page.locator(".tabs [role=tab].on").inner_text() == "garden"
    assert track.evaluate("(el) => getComputedStyle(el).transform") == "none"
    print("Measured native-packet replay: page matched four finger positions within 1 CSS px and landed before the delayed scope response.")
    context.close()

    # Reproduce the asymmetric S9 lane using the same y over two different ordinary controls.
    for width in (320, 360, 480, 720):
        context, page, touch = load(native=True, width=width, lane=True)
        ordinary = page.locator("#ordinary")
        lane_y = int(ordinary.bounding_box()["y"]) + 50
        page.touchscreen.tap(width//2, lane_y)
        assert page.evaluate("taps") == [["fixture.tap", "home"]]

        # This stands in for a click generated by Chromium as the native gesture ends. No control opens.
        touch("touchStart", int(width*.70), lane_y)
        native(0, int(width*.70), lane_y)
        native(1, int(width*.45), lane_y)
        touch("touchEnd")
        native(2, int(width*.30), lane_y)
        assert page.evaluate("taps") == [["fixture.tap", "home"], ["focus.open", "garden"]]
        page.evaluate("html => lumoPatch(html)", section("garden", lane=True))
        wait_for("!document.querySelector('.focus-swipe-track').classList.contains('focus-swipe-live')")
        assert int(ordinary.bounding_box()["y"]) + 50 == lane_y

        native(0, int(width*.30), lane_y)
        native(1, int(width*.55), lane_y)
        native(2, int(width*.70), lane_y)
        assert page.evaluate("taps") == [["fixture.tap", "home"], ["focus.open", "garden"], ["focus.exit", ""]]
        page.evaluate("html => lumoPatch(html)", section("", lane=True))
        wait_for("!document.querySelector('.focus-swipe-track').classList.contains('focus-swipe-live')")
        x = width//2
        native(0, x, lane_y)
        native(1, x-int(width*.06), lane_y)
        native(2, x-int(width*.06), lane_y)
        assert len(page.evaluate("taps")) == 3  # Short moves are not a tab change at any width.
        wait_for("!document.querySelector('.focus-swipe-track').classList.contains('focus-swipe-live')")
        page.touchscreen.tap(x, lane_y)
        assert page.evaluate("taps")[-1] == ["fixture.tap", "home"]  # Fresh tap isn't suppressed.
        context.close()
    print("Bidirectional same-lane native replay passed at 320/360/480/720 CSS px, including click and short-drag guards.")
    browser.close()
print("Launcher swipe passed: stationary controls, bounded drag, delayed handoff, edge/cancel, rows and vertical scroll, Home only, short page gutters, untyped input, touch fallback, reduced motion, native packets and DOM deduplication.")
