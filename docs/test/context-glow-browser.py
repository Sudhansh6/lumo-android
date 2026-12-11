#!/usr/bin/env python3
"""Check Home's stationary contextual cue in the actual WebView shell and styles."""
import argparse
from pathlib import Path

from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
parser.add_argument("--screenshots", type=Path, help="optional output directory for synthetic Home screenshots")
parser.add_argument("--compare", action="store_true", help="show the alternate diffuse-wash design in the synthetic preview")
args = parser.parse_args()
assets = Path(__file__).resolve().parents[2] / "app/src/main/assets/genui"
read = lambda name: (assets / name).read_text(encoding="utf-8")
css = "\n".join(read(name) for name in ("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css"))
# The real WebView is transparent over the native canvas; simulate that canvas for the fixture.
css += "\nhtml { background: var(--canvas); }"

quiet = '<section class="page" data-page-id="home"><div class="section needs-calm"><p>Nothing needs you</p></div></section>'
needs = (
    '<section class="page" data-page-id="home"><div class="section" data-section="needs">'
    '<h2 class="section-header">Needs you</h2><div class="group">'
    '<button class="row" data-action="moment.act" data-id="synthetic"><span class="row-text">'
    '<span class="row-title">Review the trip checklist</span><span class="row-sub">Synthetic example</span>'
    '</span></button><button class="row" data-action="moment.act" data-id="synthetic-second">'
    '<span class="row-text"><span class="row-title">Check the evening train</span></span>'
    '</button></div></div></section>'
)

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    for motion in ("no-preference", "reduce"):
        page = browser.new_page(viewport={"width": 360, "height": 280}, is_mobile=True, has_touch=True, reduced_motion=motion)
        page.add_init_script("""window.taps = []; window.Lumo = {
          action: (name, body) => { if (name === 'moment.act') taps.push(JSON.parse(body).id); }
        };""")
        shell = read("shell.html").replace("{{CSS}}", css).replace("{{CONTENT}}", quiet).replace("{{OPENUI}}", "")
        page.route("https://fixture.example.test/context", lambda route: route.fulfill(content_type="text/html", body=shell))
        page.goto("https://fixture.example.test/context")
        assert page.get_by_text("Nothing needs you").is_visible()
        assert page.locator("[data-section=needs]").count() == 0
        if motion == "no-preference" and args.screenshots:
            args.screenshots.mkdir(parents=True, exist_ok=True)
            page.screenshot(path=args.screenshots / "lumo-home-quiet.png")
        for theme in ("dark", "light"):
            page.evaluate("([theme,html]) => { lumoTheme(theme); lumoPatch(html); }", [theme, needs])
            heading = page.get_by_role("heading", name="Needs you", exact=True)
            assert heading.count() == 1 and heading.is_visible()
            assert heading.evaluate("el => getComputedStyle(el, '::before').content") == "none", "no heading icon"
            contrast = heading.evaluate("""el => {
              const channels = css => css.match(/[\\d.]+/g).map(Number);
              const ink = channels(getComputedStyle(el).color);
              const canvas = channels(getComputedStyle(document.documentElement).backgroundColor);
              const a = ink[3] ?? 1;
              const blended = ink.slice(0, 3).map((c, i) => c * a + (1 - a) * canvas[i]);
              const luminance = rgb => rgb.slice(0, 3).map(c => c / 255).map(c => c <= .04045 ? c / 12.92 : ((c + .055) / 1.055) ** 2.4)
                .reduce((s, c, i) => s + c * [.2126, .7152, .0722][i], 0);
              const fg = luminance(blended), bg = luminance(canvas);
              return (Math.max(fg, bg) + .05) / (Math.min(fg, bg) + .05);
            }""")
            assert contrast >= 4.5, f"{theme} heading text contrast must meet 4.5:1, got {contrast:.2f}"
            group = page.locator("[data-section=needs] > .group")
            cue = group.evaluate("""el => {
              const shape = getComputedStyle(el, '::before');
              return [parseFloat(shape.width) / el.clientWidth, shape.height, shape.backgroundImage, shape.animationName, shape.pointerEvents];
            }""")
            assert 0.33 < cue[0] < 0.35 and cue[1] == "32px" and "linear-gradient" in cue[2] and "radial-gradient" in cue[2]
            assert cue[3:] == ["none", "none"], "cue must not animate or intercept input"
            page.evaluate("for (let i=0; i<5; i++) { window.lumoBack(); window.lumoPoint?.(); }")
            assert page.evaluate("typeof window.lumoPoint") == "undefined"
            assert page.locator(".lumo-pointer").count() == 0
            page.get_by_role("button", name="Review the trip checklist Synthetic example").tap()
            if motion == "no-preference" and args.screenshots:
                page.screenshot(path=args.screenshots / f"lumo-home-context-{theme}.png")
                if args.compare:
                    alt = page.add_style_tag(content="""
                      [data-page-id=home] [data-section=needs] > .group::before{
                        width:43%;height:48px;
                        background:linear-gradient(126deg,var(--attention-wash),transparent 43%);
                      }
                    """)
                    page.screenshot(path=args.screenshots / f"lumo-home-context-alternate-{theme}.png")
                    alt.evaluate("style => style.remove()")
        assert page.evaluate("taps") == ["synthetic"] * 2
        page.evaluate("lumoPatch", quiet)
        assert page.locator("[data-section=needs]").count() == 0
        page.close()
    browser.close()

print("Context glow appears only on Needs you; static, accessible, and passes taps in both themes and motion modes.")
