#!/bin/sh
# Device health after an install: memory, crashes/ANRs since the last run, frame jank. Appends to ~/personal/lumo_work/.queue/perf.log
PKG=com.sudhansh6.lumo; A="timeout 20 adb"; LOG="$HOME/personal/lumo_work/.queue/perf.log"; STAMP="$HOME/personal/lumo_work/.queue/.perf_since"
since=$(cat "$STAMP" 2>/dev/null || echo 0); now=$(($(date +%s)*1000)); echo $now > "$STAMP"
$A shell am start -n $PKG/.MainActivity </dev/null >/dev/null 2>&1; sleep 4
pss=$($A shell dumpsys meminfo $PKG </dev/null | awk '/TOTAL PSS:/{print int($3/1024); exit} /^ *TOTAL /{print int($2/1024); exit}')
eng=$($A shell dumpsys meminfo $PKG:engine </dev/null 2>/dev/null | awk '/TOTAL PSS:/{print int($3/1024); exit} /^ *TOTAL /{print int($2/1024); exit}')
crashes=$($A shell dumpsys dropbox --print </dev/null 2>/dev/null | awk -v s=$since '/^[0-9-]+ [0-9:]+ (data_app_crash|data_app_anr|data_app_native_crash)/{t=$1" "$2; f=1; next} f&&/Process: com.sudhansh6.lumo/{print t; f=0}' | wc -l | tr -d ' ')
# Idle Home should draw almost nothing (the status strip ticks every 2.4 s). A steady frame stream means
# something animates while nobody sees it, which burns the S9's CPU and makes every gesture jank.
$A shell dumpsys gfxinfo $PKG reset </dev/null >/dev/null 2>&1; sleep 5
idle=$($A shell dumpsys gfxinfo $PKG </dev/null | awk '/Total frames rendered/{print $4; exit}')
line="$(date '+%m-%d %H:%M') main=${pss:-?}MB engine=${eng:-none}MB idle_frames_5s=${idle:-?} crashes/anrs(all-time dropbox)=${crashes:-?}"
echo "$line" | tee -a "$LOG"
[ "${pss:-0}" -gt 180 ] && echo "PERF REGRESSION: main PSS ${pss}MB > 180MB" | tee -a "$LOG"
[ "${idle:-0}" -gt 30 ] && echo "PERF REGRESSION: idle Home drew ${idle} frames in 5 s (an off-screen animation is running)" | tee -a "$LOG"
exit 0
