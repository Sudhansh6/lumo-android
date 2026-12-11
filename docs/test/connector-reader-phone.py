#!/usr/bin/env python3
"""Retest only existing WhatsApp/Amazon connections. Never sign in or log record contents."""
import argparse
import re
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--adb", default="adb")
args = p.parse_args()
adb, pkg = args.adb, "com.sudhansh6.lumo"
tmp = "/data/local/tmp/lumo-reader-qa-" + secrets.token_hex(6) + ".xml"
labels = {"Reader crashed", "Waiting for login", "Waiting for internet", "Syncing…", "Linked", "Following", "Error", "Added"}


def cmd(*parts):
    return subprocess.check_output([adb, *parts], timeout=20).decode()


def foreground():
    return next((line for line in cmd("shell", "dumpsys", "window").splitlines()
                 if "mCurrentFocus=Window" in line), "")


def nodes(expected):
    if expected not in foreground():
        raise RuntimeError("Unexpected foreground screen. Stopped without taking any action.")
    cmd("shell", "uiautomator", "dump", tmp)
    return ET.fromstring(cmd("exec-out", "cat", tmp))


def strings(node):
    return {node.get("content-desc", ""), node.get("text", "")}


def find(tree, name):
    return [n for n in tree.iter("node") if n.get("package") == pkg and name in strings(n)]


def tap(node, expected):
    if node is None or expected not in foreground():
        return False
    l, t, r, b = map(int, re.findall(r"\d+", node.get("bounds", "")))
    if l >= r or t >= b:
        return False
    cmd("shell", "input", "tap", str((l+r)//2), str((t+b)//2))
    return True


def source(tree, name):
    aliases = {"Amazon": ("Amazon", "amazon.com", "www.amazon.com"), "WhatsApp": ("WhatsApp", "WhatsApp Web")}
    item = next((n for alias in aliases[name] for n in find(tree, alias)), None)
    if item is None:
        return None, None
    parents = {child: parent for parent in tree.iter() for child in parent}
    scope = item
    for _ in range(4):
        found = set().union(*(strings(n) for n in scope.iter("node"))) & labels
        # Find the first ancestor with this one row's status, never read details or neighboring rows.
        if len(found) == 1:
            return item, next(iter(found))
        scope = parents.get(scope)
        if scope is None:
            break
    return item, None


def crash_since(start):
    log = cmd("logcat", "-b", "crash", "-d", "-T", start)
    return any("Process: " + pkg + ":connector_web" in line for line in log.splitlines())


def main():
    main_activity = pkg + ".MainActivity"
    source_activity = pkg + ".ConnectorsActivity"
    if source_activity not in foreground():
        home = nodes(main_activity)
        if not tap(next(iter(find(home, "Lumo settings")), None), main_activity):
            raise RuntimeError("Start with Lumo Home visible.")
        time.sleep(.65)
        settings = nodes(main_activity)
        if not tap(next(iter(find(settings, "Sources")), None), main_activity):
            raise RuntimeError("The Sources row was not visible.")
        time.sleep(.8)

    results = {}
    for name in ("WhatsApp", "Amazon"):
        tree = nodes(source_activity)
        item, current = source(tree, name)
        if item is None:
            results[name] = "Existing connection not visible; no new source added"
            continue
        if current in ("Waiting for login", "Waiting for internet"):
            results[name] = current + "; no sign-in attempted"
            continue
        if not tap(item, source_activity):
            results[name] = "Could not open the existing source"
            continue
        time.sleep(.35)
        tree = nodes(source_activity)
        actions = find(tree, "Sync now")
        if len(actions) != 1:
            results[name] = "No unambiguous Sync now action; no input sent"
            continue
        start = cmd("shell", "date '+%m-%d %H:%M:%S.000'").strip()
        if not tap(actions[0], source_activity):
            results[name] = "Could not start the existing source"
            continue
        seen = False
        fresh_read = None
        old_steps = {v for n in tree.iter("node") for v in strings(n) if v.startswith("↳ ")}
        for _ in range(24 if name == "WhatsApp" else 12):
            time.sleep(2)
            if crash_since(start):
                results[name] = "The shared reader process crashed again"
                break
            tree = nodes(source_activity)
            _, now = source(tree, name)
            seen |= now == "Syncing…"
            current_steps = {v for n in tree.iter("node") for v in strings(n) if v.startswith("↳ ")}
            for line in current_steps if seen else current_steps - old_steps:
                identified = re.fullmatch(r"↳ Read ([0-9]+ rows?) · saving…?", line)
                if identified:
                    fresh_read = "fresh parser counted " + identified.group(1)
                elif re.fullmatch(r"↳ Read the page · saving…?", line):
                    fresh_read = "read a generic page, not structured order rows"
            if now in ("Linked", "Following", "Waiting for login", "Waiting for internet", "Error") and (seen or now != current):
                info = f" ({fresh_read})" if fresh_read else ""
                results[name] = now + info + "; no reader process crash"
                break
        else:
            results[name] = "No reader process crash during observation; sync outcome not verified"
        print(f"{name}: {results[name]}", flush=True)
        row, _ = source(nodes(source_activity), name)
        if row is not None:
            tap(row, source_activity)  # Collapse the source details before locating the next row.
            time.sleep(.35)
    for name, state in results.items():
        if "; no reader process crash" not in state:
            print(f"Source status for {name}: {state}", flush=True)


try:
    main()
finally:
    cmd("shell", "rm", "-f", tmp)
