#!/usr/bin/env bash
# Debug-only UI smoke on the Galaxy S9. No power/lock key events are sent.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ADB_BIN="${ADB_BIN:-/opt/homebrew/bin/adb}"
SERIAL="${ANDROID_SERIAL:?Set ANDROID_SERIAL to your device serial (adb devices)}"
PACKAGE="com.sudhansh6.lumo"
LOCK="/tmp/lumo-gradle-device.lock"
TMP="$(mktemp -d)"
UI_PATH="/data/local/tmp/lumo-smoke-ui.xml"
SEEDED=0

while ! mkdir "$LOCK" 2>/dev/null; do sleep 5; done
adb() { timeout 20 "$ADB_BIN" -s "$SERIAL" "$@" </dev/null; }

cleanup() {
    rc=$?
    trap - EXIT
    set +e
    if [ "$SEEDED" -eq 1 ]; then
        for id in smoke-seed-keys smoke-seed-budget smoke-seed-bike smoke-seed-voice; do
            adb shell run-as "$PACKAGE" rm -f "files/pages/$id.json"
        done
        adb shell run-as "$PACKAGE" rm -f files/notes/voice/smoke-seed-voice.wav files/notes/voice/smoke-seed-voice.txt
        adb shell run-as "$PACKAGE" sed -i '/smoke-seed-/d' files/notes/index.jsonl

        # Remove only new empty drafts created by opening Notes; preserve every pre-existing page.
        adb shell run-as "$PACKAGE" grep -rl '"text":""' files/pages > "$TMP/empty-pages" 2>/dev/null
        while IFS= read -r page; do
            [ -n "$page" ] || continue
            id="$(basename "$page" .json)"
            if [[ "$id" != smoke-seed-* ]] && ! grep -Fxq "$id.json" "$TMP/baseline-pages"; then
                adb shell run-as "$PACKAGE" rm -f "files/pages/$id.json"
                adb shell run-as "$PACKAGE" sed -i "/$id/d" files/notes/index.jsonl
            fi
        done < "$TMP/empty-pages"

        # Reconcile FTS rows/vectors after deleting the seed pages.
        adb shell am start -n "$PACKAGE/.MainActivity" --ez debug_show_when_locked true --es genui_search __lumo_index_cleanup__ >/dev/null
        sleep 2
        adb shell run-as "$PACKAGE" rm -f files/context/use-benchmark.json
    fi
    adb shell rm -f "$UI_PATH" /data/local/tmp/lumo-smoke-*.json /data/local/tmp/lumo-smoke-voice.wav /data/local/tmp/lumo-smoke-voice.txt
    rm -rf "$TMP"
    rmdir "$LOCK" 2>/dev/null
    exit "$rc"
}
trap cleanup EXIT

crash_snapshot() { adb logcat -b crash -d -v threadtime > "$1"; }
check_no_new_crash() {
    label="$1"
    crash_snapshot "$TMP/crash-current"
    grep -Fvx -f "$TMP/crash-baseline" "$TMP/crash-current" > "$TMP/crash-new" || true
    if [ -s "$TMP/crash-new" ]; then
        echo "FAIL: new logcat -b crash lines after $label" >&2
        cat "$TMP/crash-new" >&2
        return 1
    fi
    echo "PASS: $label (no new logcat -b crash entries)"
}

dump_ui() {
    adb shell uiautomator dump "$UI_PATH" >/dev/null
    adb shell cat "$UI_PATH" | tr -d '\r' > "$TMP/ui.xml"
}
assert_text() {
    label="$1"
    dump_ui
    if ! grep -Fq "text=\"$label\"" "$TMP/ui.xml"; then
        echo "FAIL: expected screen text '$label'" >&2
        return 1
    fi
}
tap_text() {
    label="$1"
    dump_ui
    node="$(sed 's/></>\n</g' "$TMP/ui.xml" | grep -F "text=\"$label\"" | head -n 1 || true)"
    bounds="$(printf '%s\n' "$node" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')"
    if [ -z "$bounds" ]; then echo "FAIL: '$label' not visible/clickable" >&2; return 1; fi
    read -r x1 y1 x2 y2 <<< "$bounds"
    adb shell input tap "$(( (x1 + x2) / 2 ))" "$(( (y1 + y2) / 2 ))"
    sleep 2
}
start_home() {
    # Reset only the app task so every route starts from a known Home state. Never force-stop: Lumo is
    # HOME, and while its process is gone Android resumes the next task in the stack (Samsung's quickstep
    # RecentsActivity or One UI Home, which the user saw as an "app drawer"). NEW_TASK|CLEAR_TASK
    # (0x10008000) recreates the activity in place with no gap.
    adb shell am start -W -f 0x10008000 -n "$PACKAGE/.MainActivity" --ez debug_show_when_locked true >/dev/null
    sleep 2
}
return_home() { start_home; }

# Preserve baseline IDs so cleanup can remove only smoke-created empty drafts.
adb install -r "$ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb shell run-as "$PACKAGE" ls files/pages > "$TMP/baseline-pages" 2>/dev/null || :
if grep -q '^smoke-seed-' "$TMP/baseline-pages"; then
    echo "Refusing to overwrite existing smoke-seed-* pages." >&2
    exit 1
