#!/usr/bin/env python3
"""Smoke-check a public-only source's manual sign-in and the actual Mind skill body."""
import argparse
import re
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--adb", default="adb")
p.add_argument("--source", default="Amazon")
args = p.parse_args()
pkg = "com.sudhansh6.lumo"
tmp = "/data/local/tmp/lumo-source-mind-" + secrets.token_hex(5) + ".xml"


def cmd(*parts):
    return subprocess.check_output([args.adb, *map(str, parts)], timeout=22).decode()


def focus():
    return next((line for line in cmd("shell", "dumpsys", "window").splitlines() if "mCurrentFocus=Window" in line), "")


def nodes():
    if pkg + "/" not in focus():
        raise RuntimeError("Lumo left the foreground. Stopped.")
    cmd("shell", "uiautomator", "dump", tmp)
    return [n for n in ET.fromstring(cmd("exec-out", "cat", tmp)).iter("node") if n.get("package") == pkg]


def labels(items):
    return {v for n in items for v in (n.get("text", ""), n.get("content-desc", ""))}


def tap(items, title):
    exact = [n for n in items if title in (n.get("text"), n.get("content-desc"))]
    if len(exact) != 1 or pkg + "/" not in focus():
        return False
    l,t,r,b = map(int, re.findall(r"\d+", exact[0].get("bounds", "")))
    if l >= r or t >= b:
        return False
    cmd("shell", "input", "tap", (l+r)//2, (t+b)//2)
    time.sleep(.6)
    return True


def find(title, scroll=False):
    w, h = map(int, re.findall(r"(\d+)x(\d+)", cmd("shell", "wm", "size"))[-1])
    for attempt in range(7 if scroll else 3):
        items = nodes()
        if title in labels(items):
            return items
        if scroll and attempt:
            cmd("shell", "input", "swipe", w//2, round(h*.79), w//2, round(h*.42), 380)
            time.sleep(.35)
    return []


def sources():
    if not tap(find("Lumo settings"), "Lumo settings") or not tap(find("Sources"), "Sources"):
        print("Sources entry not verified.", flush=True)
        return
    items = find(args.source)
    if not items:
        print(f"{args.source}: existing source not visible.", flush=True)
        return
    if "Public page only" not in labels(items):
        if tap(items, args.source):
            tap(find("Sync now"), "Sync now")
        for _ in range(7):
            time.sleep(1.2)
            items = nodes()
            if "Public page only" in labels(items):
                break
    if {"Public page only", "Log in"}.issubset(labels(items)):
        print(f"PASS: {args.source} shows public-only status and a manual Log in button.", flush=True)
    else:
        print(f"{args.source}: public-only login prompt not verified on this read.", flush=True)


def mind():
    if "ConnectorsActivity" in focus():
        cmd("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(.7)
    if "Lumo's mind" not in labels(nodes()):
        tap(find("Lumo settings"), "Lumo settings")
    if not tap(find("Lumo's mind"), "Lumo's mind"):
        print("Mind entry not verified.", flush=True)
        return
    target = "Important messages on Home"
    if not tap(find(target, scroll=True), target):
        print("Mind message skill not visible.", flush=True)
        return
    print("PASS: the Mind skill exposes its match rules." if find("Matches", scroll=True)
          else "Mind match rules not verified.", flush=True)
    if find("Classifier questions", scroll=True):
        print("PASS: the Mind skill exposes its classifier question.", flush=True)


try:
    sources()
    mind()
finally:
    cmd("shell", "rm", "-f", tmp)
