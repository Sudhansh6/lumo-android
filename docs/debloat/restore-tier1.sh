#!/bin/sh
# Restore every tier-1 package removed for user 0
while read p; do adb shell cmd package install-existing "$p" < /dev/null; done < "$(dirname "$0")/debloat-tier1.txt
adb shell pm enable com.samsung.android.bixby.agent
