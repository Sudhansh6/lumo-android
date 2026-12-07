#!/bin/sh
# Run after every `adb install` of Lumo. Idempotent.
# Grants adb-only permissions, starts the side-key watcher (logcat; needs READ_LOGS), and rebinds
# the screen-context accessibility service, which Android 10 leaves unbound after an update.
set -u
PKG=com.sudhansh6.lumo
SVC=$PKG/$PKG.ShellAccessibilityService
A="timeout 15 adb"

$A shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS </dev/null 2>/dev/null
$A shell pm grant $PKG android.permission.READ_LOGS </dev/null 2>/dev/null
$A shell appops set $PKG SYSTEM_ALERT_WINDOW allow </dev/null

others=$($A shell settings get secure enabled_accessibility_services </dev/null | tr -d '\r' | tr ':' '\n' | grep -v -x "$SVC" | grep -v -x null | paste -sd: -)
$A shell settings put secure enabled_accessibility_services "${others:-''}" </dev/null
sleep 1
$A shell settings put secure enabled_accessibility_services "${others:+$others:}$SVC" </dev/null
$A shell settings put secure accessibility_enabled 1 </dev/null
$A shell am start-foreground-service -n $PKG/.KeyWatcherService </dev/null >/dev/null 2>&1
sleep 2
ok=0
$A shell dumpsys activity services $PKG/.KeyWatcherService </dev/null | grep -q "ServiceRecord" && echo "side key: watching" || { echo "side key: watcher NOT running" >&2; ok=1; }
$A shell dumpsys accessibility </dev/null | grep -q "$PKG/.ShellAccessibilityService" && echo "screen context: bound" || { echo "screen context: NOT bound" >&2; ok=1; }
# Gesture regression (docs/gesture-check.sh) joins here once LumoLog SURFACE_SHOWN lands (F); uiautomator
# can't dump live Compose screens, so it reads Lumo's own surface log instead.
if grep -q SURFACE_SHOWN "$(dirname "$0")/../app/src/main/java/com/sudhansh6/lumo/LumoLog.kt" 2>/dev/null; then
  bash "$(dirname "$0")/gesture-check.sh" || ok=1
fi
# The canary posts a notification and needs an isolated mock-configured phone; this is the user's real phone
# (docs/RULES.md "Real data"), so it runs only when explicitly requested. Skipping it is reported, not hidden.
if [ "${LUMO_PRIVACY_CANARY:-0}" = 1 ]; then bash "$(dirname "$0")/privacy_canary.sh" || ok=1
else echo "privacy canary: skipped (real phone; set LUMO_PRIVACY_CANARY=1 on an isolated device)"; fi
exit "$ok"
