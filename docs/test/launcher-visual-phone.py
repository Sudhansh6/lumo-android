#!/usr/bin/env python3
"""Read/tap only the foreground Lumo launcher; save local QA PNGs, not UI dumps."""
import argparse
import re
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.sudhansh6.lumo"

def run(adb, out):
    tmp = "/data/local/tmp/lumo-visual-" + secrets.token_hex(8) + ".xml"
    settings = ("Lumo settings", "Settings")
    def cmd(*args):
        return subprocess.check_output([adb, *args], timeout=20)
    def shell(*args):
        return cmd("shell", *args)
    def foreground():
        lines = shell("dumpsys", "window").decode().splitlines()
        return any("mCurrentFocus=Window" in line and PKG + "/" in line for line in lines)
    def nodes():
        if not foreground():
            raise RuntimeError("Lumo is not in the foreground; stopped without sending input.")
        shell("uiautomator", "dump", tmp)
        return [n for n in ET.fromstring(cmd("exec-out", "cat", tmp)).iter("node") if n.get("package") == PKG]
    def matches(n, labels):
        return any(n.get(k, "").strip().casefold() in labels for k in ("text", "content-desc"))
    def grab(name):
        if not foreground():
            return
        data = cmd("exec-out", "screencap", "-p")
        if foreground() and data.startswith(b"\x89PNG\r\n\x1a\n"):
            (out / name).write_bytes(data)
    def find(what):
        labels = {x.casefold() for x in what}
        return next((n for n in nodes() if matches(n, labels)), None)
    def press(n):
        if n is None or not foreground():
            return False
        x1,y1,x2,y2 = map(int, re.findall(r"\d+", n.get("bounds", "")))
        if x2 <= x1 or y2 <= y1:
            return False
        shell("input", "tap", str((x1+x2)//2), str((y1+y2)//2))
        return True
    def ime():
        d = shell("dumpsys", "input_method").decode()
        return "mInputShown=true" in d
    try:
        add = find(("Add a focus", "Add Focus"))
        gear = find(("Lumo settings",))
        print("Home: Add Focus=%s, Lumo settings=%s" % (add is not None, gear is not None), flush=True)
        grab("home.png")
        if not press(gear):
            raise RuntimeError("Direct settings button was not exposed by the phone.")
        time.sleep(.5)
        ok = find(settings) is not None and not ime()
        print("Direct settings with keyboard closed:", ok, flush=True)
        if not ok:
            raise RuntimeError("Settings entry not verified.")
        grab("settings.png")
        shell("input", "keyevent", "KEYCODE_BACK")
        time.sleep(.35)
        if not press(find(("Search or ask", "Search or ask Lumo"))):
            raise RuntimeError("Search opening control not visible; stopped.")
        time.sleep(.5)
        options = ("Settings", "New note", "Past chats", "Timer")
        current = nodes()
        shortcuts = [x for x in options if any(matches(n, {x.casefold()}) for n in current)]
        keyboard = ime()
        print("Search keyboard visible:", keyboard, "; visible shortcuts:", ", ".join(shortcuts), flush=True)
        grab("search-ime.png")
        if foreground():
            shell("input", "keyevent", "KEYCODE_BACK")
        return bool(add is not None and ok and keyboard and len(shortcuts) == len(options))
    finally:
        shell("rm", "-f", tmp)

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--adb", default="adb")
    p.add_argument("out", type=Path)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    raise SystemExit(0 if run(args.adb, args.out) else 1)
