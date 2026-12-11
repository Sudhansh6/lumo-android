#!/usr/bin/env python3
"""Exercise Notes' drag and tap dismissal without reading or changing journal entries."""
import argparse
import re
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.sudhansh6.lumo"


def verify(adb):
    tmp = "/data/local/tmp/lumo-notes-dismiss-" + secrets.token_hex(8) + ".xml"

    def cmd(*args):
        return subprocess.check_output([adb, *map(str, args)], timeout=20).decode()

    def focus_ok():
        return any("mCurrentFocus=Window" in line and PACKAGE + "/" in line
                   for line in cmd("shell", "dumpsys", "window").splitlines())

    def assert_focus():
        if not focus_ok():
            raise RuntimeError("Lumo is not in the foreground (could be the Android shade). Stopped without further input.")

    def input_event(*args):
        assert_focus()
        cmd("shell", "input", *args)

    def surface():
        states = re.findall(r"SURFACE_SHOWN state=([A-Z_]+)",
                            cmd("logcat", "-d", "-s", "LumoLog:I"))
        return states[-1] if states else None

    def wait_for(expected):
        for _ in range(18):
            if surface() == expected and focus_ok():
                return
            time.sleep(.25)
        state = surface()
        raise RuntimeError(f"Expected Lumo {expected}; last Lumo surface: {state}.")

    def home_button():
        assert_focus()
        cmd("shell", "uiautomator", "dump", tmp)
        root = ET.fromstring(cmd("exec-out", "cat", tmp))
        label = next((n for n in root.iter("node")
                      if n.get("package") == PACKAGE and
                      "Back to Home" in (n.get("text"), n.get("content-desc"))), None)
        if label is None:
            raise RuntimeError("Notes' labeled dismissal handle wasn't found.")
        l,t,r,b = map(int, re.findall(r"\d+", label.get("bounds", "")))
        return (l+r)//2, (t+b)//2

    size = re.findall(r"(\d+)x(\d+)", cmd("shell", "wm", "size"))
    w,h = map(int, size[-1])
    try:
        wait_for("HOME")
        for mode in ("drag", "tap"):
            # Start in app content, not in Android's bottom gesture area.
            input_event("swipe", w//2, int(.946*h), w//2, int(.25*h), 470)
            wait_for("NOTES")
            x,y = home_button()
            if mode == "tap":
                input_event("tap", x, y)
            else:
                input_event("swipe", x, y, x, int(.712*h), 320)
            wait_for("HOME")
            print(f"PASS: Notes {mode} returns to Lumo Home without opening a shade.")
    finally:
        cmd("shell", "rm", "-f", tmp)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--adb", default="adb")
    verify(p.parse_args().adb)
