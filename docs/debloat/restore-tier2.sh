#!/bin/sh
# Restore every tier-1 package removed for user 0
while read p; do adb shell cmd package install-existing "$p" < /dev/null; done < "$(dirname "$0")/debloat-tier2.txt
