#!/usr/bin/env python3
"""Replay generic source sign-in evidence in Chromium without visiting a live site."""
import argparse
import json
from pathlib import Path

from playwright.sync_api import sync_playwright

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--chromium")
args = parser.parse_args()
script = (Path(__file__).resolve().parents[2] / "app/src/main/assets/connectors/generic.js").read_text()
host = "https://fixture.example.test"
auth_link = '<a href="/auth/signin">Hello, sign in</a>'
cases = [
    ("public storefront", "/", f"<header>{auth_link}</header><main><h1>Club shop</h1><p>Public catalog.</p></main>", {}, False, True),
    ("navigation name can mask visible sign-in copy", "/", '<nav><a href="/account/signin" aria-label="Account menu">Sign in ›</a></nav><main>Public catalog.</main>', {}, False, True),
    ("generic account affordance alone is not sign-in", "/", '<nav><a href="/account" aria-label="Account menu">Your account ›</a></nav><main>Public catalog.</main>', {}, False, False),
    ("public store with a sign-in-looking article", "/news", "<article><h1>Sign in to continue reading</h1><a href='/signin'>Sign in</a><p>Sample text.</p></article>", {}, False, False),
    ("authenticated account omits login control", "/account/orders", '<header><a href="/signout">Sign out</a></header><main><h1>Your items</h1><p>Test delivery.</p></main>', {}, False, False),
    ("sign-in route", "/ap/signin", '<main><h1>Welcome</h1><form><input type="email"><button>Continue</button></form></main>', {}, True, False),
    ("visible credential form", "/private", '<main><h1>Account</h1><form><input type="password"><button>Sign in</button></form></main>', {}, True, False),
    ("explicit access gate", "/account/orders", '<main><h1>Sign in to view your items</h1><a href="/signin">Sign in</a></main>', {}, True, False),
    ("hidden or footer-only login is not evidence", "/blog", '<header><a hidden href="/login">Sign in</a></header><main><h1>News</h1></main><footer><a href="/login">Log in</a></footer>', {}, False, False),
    ("newsletter and decorative QR not a gate", "/events/auth/article", '<main><h1>Event tickets</h1><img alt="QR for poster"><button>Sign up</button></main>', {}, False, False),
    ("profile opts in to recognizing QR-linked sign-in", "/", '<main><h1>Connect a device</h1><canvas width="200" height="200" aria-label="QR code"></canvas></main>', {"mode": "list", "signIn": "qr"}, True, False),
    ("hidden login modal does not block", "/store", '<main><h1>Store</h1><form aria-hidden="true"><input type="password"><button>Sign in</button></form></main>', {}, False, False),
    ("registration is not login", "/register", '<main><h1>New account</h1><form><input type="password"><button>Register</button><a href="/signin">Sign in</a></form></main>', {}, False, False),
]
with sync_playwright() as playwright:
    browser = playwright.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
    page = browser.new_page()
    for name, path, html, hints, blocked, optional in cases:
        page.route("**/*", lambda route: route.fulfill(content_type="text/html; charset=utf-8", body=html))
        page.goto(host + path)
        output = page.evaluate("var LUMO_HINTS = " + json.dumps(hints) + ";\n" + script)
        assert output["loggedOut"] == blocked, (name, "blocked", output.get("loggedOut"))
        assert output["signInAvailable"] == optional, (name, "optional", output.get("signInAvailable"))
        if name == "public storefront":
            assert output["ready"] and "Public catalog." in output["html"]
            assert "signInUrl" not in output
        page.unroute("**/*")
    browser.close()
print(f"{len(cases)} synthetic browser fixtures passed; no live sites or sign-ins.")
