#!/usr/bin/env bash
# PLAT-2: the reviewed list of preinstalled apps Lumo replaces or that serve nothing on this phone.
# Dry run by default (lists what is installed and still enabled); --apply disables each with
# `pm disable-user` (reversible, survives updates) and logs it to docs/debloat/DEBLOAT.md with its revert line.
# SamsungCameraTest/DebloatListTest keep camera dependencies and what Lumo or the shell needs off this list.
set -euo pipefail
cd "$(dirname "$0")/.."

CANDIDATES=(
  "com.facebook.katana|Facebook app (preinstalled)"
  "com.facebook.system|Facebook App Installer"
  "com.facebook.appmanager|Facebook App Manager"
  "com.facebook.services|Facebook Services"
  "com.samsung.android.app.spage|Bixby Home panel (Lumo is Home)"
  "com.samsung.android.app.routines|Bixby Routines (Lumo automations)"
  "com.samsung.android.app.cocktailbarservice|Edge panels (its right-edge swipe competes with Lumo's pager)"
  "com.samsung.android.app.appsedge|Apps edge panel"
  "com.samsung.android.app.taskedge|Tasks edge panel"
  "com.samsung.android.service.peoplestripe|People edge panel"
  "com.samsung.android.app.galaxyfinder|Samsung Finder (Lumo Search)"
  "com.samsung.android.game.gamehome|Game Launcher"
  "com.samsung.android.game.gametools|Game Tools"
  "com.samsung.android.app.tips|Tips"
  "com.samsung.android.voc|Samsung Members"
  "com.samsung.android.mateagent|Galaxy Friends"
  "com.samsung.android.kidsinstaller|Kids Home installer"
  "com.samsung.android.app.watchmanagerstub|Galaxy Wearable stub"
  "com.google.android.apps.tachyon|Duo"
  "com.google.android.videos|Play Movies"
  "com.google.android.music|Play Music (discontinued)"
  "com.microsoft.skydrive|OneDrive"
  "com.linkedin.android|LinkedIn"
)

apply=0
[ "${1:-}" = "--apply" ] && apply=1
enabled=$(adb shell pm list packages -e | tr -d '\r' | sed 's/^package://')
for entry in "${CANDIDATES[@]}"; do
  pkg=${entry%%|*}; why=${entry#*|}
  grep -qx "$pkg" <<<"$enabled" || continue
  if [ "$apply" = 1 ]; then
    out=$(adb shell pm disable-user --user 0 "$pkg" | tr -d '\r')
    echo "- $(date +%F) disabled $pkg ($out) — $why · revert: adb shell pm enable --user 0 $pkg" >> docs/debloat/DEBLOAT.md
    echo "disabled $pkg — $why"
  else
    echo "would disable $pkg — $why"
  fi
done
[ "$apply" = 1 ] || echo "(dry run; re-run with --apply to disable and log)"
