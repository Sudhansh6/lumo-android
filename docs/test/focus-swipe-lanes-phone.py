#!/usr/bin/env python3
"""Exercise a selected Focus's forward/reverse swipes using the same starting lane."""
import argparse
import re
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--adb", default="adb")
p.add_argument("--focus", required=True, help="The visible tab immediately to Home's right.")
p.add_argument("--lanes", nargs="+", type=float, default=[.2793, .3694],
               help="Test viewport height fractions. Pick lanes containing ordinary controls, not true scrollers.")
args = p.parse_args()
a = args.adb
pkg = "com.sudhansh6.lumo"
tmp = "/data/local/tmp/lumo-focus-lanes-" + secrets.token_hex(6) + ".xml"


def cmd(*parts):
    return subprocess.check_output([a, *map(str, parts)], timeout=20).decode()


def require_home_window():
    if not any("mCurrentFocus=Window" in line and pkg + "/" + pkg + ".MainActivity" in line
               for line in cmd("shell", "dumpsys", "window").splitlines()):
        raise RuntimeError("Lumo Home isn't in front. Stopped without further input.")


def selection():
    for _ in range(3):
        require_home_window()
        cmd("shell", "uiautomator", "dump", tmp)
        tree = ET.fromstring(cmd("exec-out", "cat", tmp))
        for node in tree.iter("node"):
            if node.get("selected") == "true" and node.get("text") in ("Home", args.focus):
                return node.get("text")
    return None


try:
    w, h = map(int, re.findall(r"(\d+)x(\d+)", cmd("shell", "wm", "size"))[-1])
    if selection() != "Home":
        raise RuntimeError("Select Home before starting this test.")
    for lane in args.lanes:
        if not .15 < lane < .85:
            raise ValueError("Choose test lanes inside the body, away from system strips.")
        y = round(lane * h)
        for from_x, to_x, expected in ((.79, .195, args.focus), (.195, .79, "Home")):
            require_home_window()
            cmd("shell", "input", "swipe", round(w*from_x), y, round(w*to_x), y, 560)
            time.sleep(1.0)
            if selection() != expected:
                raise RuntimeError(f"Lane {lane:.1%} did not select the expected tab.")
        print(f"PASS: both directions on the same {lane:.1%} lane; Home is back.", flush=True)
finally:
    cmd("shell", "rm", "-f", tmp)
