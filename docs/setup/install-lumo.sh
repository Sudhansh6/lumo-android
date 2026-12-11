#!/usr/bin/env bash
# Replaces only the installed Lumo. No uninstall, data clear, duplicate package, or downgrade path.
set -euo pipefail
usage() { printf 'Usage: %s [--check] newer-release.apk\n' "$0" >&2; exit 2; }
check_only=false
if [[ "${1:-}" == "--check" ]]; then check_only=true; shift; fi
[[ $# == 1 && -f "$1" ]] || usage
apk="$1"
adb="${ADB:-adb}"
aapt="${AAPT:-aapt}"
signer="${APKSIGNER:-apksigner}"
package=com.sudhansh6.lumo
fail() { printf '%s\n' "$*" >&2; exit 1; }
dev() { "$adb" "$@"; }
tmp="$(mktemp -d)"
trap 'rm -f "$tmp/base.apk" "$tmp/install-output.txt"; rmdir "$tmp"' EXIT
badge() { "$aapt" dump badging "$1"; }
code() { sed -nE "s/^package: .*versionCode='([0-9]+)'.*/\1/p"; }
certificates() {
  local signed
  signed="$("$signer" verify --print-certs "$1")" || return 1
  printf '%s\n' "$signed" | awk '/Signer #[0-9]+ certificate SHA-256 digest:/ {print $NF}' | sort -u
}

[[ "$(dev get-state)" == device ]] || fail "Connect and authorize the intended phone first."
candidate="$(badge "$apk")"
grep -q "^package: name='$package'" <<< "$candidate" || fail "Build is not the normal Lumo package."
if grep -q '^application-debuggable' <<< "$candidate"; then fail "Use a release build, not a fixture-enabled debug build."; fi
candidate_code="$(code <<< "$candidate")"
[[ "$candidate_code" =~ ^[0-9]+$ ]] || fail "No candidate version code."
abi="$(dev shell getprop ro.product.cpu.abi | tr -d '\r')"
[[ -n "$abi" ]] || fail "Cannot determine the intended device ABI."
if grep -q '^native-code:' <<< "$candidate"; then
  grep '^native-code:' <<< "$candidate" | grep -Fq "'$abi'" || fail "APK does not support $abi."
fi

base="$(dev shell pm path "$package" | tr -d '\r' | sed -n 's/^package:\(.*\/base\.apk\)$/\1/p')"
[[ -n "$base" && "$base" != *$'\n'* ]] || fail "Could not identify the one installed Lumo base APK."
dev pull "$base" "$tmp/base.apk" >/dev/null
current_code="$(badge "$tmp/base.apk" | code)"
[[ "$current_code" =~ ^[0-9]+$ ]] || fail "Cannot verify the installed version."
[[ "$candidate_code" -gt "$current_code" ]] || fail "The candidate must be newer than the installed Lumo."
installed_signer="$(certificates "$tmp/base.apk")" || fail "Cannot verify installed APK signing."
new_signer="$(certificates "$apk")" || fail "Cannot verify candidate APK signing."
[[ -n "$installed_signer" && "$installed_signer" == "$new_signer" ]] ||
  fail "Different signing identities. The phone was not changed. Use the existing Lumo signing setup."
if "$check_only"; then
  printf 'Ready for in-place update: %s → %s\n' "$current_code" "$candidate_code"
  exit 0
fi

dev install -r "$apk" | tee "$tmp/install-output.txt"
grep -qx 'Success' "$tmp/install-output.txt" || { rm -f "$tmp/install-output.txt"; fail "The phone did not confirm the install."; }
rm -f "$tmp/install-output.txt"
actual="$(dev shell dumpsys package "$package" | sed -nE 's/^ *versionCode=([0-9]+).*/\1/p' | head -1 | tr -d '\r')"
[[ "$actual" == "$candidate_code" ]] || fail "The phone did not report the new installed version."
printf 'Installed Lumo in place: %s → %s\n' "$current_code" "$actual"
dev shell am start -W -n "$package/.MainActivity" --es route home
