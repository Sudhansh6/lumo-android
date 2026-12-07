#!/usr/bin/env bash
# Runs only the standalone synthetic benchmark on a connected S9; never installs an APK or opens apps.
set -euo pipefail
if [[ $# -ne 7 && $# -ne 8 ]]; then
  printf 'Usage: %s /abs/runner /abs/verified.gguf /abs/notifications.tsv /abs/report.tsv threads count budget_ms [prewarm]\n' "$0" >&2
  exit 2
fi
runner=$1; model=$2; fixtures=$3; report=$4; threads=$5; count=$6; budget=$7; warm=${8:-}
[[ $threads =~ ^[1-8]$ && $count =~ ^[1-9][0-9]{0,2}$ && $budget =~ ^[1-9][0-9]{0,4}$ && ( -z $warm || $warm == prewarm ) ]]
adb=${ADB:-adb}
[[ $("$adb" shell getprop ro.product.model | tr -d '\r') == SM-G960U ]]
[[ $("$adb" shell getprop ro.product.cpu.abi | tr -d '\r') == arm64-v8a ]]
thermal() { "$adb" shell dumpsys thermalservice | awk '/Thermal Status:/ { print $NF; exit }'; }
status=$(thermal)
[[ $status =~ ^[01]$ ]] || { printf 'Thermal hold (status %s)\n' "$status" >&2; exit 3; }
remote=$($adb shell 'mktemp -d /data/local/tmp/lumo-llm-test.XXXXXX' | tr -d '\r')
[[ $remote =~ ^/data/local/tmp/lumo-llm-test\.[A-Za-z0-9]+$ ]]
cleanup() { "$adb" shell "rm -f '$remote/runner' '$remote/model.gguf' '$remote/cases.tsv'; rmdir '$remote'"; }
trap cleanup EXIT
"$adb" push "$runner" "$remote/runner"
"$adb" push "$model" "$remote/model.gguf"
"$adb" push "$fixtures" "$remote/cases.tsv"
"$adb" shell "chmod 700 '$remote/runner'"
status=$(thermal)
[[ $status =~ ^[01]$ ]] || { printf 'Thermal hold after staging (status %s)\n' "$status" >&2; exit 3; }
"$adb" shell "'$remote/runner' '$remote/model.gguf' '$remote/cases.tsv' '$threads' '$count' '$budget' $warm" > "$report"
status=$(thermal)
printf 'Thermal status after run: %s (metadata only)\n' "$status"
[[ $status =~ ^[01]$ ]]
