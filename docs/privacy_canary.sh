#!/usr/bin/env bash
# Use only with an unlocked, isolated test phone and the local mock provider (no real credentials).
# Optional executable LUMO_CANARY_DRIVER receives: <seed|search|ask|cleanup> <unique base marker>.
# A driver must verify the same visible results as the interactive instructions before returning 0.
set -euo pipefail
umask 077
PKG=com.sudhansh6.lumo
ADB_BIN=${ADB_BIN:-adb}
GEMINI_LOG=${LUMO_CANARY_GEMINI_LOG:-}
DRIVER=${LUMO_CANARY_DRIVER:-}
MODE=${LUMO_CANARY_MODE:-logging}

fail() { printf 'privacy canary: %s\n' "$1" >&2; exit 1; }
adb_call() { timeout 30 "$ADB_BIN" "$@" </dev/null; }
case "$MODE" in logging|consent-off) ;; *) fail 'invalid canary mode' ;; esac
[ "${LUMO_CANARY_ISOLATED:-}" = 1 ] || fail 'not run: set LUMO_CANARY_ISOLATED=1 only on an isolated, mock-configured test phone'
[ -n "$GEMINI_LOG" ] && [ -f "$GEMINI_LOG" ] && [ -r "$GEMINI_LOG" ] || fail 'not run: local Gemini mock request log is missing or unreadable'
if [ -n "$DRIVER" ]; then
    [ -x "$DRIVER" ] || fail 'not run: fixture driver is not executable'
else
    [ -t 0 ] || fail 'not run: unattended install requires LUMO_CANARY_DRIVER'
fi

scratch=$(mktemp -d)
marker="LUMOCANARY$(uuidgen | tr -d '-')"
tag="lumo-privacy-canary-$(uuidgen | tr -d '-')"
posted=0
fixtures=0
cleanup() {
    rc=$?
    trap - EXIT
    if [ "$fixtures" = 1 ]; then
        if [ -n "$DRIVER" ]; then
            "$DRIVER" cleanup "$marker" >"$scratch/driver" 2>&1 || printf 'privacy canary: fixture cleanup incomplete\n' >&2
        else
            printf 'privacy canary: remove the synthetic journal/voice fixtures if present\n' >&2
        fi
    fi
    if [ "$posted" = 1 ]; then
        # On older devices that lack `cmd notification cancel`, the driver/operator dismisses it.
        adb_call shell cmd notification cancel "$tag" >/dev/null 2>&1 || :
    fi
    rm -rf -- "$scratch"
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 1' INT TERM

stage() {
    if [ -n "$DRIVER" ]; then
        "$DRIVER" "$1" "$marker" >"$scratch/driver" 2>&1 || fail "fixture driver did not complete $1"
        return
    fi
    printf '%s\n' "$2"
    printf 'Type yes only after verifying this step: '
    IFS= read -r confirmed && [ "$confirmed" = yes ] || fail 'exercise not confirmed'
}

# The local sink/access log must record attempted Gemini requests without recording their bodies.
request_count() { awk '/^POST \/.* request_bytes=[0-9]+$/ || /^GEMINI_ATTEMPT( |$)/ { n++ } END { print n+0 }' "$GEMINI_LOG"; }
if [ "$MODE" = consent-off ]; then
    stage consent-off 'Verify CloudConsent is OFF, network egress is isolated, and a synthetic control probe appears in the local attempt log. Do not turn consent ON.'
    before_all=$(request_count)
    [ "$before_all" -gt 0 ] || fail 'transport observer has no positive control'
fi

# `cmd notification post` echoes the notification; never relay that output to install logs.
adb_call shell cmd notification post -t Lumo-privacy-canary "$tag" "${marker}NOTIFICATION" >"$scratch/post" 2>&1 || fail 'could not post canary notification'
posted=1
# Positive check on supported Android notification shells; don't treat a successful exit alone as proof.
adb_call shell dumpsys notification >"$scratch/notifications" 2>&1 || fail 'could not verify shell notification'
grep -Fq -- "$tag" "$scratch/notifications" || fail 'canary notification did not appear'
adb_call shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -n "$PKG/.MainActivity" >"$scratch/home" 2>&1 || fail 'could not open Home'
fixtures=1
stage seed "Verify Lumo Home and the canary in its shade. Add one journal line containing ${marker}JOURNAL, and one saved voice-note transcript containing ${marker}VOICE. Confirm both are visible in the journal, then return to Home."

adb_call shell am start -n "$PKG/.MainActivity" --es genui_search "${marker}SEARCH" >"$scratch/search" 2>&1 || fail 'could not open Search'
stage search "Verify Search displays ${marker}SEARCH as its query."
if [ "$MODE" = consent-off ]; then
    stage ask 'Exercise Ask with CloudConsent still OFF; submit a synthetic text prompt and verify it stays local or is refused. Exercise voice and Home refresh without enabling cloud.'
else
    before=$(request_count)
    stage ask 'Return to Home and swipe to Ask. Exercise Ask against the isolated mock; confirm the mock handled a test request. Never use the real Gemini endpoint.'
    after=$(request_count)
    [ "$after" -gt "$before" ] || fail 'no new Gemini mock request was observed during Ask'
fi

# Capture every available logcat buffer, unfiltered, and all DropBox entries. Do not clear device logs.
adb_call logcat -b all -d '*:V' >"$scratch/logcat" 2>"$scratch/logcat-error" || fail 'full logcat capture failed'
[ -s "$scratch/logcat" ] && [ ! -s "$scratch/logcat-error" ] || fail 'full logcat evidence missing or incomplete'
adb_call shell dumpsys dropbox --print >"$scratch/dropbox" 2>"$scratch/dropbox-error" || fail 'DropBox capture failed'
[ ! -s "$scratch/dropbox-error" ] && grep -Eq 'Drop box contents:|DropBox is empty' "$scratch/dropbox" || fail 'DropBox evidence missing or incomplete'

status=0
scan() {
    if grep -aFq -- "$marker" "$2"; then
        printf 'privacy canary: token found in %s\n' "$1" >&2
        status=1
    else
        rc=$?
        [ "$rc" -eq 1 ] || fail "could not scan $1"
    fi
}
scan logcat "$scratch/logcat"
scan DropBox "$scratch/dropbox"
scan 'Gemini request log' "$GEMINI_LOG"
if [ "$MODE" = consent-off ] && [ "$(request_count)" -ne "$before_all" ]; then
    printf 'privacy canary: Gemini traffic count changed while CloudConsent was OFF\n' >&2
    status=1
fi
stage cleanup 'Dismiss the test notification and remove only the two synthetic journal/voice fixtures.'
fixtures=0
[ "$status" -eq 0 ] || fail 'FAILED (matching content withheld)'
printf 'privacy canary: PASS (zero matches across logcat, DropBox, and Gemini request log)\n'