fi
crash_snapshot "$TMP/crash-baseline"

# Seed small synthetic notes and a valid silent WAV. All text is fictional/test-only.
python3 - "$TMP" <<'PY'
import json, os, struct, sys, time, wave
root = sys.argv[1]
now = int(time.time() * 1000)
blocks = [
    ("smoke-seed-keys", "TEXT", "# Field notes\nI put my house keys in the blue ceramic bowl beside the front door.", now - 120_000, None),
    ("smoke-seed-budget", "TEXT", "- Review the monthly budget after the utility bill arrives.", now - 90_000, None),
    ("smoke-seed-bike", "TEXT", "The bicycle's rear brake feels loose and needs repair.", now - 60_000, None),
    ("smoke-seed-voice", "VOICE", "A voice memo: Remember to call the garden club about Saturday's seedlings.", now - 30_000, "notes/voice/smoke-seed-voice.wav"),
]
for ident, kind, text, created, media in blocks:
    with open(os.path.join(root, ident + ".json"), "w", encoding="utf-8") as f:
        json.dump({"id": ident, "kind": kind, "text": text, "createdAt": created, "updatedAt": created, "mediaPath": media}, f, separators=(",", ":"))
with open(os.path.join(root, "smoke-seed-voice.txt"), "w", encoding="utf-8") as f:
    f.write("A voice memo: Remember to call the garden club about Saturday's seedlings.")
with wave.open(os.path.join(root, "lumo-smoke-voice.wav"), "wb") as wav:
    wav.setnchannels(1); wav.setsampwidth(2); wav.setframerate(16000)
    wav.writeframes(b"\0\0" * 8000)
PY
SEEDED=1
for file in "$TMP"/smoke-seed-*.json "$TMP/smoke-seed-voice.txt" "$TMP/lumo-smoke-voice.wav"; do
    adb push "$file" "/data/local/tmp/lumo-smoke-$(basename "$file")" >/dev/null
done
adb shell run-as "$PACKAGE" mkdir -p files/pages files/notes/voice
for id in smoke-seed-keys smoke-seed-budget smoke-seed-bike smoke-seed-voice; do
    adb shell run-as "$PACKAGE" cp "/data/local/tmp/lumo-smoke-$id.json" "files/pages/$id.json"
done
adb shell run-as "$PACKAGE" cp /data/local/tmp/lumo-smoke-smoke-seed-voice.txt files/notes/voice/smoke-seed-voice.txt
adb shell run-as "$PACKAGE" cp /data/local/tmp/lumo-smoke-lumo-smoke-voice.wav files/notes/voice/smoke-seed-voice.wav

# Home
start_home
assert_text "Hold to talk"
check_no_new_crash "Home"

# Notes, via the shell dock; snapshot is synthetic seed content only.
tap_text "↑ Notes"
assert_text "YOUR NOTES"
check_no_new_crash "Notes"
adb exec-out screencap -p > "$ROOT/docs/notes-seeded.png"
return_home

# Search, routed by MainActivity's debug genui_search extra.
adb shell am start -n "$PACKAGE/.MainActivity" --ez debug_show_when_locked true --es genui_search "smoke-search-no-match" >/dev/null
sleep 2
assert_text "Find anything"
check_no_new_crash "Search"
return_home

# Agents via the shell dock.
tap_text "← Agents"
assert_text "AGENT STUDIO"
check_no_new_crash "Agents"
return_home

# Apps via the Home screen shortcut.
tap_text "Apps"
assert_text "Search apps"
check_no_new_crash "Apps"
return_home

# Settings via MainActivity's settings extra (EXTRA_SETTINGS, the route Search's "Lumo settings" result uses).
adb shell am start -n "$PACKAGE/.MainActivity" --ez debug_show_when_locked true --ez com.sudhansh6.lumo.extra.SETTINGS true >/dev/null
sleep 2
assert_text "Enable embeddings"
check_no_new_crash "Settings"
return_home

# Controls via the top-right shell strip button. No settings are changed.
adb shell input tap 856 92
sleep 2
assert_text "Your controls"
check_no_new_crash "Controls"
return_home

# Local-only USE benchmark plus paraphrase semantic lookup over the three synthetic notes.
adb shell am start -n "$PACKAGE/.MainActivity" --ez debug_show_when_locked true --es genui_search __lumo_use_benchmark__ >/dev/null
sleep 15
check_no_new_crash "USE benchmark"
adb shell run-as "$PACKAGE" cat files/context/use-benchmark.json > "$TMP/use-benchmark.json"
cat "$TMP/use-benchmark.json"

# Live surface only; do not start recording or invoke network actions.
adb shell am start -n "$PACKAGE/.LiveActivity" >/dev/null
sleep 3
assert_text "Talk"
check_no_new_crash "Live"

# Preserve the metrics outside the app until the caller reads them; trap removes seed data and temp files.
cp "$TMP/use-benchmark.json" "$ROOT/docs/use-benchmark.json"
echo "PASS: screen smoke complete; Notes screenshot: docs/notes-seeded.png"
