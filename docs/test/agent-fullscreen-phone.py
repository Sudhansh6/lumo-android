#!/usr/bin/env python3
"""Verify a single synthetic Search-to-Agent send on the Galaxy S9."""
import argparse
import re
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

QUERY = "What is two plus two? Answer with one number."
PKG = "com.sudhansh6.lumo"

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--adb", default="adb")
    p.add_argument("screenshot", type=Path)
    args=p.parse_args()
    remote="/data/local/tmp/lumo-fullscreen-"+secrets.token_hex(4)+".xml"
    def cmd(*a): return subprocess.check_output([args.adb,*a],timeout=22)
    def shell(*a): return cmd("shell",*a).decode("utf-8",errors="replace")
    def foreground():
        return any("mCurrentFocus=Window" in line and PKG + "/" in line for line in shell("dumpsys","window").splitlines())
    def nodes():
        assert foreground(),"Lumo isn’t in the foreground; stopped."
        shell("uiautomator","dump",remote)
        return [n for n in ET.fromstring(cmd("exec-out","cat",remote)).iter("node") if n.get("package")==PKG]
    def label(n): return (n.get("text") or n.get("content-desc") or "").strip()
    def bounds(n): return tuple(map(int,re.findall(r"\d+",n.get("bounds",""))))
    def tap(n):
        assert foreground(),"Stopped without tapping another app."
        a,b,x,y=bounds(n)
        assert a < x and b < y
        shell("input","tap",str((a+x)//2),str((b+y)//2))
    def keyboard(): return "mInputShown=true" in shell("dumpsys","input_method")
    try:
        assert foreground()
        shell("input","keyevent","KEYCODE_HOME"); time.sleep(.6)
        search=next(n for n in nodes() if label(n)=="Search or ask")
        tap(search)
        time.sleep(.9)
        assert keyboard(),"Keyboard didn’t show in Search"
        # adb input text decodes escaped spaces. Pass the synthetic query as a single shell argument.
        shell("input text '"+QUERY.replace(" ","%s")+"'")
        ns=nodes()
        assert any(label(n)==QUERY for n in ns),"Search text is not the intended synthetic query"
        send=next((n for n in ns if n.get("content-desc")=="Ask Agent"),None)
        if send is None:
            send=next(n for n in ns if label(n).startswith("Ask Agent about") and QUERY in label(n))
        tap(send)
        print("Submitted one synthetic query from the Search drawer.",flush=True)
        reply=False
        for _ in range(5):
            time.sleep(1.5)
            ns=nodes()
            agent=next((n for n in ns if label(n)=="Agent"),None)
            reply=any(label(n) in {"4","4."} for n in ns)
            if agent is not None and reply:
                break
        assert agent is not None and bounds(agent)[1] < 220,"Agent did not appear near the top of the screen"
        assert not keyboard(),"Keyboard remained open after send"
        assert not any(label(n) in {"Controls","Notifications","Lumo settings"} for n in ns),"Launcher chrome still visible in Agent"
        print("Full-screen Agent header, no launcher chrome, keyboard dismissed; numeric reply visible:",reply,flush=True)
        data=cmd("exec-out","screencap","-p")
        if foreground() and data.startswith(b"\x89PNG\r\n\x1a\n"):
            args.screenshot.write_bytes(data)
        shell("input","keyevent","KEYCODE_BACK"); time.sleep(.6)
        ns=nodes()
        assert not any(label(n)=="Agent" for n in ns),"Back did not dismiss Agent"
        print("Back dismissed Agent.",flush=True)
        return 0 if reply else 2
    finally:
        subprocess.run([args.adb,"shell","rm","-f",remote],stdout=subprocess.DEVNULL,timeout=12)

if __name__=="__main__":
    raise SystemExit(main())
