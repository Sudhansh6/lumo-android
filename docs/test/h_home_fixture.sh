#!/usr/bin/env bash
# H's Home device fixture: invented [Test] data only (docs/RULES.md "Real data").
#   docs/test/h_home_fixture.sh morning   # [Test] events later today + tomorrow, a message, a money notice, a parcel on the way
#   docs/test/h_home_fixture.sh ride      # morning + a [Test] event with a place starting in 75 min (Ride card first)
#   docs/test/h_home_fixture.sh conflict # FLOW-1: overlapping [Test] events, one with a place
#   docs/test/h_home_fixture.sh resolve-conflict # remove the second [Test] event; the card should clear
#   docs/test/h_home_fixture.sh cleanup   # deletes the "Lumo Test" calendar, clears shell notifications, Show test data off
# While "Show test data" is on, Home shows test data only (TestData.kt), so screenshots never hold real data.
set -euo pipefail
ADB=${ADB:-adb}
ACCOUNT="caller_is_syncadapter=true&account_name=lumo_test&account_type=LOCAL"

calendar_id() {
  $ADB shell "content query --uri content://com.android.calendar/calendars --projection _id --where \"account_name='lumo_test'\"" \
    | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | head -1
}

ensure_calendar() {
  local id; id=$(calendar_id)
  if [ -z "$id" ]; then
    $ADB shell "content insert --uri 'content://com.android.calendar/calendars?$ACCOUNT' --bind account_name:s:lumo_test --bind account_type:s:LOCAL \
      --bind name:s:lumo_test --bind 'calendar_displayName:s:Lumo Test' --bind calendar_color:i:-12627531 --bind calendar_access_level:i:700 \
      --bind ownerAccount:s:lumo_test --bind visible:i:1 --bind sync_events:i:1 --bind calendar_timezone:s:Asia/Kolkata"
    id=$(calendar_id)
  fi
  echo "$id"
}

# event <calendar id> <start epoch s> <minutes> <title> [location]
event() {
  local start=$(( $2 * 1000 )) end=$(( ($2 + $3 * 60) * 1000 ))
  $ADB shell "content insert --uri 'content://com.android.calendar/events?$ACCOUNT' --bind calendar_id:i:$1 --bind 'title:s:$4' \
    --bind 'eventLocation:s:${5:-}' --bind dtstart:l:$start --bind dtend:l:$end --bind eventTimezone:s:Asia/Kolkata"
}

clear_events() {
  local id=$1
  $ADB shell "content delete --uri 'content://com.android.calendar/events?$ACCOUNT' --where 'calendar_id=$id'" || true
}

notify_message() { # tag who text
  $ADB shell "cmd notification post -S messaging --conversation '[Test] $2' --message '[Test] $2:$3' -t '[Test] $2' $1 '$3'" >/dev/null
}
notify() { # tag title text
  $ADB shell "cmd notification post -S bigtext -t '$2' $1 '$3'" >/dev/null
}

test_data() { $ADB shell am broadcast -a com.sudhansh6.lumo.SHOW_TEST_DATA --ez on "$1" -n com.sudhansh6.lumo/.TestDataReceiver >/dev/null; }

morning() {
  local id now day
  id=$(ensure_calendar); clear_events "$id"
  now=$($ADB shell date +%s | tr -d '\r')
  day=$(( now - (now + 19800) % 86400 ))           # today 00:00 IST
  event "$id" $(( day + 20 * 3600 )) 90 "[Test] Dinner with Priya" "[Test] Toit, Indiranagar"
  event "$id" $(( now + 4 * 3600 - now % 1800 )) 30 "[Test] Design review"
  event "$id" $(( day + 86400 + 7 * 3600 )) 60 "[Test] Squash" "[Test] Mission Rex"
  $ADB shell am force-stop com.android.shell
  notify_message t_priya "Priya" "Are we still on for dinner tonight?"
  notify t_bank "[Test] Bank" "Rs 1,200 debited from a/c XX12 for [Test] Grocer"
  notify t_parcel "[Test] Out for delivery" "Your package with [Test] Yoga mat is out for delivery"
  test_data true
}

ride() {
  morning
  local id now
  id=$(calendar_id); now=$($ADB shell date +%s | tr -d '\r')
  event "$id" $(( now + 75 * 60 )) 60 "[Test] Lunch with Arjun" "[Test] Truffles, Koramangala"
  test_data true
}

delete_fixture_event() {
  local id=$1 title=$2
  $ADB shell "content delete --uri 'content://com.android.calendar/events?$ACCOUNT' --where \"calendar_id=$id AND title='$title'\"" >/dev/null
}

conflict() {
  local id now
  test_data true
  id=$(ensure_calendar); now=$($ADB shell date +%s | tr -d '\r')
  delete_fixture_event "$id" '[Test] Block print workshop'
  delete_fixture_event "$id" '[Test] Studio review'
  event "$id" $(( now + 35 * 60 )) 45 '[Test] Block print workshop' '[Test] Alder Hall'
  event "$id" $(( now + 55 * 60 )) 35 '[Test] Studio review'
}

resolve_conflict() {
  local id; id=$(calendar_id)
  if [ -n "$id" ]; then delete_fixture_event "$id" '[Test] Studio review'; fi
}

cleanup() {
  local id; id=$(calendar_id)
  if [ -n "$id" ]; then
    $ADB shell "content delete --uri 'content://com.android.calendar/calendars?$ACCOUNT' --where \"account_name='lumo_test'\"" || true
  fi
  $ADB shell am force-stop com.android.shell
  test_data false
}

case "${1:-}" in
  morning) morning ;;
  ride) ride ;;
  conflict) conflict ;;
  resolve-conflict) resolve_conflict ;;
  cleanup) cleanup ;;
  *) echo "usage: $0 morning|ride|conflict|resolve-conflict|cleanup" >&2; exit 2 ;;
esac
