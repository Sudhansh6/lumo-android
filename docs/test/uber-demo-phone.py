#!/usr/bin/env python3
"""One synthetic Agent turn and a local pickup reply. Never taps inside Uber."""
import argparse
import re
import secrets
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

PROMPT = "Preview an Uber ride to Golden Gate Park in San Francisco. Do not book or request a ride."
PICKUP = "San Francisco Ferry Building"
PARK = "golden gate park"
LUMO = "com.sudhansh6.lumo"
UBER = "com.ubercab"

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--adb", default="adb")
    args = p.parse_args()
    f = "/data/local/tmp/lumo-uber-test-" + secrets.token_hex(4) + ".xml"
    def c(*argv):
        return subprocess.check_output([args.adb,*argv], timeout=24).decode("utf-8",errors="replace")
    def fg():
        s = c("shell","dumpsys","window")
        m = re.search(r"mCurrentFocus=Window\{[^\n]*? (?:u\d+ )?([a-zA-Z0-9.]+)\/",s)
        return m.group(1) if m else None
    def nodes(needed):
        if fg() != needed:
            return []
        try:
            c("shell","uiautomator","dump",f)
            return [n for n in ET.fromstring(c("exec-out","cat",f)).iter("node") if n.get("package")==needed]
        except ET.ParseError:
            return []
    def label(n):
        return (n.get("text") or n.get("content-desc") or "").strip()
    def bounds(n):
        return tuple(map(int,re.findall(r"\d+",n.get("bounds",""))))
    def tap(n):
        assert fg() == LUMO, "Lumo not foreground; no tap sent."
        a,b,x,y = bounds(n)
        assert a < x and b < y
        c("shell","input","tap",str((a+x)//2),str((b+y)//2))
    def wait(pred, tries=6):
        for _ in range(tries):
            time.sleep(1.5)
            r = nodes(LUMO)
            v = pred(r)
            if v:
                return v
        return None
    def has_pickup(ns):
        return any(PARK in label(n).casefold() and "starting from" in label(n).casefold() for n in ns)
    def button(ns):
        named = [n for n in ns if re.match(r"(?i)^(?:Review|Open)(?: in)? Uber(?:\b|\s)",label(n))]
        if len(named) == 1:
            return named[0]
        # A generic Book pill launches only from the Lumo card. Match its row to the exact Uber label,
        # otherwise fail safely rather than accidentally choosing a different service.
        rows = [bounds(n) for n in ns if label(n).casefold()=="uber"]
        available = [n for n in ns if re.match(r"(?i)^Book(?:\s|$)",label(n)) and
                     any(abs((bounds(n)[1]+bounds(n)[3])-(b+y)) < 140 for a,b,x,y in rows)]
        return available[0] if len(available) == 1 else None
    try:
        assert fg()==LUMO, "Lumo not foreground; no Agent prompt sent."
        c("shell","input","keyevent","KEYCODE_HOME")
        time.sleep(.6)
        c("shell","am start -n "+LUMO+"/.MainActivity --es genui_search "+shlex.quote(PROMPT))
        time.sleep(.7)
        start=nodes(LUMO)
        ask=next((n for n in start if label(n).startswith("Ask Agent about") and PARK in label(n).casefold()), None)
        if ask is None and any(label(n)==PROMPT for n in start):
            ask=next((n for n in start if n.get("content-desc")=="Ask Agent"),None)
        assert ask is not None,"Could not identify the exact synthetic input: no Agent call made."
        tap(ask)
        print("One synthetic Agent prompt submitted.",flush=True)
        phase=wait(lambda ns: "pickup" if has_pickup(ns) else "cue" if button(ns) is not None else None)
        assert phase is not None,"No exact ride review or pickup prompt found."
        if phase=="pickup":
            print("Lumo asked for a pickup; supplying only a public pickup.",flush=True)
            edit=next(n for n in nodes(LUMO) if n.get("class")=="android.widget.EditText")
            tap(edit)
            c("shell","input","text",PICKUP.replace(" ","%s"))
            row=nodes(LUMO)
            assert any(label(n)==PICKUP for n in row), "The draft pickup changed; not sending."
            send=next(n for n in row if n.get("content-desc")=="Send")
            tap(send)
        act=wait(button,tries=10)
        assert act is not None, "No unambiguous Uber review button appeared."
        assert any(PARK in label(n).casefold() for n in nodes(LUMO)), "Lumo did not show the test destination."
        print("Lumo presented a specific Uber handoff: "+label(act),flush=True)
        tap(act)
        for _ in range(9):
            time.sleep(1.7)
            if any(PARK in label(n).casefold() for n in nodes(UBER)):
                print("PASS: Uber foreground and Golden Gate Park visible. No provider control tapped.",flush=True)
                return 0
        print("Opened Uber:",fg()==UBER,"; exact destination not verified from UI.",flush=True)
        return 2
    finally:
        subprocess.run([args.adb,"shell","rm","-f",f],stdout=subprocess.DEVNULL,timeout=12)

if __name__=="__main__":
    raise SystemExit(main())
