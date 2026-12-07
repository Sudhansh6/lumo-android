#!/bin/bash
# Functional end-to-end check (REL-5) on the installed release build: it drives real Lumo paths, not a screen
# tour. Notifications: a posted "[Test]" notification reaches Lumo's feed and its notification center. Notes: a
# typed "[Test]" line is saved, then removed again. Ask: a typed "[Test]" prompt becomes a turn and gets a model
# reply. Voice: the voice-note sheet starts recording and Cancel discards it (nothing saved).
#
# docs/RULES.md "Real data": only invented "[Test]" data; "Show test data" is on for the run and switched off at
# the end, which dismisses the "[Test]" notifications and deletes the "[Test]" journal lines
# (TestDataReceiver -> NoteStore.removeTestLines). It asserts on LumoLog fixed names only (SURFACE_SHOWN,
# MILESTONE, GEMINI_REQUEST, ASK_FAILED, VOICE_*) and never prints, stores or screenshots on-screen text.
# Nothing is typed unless Lumo first reports the expected surface, so a missed tap can't type into another app.
#
# Not part of after-install.sh: it spends one Gemini request and needs the phone to itself. Run by hand:
#   docs/e2e.sh            (tap points are the Galaxy S9's; override: WRITE_PILL="x y" ASK_FIELD="x y" VOICE_CANCEL="x y")
set -u
A="timeout 20 adb"
fail=0
STAMP=$(date +%H%M%S)
WRITE_PILL=${WRITE_PILL:-"540 2040"}
ASK_FIELD=${ASK_FIELD:-"540 2040"}
VOICE_CANCEL=${VOICE_CANCEL:-}
echo "$(date '+%H:%M') R docs/e2e.sh: functional E2E with [Test] data (cleaned up at the end)" >> /tmp/lumo-phone.txt

now() { $A shell date +%m-%d\ %H:%M:%S.000 </dev/null | tr -d '\r'; }
since=$(now)
step() { since=$(now); }
# seen <regex> [seconds]: a LumoLog line matching since the step began (polls; surfaces settle in 0.4-2 s).
seen() { local i; for i in $(seq 1 $((${2:-6} * 2))); do
  $A logcat -d -s LumoLog:I -T "$since" </dev/null 2>/dev/null | grep -qE "$1" && return 0; sleep 0.5; done; return 1; }
shown() { seen "SURFACE_SHOWN state=$1( |$)" "${2:-6}"; }
unseen() { ! seen "$1" "${2:-3}"; }
# Ask streams through whichever provider is set (Gemini or another AiProvider); both log the HTTP status only.
ask_replied() { seen "(GEMINI|CLOUD)_REQUEST code=200" 45 && unseen "ASK_FAILED" 1; }
check() { local name=$1; shift; if "$@"; then echo "e2e: $name ok"; else echo "e2e: $name FAILED" >&2; fail=1; return 1; fi; }
key() { $A shell input keyevent "$@" </dev/null; sleep 0.4; }
tap() { $A shell input tap $1 </dev/null; }
type_text() { $A shell input text "$(printf '%s' "$1" | sed 's/ /%s/g')" </dev/null; sleep 0.6; }
home() { key KEYCODE_HOME; sleep 1; }
testdata() { $A shell am broadcast -a com.sudhansh6.lumo.SHOW_TEST_DATA --ez on "$1" -n com.sudhansh6.lumo/.TestDataReceiver </dev/null >/dev/null; }
cleanup() { step; testdata false; sleep 2; home; }
trap cleanup EXIT

key KEYCODE_WAKEUP; sleep 1
testdata true; home

# Notifications: post -> Lumo's feed -> Lumo's notification center.
step
$A shell cmd notification post -t "[Test] E2E parcel $STAMP" "e2e_$STAMP" "[Test] Your parcel is out for delivery" </dev/null >/dev/null
check "a posted notification reaches Lumo's feed" seen "MILESTONE state=NOTIFICATION_FEED"
step; $A shell input swipe 40 2 40 1300 300 </dev/null
check "Lumo's notification center opens over Home" shown INBOX
home

# Notes: the Write pill focuses the end of today; a new "[Test]" line is saved.
step; tap "$WRITE_PILL"
if check "the Write pill opens Notes" shown NOTES; then
  step; key KEYCODE_ENTER; type_text "[Test] e2e note $STAMP"
  key KEYCODE_BACK; key KEYCODE_BACK
  check "a typed note line is saved to the journal" seen "MILESTONE state=NOTE_EDITED" 8
fi
home

# Ask (5 Dec: one page, no side pages): tap Home's bar, type a prompt, send; the chat opens in place.
step; tap "$WRITE_PILL"; sleep 0.8
type_text "[Test] reply with the single word ok"; key KEYCODE_ENTER
if check "sending from Home's bar opens the chat in place" shown ASK; then
  check "a typed prompt becomes an Ask turn" seen "MILESTONE state=ASK_TURN" 5
  check "Ask gets a model reply (not ASK_FAILED)" ask_replied
fi
home

# Voice: the side key's voice-note sheet records, and Cancel discards (never saved or transcribed).
if [ -n "$VOICE_CANCEL" ]; then
  step; $A shell am start -n com.sudhansh6.lumo/.VoiceNoteActivity </dev/null >/dev/null
  if check "the voice-note sheet opens" shown CAPTURE && check "recording starts" unseen "VOICE_(MIC_UNAVAILABLE|RECORD_FAILED)" 3; then
    step; tap "$VOICE_CANCEL"
    check "Cancel closes the sheet" shown HOME 4
    check "a cancelled voice note is not saved" unseen "MILESTONE state=(NOTE_SAVED|TRANSCRIPT_READY)" 4
  fi
else
  echo "e2e: voice cancel skipped (set VOICE_CANCEL=\"x y\" to the sheet's Cancel; Back or swipe-down would save room audio)"
fi

# Cleanup is asserted too: test data off dismisses the "[Test]" notification and deletes the "[Test]" line.
trap - EXIT
cleanup
check "test data off dismisses the [Test] notification" seen "MILESTONE state=NOTIFICATION_REMOVED" 6
check "test data off deletes the [Test] note line" seen "MILESTONE state=NOTE_EDITED" 6
exit "$fail"
