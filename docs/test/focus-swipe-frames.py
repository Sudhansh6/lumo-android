#!/usr/bin/env python3
"""S9 Focus timing smoke test. Keep frames in memory and print only geometry."""
import argparse
import subprocess
import sys
import threading
import time

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("--adb", default="adb")
p.add_argument("--ffmpeg", default="ffmpeg")
args = p.parse_args()

def phone(*command):
    return subprocess.check_output([args.adb, *command], timeout=20)

def read_pixels():
    size = phone("shell", "wm", "size").decode().splitlines()[-1]
    if not size.endswith("1080x2220"):
        raise SystemExit("This fixture expects the S9's 1080×2220 test viewport.")
    current = phone("shell", "dumpsys", "window").decode()
    if not any("mCurrentFocus=Window" in l and "com.sudhansh6.lumo/" in l for l in current.splitlines()):
        raise SystemExit("Open Lumo Home before capturing.")
    source = subprocess.Popen(
        [args.adb, "exec-out", "screenrecord", "--output-format=h264", "--size", "360x740",
         "--bit-rate", "3500000", "--time-limit", "7", "-"], stdout=subprocess.PIPE)
    assert source.stdout is not None
    def gesture():
        phone("shell", "input", "swipe", "850", "620", "190", "620", "1250")
    timer = threading.Timer(2.2, gesture)
    timer.start()
    try:
        return subprocess.check_output(
            [args.ffmpeg, "-hide_banner", "-loglevel", "error", "-f", "h264", "-i", "-",
             "-vf", "crop=360:270:0:168,scale=180:135,format=gray", "-pix_fmt", "gray", "-f", "rawvideo", "-"],
            stdin=source.stdout, timeout=18)
    finally:
        timer.cancel()
        source.stdout.close()
        if source.poll() is None:
            source.terminate()
        source.wait(timeout=4)
        timer.join(timeout=4)

import sys
w,h=180,135
data=read_pixels()
frames=[data[i:i+w*h] for i in range(0,len(data)-w*h+1,w*h)]
print("Captured video frames:",len(frames))
if len(frames)<10: raise SystemExit(2)
ref=frames[0]
pts=[]
for y in range(3,h-3,2):
  for x in range(62,w-6,2):
    i=y*w+x
    g=int(ref[i+1])-int(ref[i-1])
    if abs(g)>17: pts.append((abs(g),i,x,g))
pts=sorted(pts,reverse=True)[:210]
if len(pts)<35: raise SystemExit("Not enough contrast in the launcher fixture")
track=[]
for f in frames:
  scores=[]
  for d in range(0,112):
    dif=0; n=0
    for a,i,x,v in pts:
      if x-d<2: continue
      dif+=abs(v-(int(f[i-d+1])-int(f[i-d-1]))); n+=1
    if n>=36: scores.append((dif/n+max(0,100-n)*.055,d))
  norm,dx=min(scores)
  track.append(dx*2 if norm<23 else None)
values=[]
for x in track:
  if not values or x!=values[-1]: values.append(x)
print("Tracked horizontal offset, CSS-equivalent px; None = outgoing page no longer matched:")
print(values[:120])
print("Peak confidently tracked offset:",max((x for x in track if x is not None),default=0))
