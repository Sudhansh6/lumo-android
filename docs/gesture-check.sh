#!/bin/bash
# Gesture regression check, run by after-install.sh after every batch install. A failure fails the batch
# (rollback), so basic navigation can't silently break again.
# Privacy (docs/RULES.md "Real data"): it only greps the UI dump for Lumo's own fixed markers and prints
# pass/fail; it never prints, stores or forwards on-screen text.
set -u
A="timeout 15 adb"
fail=0
NC="INBOX"; ASK="ASK"   # LumoLog SURFACE_SHOWN state=<Surface> (fixed enum names; no content)

# The surface Lumo last reported showing (uiautomator can't dump live Compose screens).
surface() { $A logcat -d -s LumoLog:I </dev/null 2>/dev/null | grep -oE "SURFACE_SHOWN state=[A-Z_]+" | tail -1 | sed 's/.*state=//'; }
# Surfaces settle 0.4-2 s after a gesture (Home from the shade is the slowest), so poll up to 4 s instead of a fixed sleep.
has() { local i; for i in 1 2 3 4 5 6 7 8; do [ "$(surface)" = "$1" ] && return 0; sleep 0.5; done; return 1; }
# `dumpsys window windows` has no mCurrentFocus line on the S9 (Android 10), so focus() was always empty and
# every not_samsung check passed blind; `dumpsys window` carries it.
focus() { $A shell "dumpsys window 2>/dev/null | grep -m1 mCurrentFocus" </dev/null 2>/dev/null | tr -d '\r'; }
home() { $A shell input keyevent KEYCODE_HOME </dev/null; sleep 1.4; }
swipe() { $A shell input swipe "$@" </dev/null; sleep 1.5; }
check() { # check <name> <condition...>
  local name=$1; shift
  if "$@"; then echo "gesture: $name ok"; else echo "gesture: $name FAILED (focus: $(focus | grep -oE '[a-zA-Z.]+/[A-Za-z.]+|StatusBar|NotificationShade' | head -1))" >&2; fail=1; fi
}
not_samsung() { ! focus | grep -qE "RecentsActivity|com.sec.android.app.launcher|StatusBar|NotificationShade"; }
nc_open() { not_samsung && has "$NC"; }
ask_open() { not_samsung && has "$ASK"; }
home_clean() { not_samsung && has HOME; }

$A shell input keyevent KEYCODE_WAKEUP </dev/null; sleep 1
# Samsung's launcher surfaces ("app drawer": One UI Home, its Finder, quickstep RecentsActivity) come to the
# front only when an activity of theirs resumes; the events log names it (package/class, no content).
since=$($A shell date +%m-%d\ %H:%M:%S.000 </dev/null | tr -d '\r')
samsung_launcher_stayed_back() {
  ! $A logcat -d -b events -v brief -T "$since" </dev/null 2>/dev/null | grep -E "am_(set_resumed_activity|on_resume_called|resume_activity)" | grep -qE "com.sec.android.app.launcher|com.android.quickstep"
}
home; check "home key lands on Lumo Home" home_clean
home; check "home key twice stays on Lumo Home (no Recents/app drawer)" home_clean
home; swipe 40 2 40 1300 300;    check "top-left edge swipe on Home opens Lumo notifications" nc_open
home; swipe 150 140 150 1300 300; check "top-left swipe below status bar opens Lumo notifications" nc_open
home; swipe 1000 2 1000 1300 300; check "top-right swipe on Home is not Samsung's panel" not_samsung
# Start outside the system Back-gesture inset (the pager ignores drags that begin inside it).
home; swipe 250 1100 950 1100 250; check "swipe right on Home opens Ask" ask_open
swipe 150 140 150 1300 300;       check "top-left swipe on Ask opens Lumo notifications" nc_open
home; check "home from notifications returns to Home" home_clean
# Samsung gestures are type 0 (Android-style: swipe up = Home, swipe up and hold = Recents, edge swipe = Back),
# and Recents' suggested apps are off. Corner and edge swipes on Home must leave Lumo's Home in front.
home; swipe 40 2200 500 1700 250;  check "bottom-left corner swipe on Home stays on Lumo Home" home_clean
home; swipe 2 1100 500 1100 250;   check "left-edge Back swipe on Home stays on Lumo Home" home_clean
home; swipe 540 2215 540 1500 200; check "swipe up from the bottom on Home stays on Lumo Home" home_clean
check "no Samsung launcher surface (Recents / One UI Home) came to the front during the run" samsung_launcher_stayed_back
home
exit "$fail"
