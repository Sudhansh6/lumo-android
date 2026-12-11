#!/usr/bin/env bash
# Uses a disposable Android emulator with no existing Lumo install.
set -euo pipefail
serial="${1:?Usage: focus-search-smoke.sh emulator-SERIAL PATH-TO-APK}"
apk="${2:?Supply the path to the debug APK}"
case "$serial" in emulator-[0-9]*) ;; *) echo "An emulator serial is required." >&2; exit 1;; esac
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
package=com.sudhansh6.lumo
adb0="${ADB:-adb}"
adb() { "$adb0" -s "$serial" "$@" </dev/null; }
test "$(adb shell getprop ro.boot.qemu | tr -d '\r')" = 1 || test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
if adb shell pm path "$package" | grep -q '^package:'; then
    echo "Use a disposable emulator without Lumo installed." >&2
    exit 1
fi
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
adb install "$apk"
adb shell input keyevent 82
python3 - "$work/fixtures" <<'PYFIXTURE'
import hashlib, json, pathlib, sys, time
root = pathlib.Path(sys.argv[1])
now = int(time.time() * 1000)
focuses=[]
for name, id_, note in [
    ("Harbor trip", "hero-harbor", "Harbor hotelconfirmation"),
    ("Summit trip", "hero-summit", "Summit hotelconfirmation"),
]:
    nid = "p-" + id_ + "-booking"
    focuses.append({"id":id_,"title":name,"createdAt":now,"pinned":True})
    data = f"---\nid: {nid}\ntitle: {note}\nspace: {nid}\nupdated: {now}\nprivacy: local\n---\nReservation is confirmed by the hotel.\n"
    p = root / "pages" / (nid + ".md")
    p.parent.mkdir(parents=True, exist_ok=True); p.write_text(data)
    h = hashlib.sha256(id_.encode()).hexdigest()[:20]
    slug = name.lower().replace(" ", "-")
    p = root / "mind/focus" / (slug + "-" + h + ".md")
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text("---\nfeedback: "+json.dumps({"kept":["page:"+nid]})+"\n---\n# "+name+"\n")
p=root/"home/focus.json";p.parent.mkdir(parents=True, exist_ok=True);p.write_text(json.dumps(focuses))
PYFIXTURE
adb shell run-as "$package" mkdir -p files/pages files/home files/mind/focus
while IFS= read -r f; do
    rel="${f#"$work/fixtures/"}"
    "$adb0" -s "$serial" shell -T "run-as $package sh -c 'cat > files/$rel'" < "$f"
done < <(find "$work/fixtures" -type f)
adb shell am start -W -n "$package/.MainActivity"
tap_ui() {
  local label="$1" coords=""
  for j in $(seq 1 9); do
    adb shell uiautomator dump /data/local/tmp/lumo-test-ui.xml >/dev/null
    adb shell cat /data/local/tmp/lumo-test-ui.xml > "$work/ui.xml"
    coords="$(python3 - "$work/ui.xml" "$label" <<'PY'
import re,sys,xml.etree.ElementTree as E
label=sys.argv[2].lower()
for n in E.parse(sys.argv[1]).iter('node'):
 if label not in ((n.get('text') or '').lower(),(n.get('content-desc') or '').lower()):
  continue
 a=[int(x) for x in re.findall(r'\d+', n.get('bounds',''))]
 if len(a)==4 and a[2]>a[0] and a[3]>a[1]:
  print((a[0]+a[2])//2,(a[1]+a[3])//2)
  break
PY
)"
    if test -n "$coords"; then read -r x y <<< "$coords"; adb shell input tap "$x" "$y"; return; fi
    sleep 4
  done
  printf 'Could not find the UI control: %s\n' "$label" >&2
  return 1
}
assert_results() {
  local scope="$1"
  for j in $(seq 1 10); do
    adb shell uiautomator dump /data/local/tmp/lumo-test-ui.xml >/dev/null
    adb shell cat /data/local/tmp/lumo-test-ui.xml > "$work/ui.xml"
    if grep -qi 'Harbor hotelconfirmation' "$work/ui.xml"; then
      if [ "$scope" = "scoped" ]; then
        ! grep -qi 'Summit hotelconfirmation' "$work/ui.xml" || return 1
        return 0
      elif grep -qi 'Summit hotelconfirmation' "$work/ui.xml"; then return 0; fi
    fi
    sleep 4
  done
  return 1
}
# Index the exact synthetic pages in this disposable emulator, not a UI migration.
adb shell am broadcast -n "$package/.FocusSearchSmokeIndex" | grep -q 'result=-1'
tap_ui "Harbor trip"
sleep 5
adb shell am start -W -n "$package/.MainActivity" --es genui_search hotelconfirmation
assert_results scoped
tap_ui "Search everywhere"
assert_results global
tap_ui "Back to Focus"
assert_results scoped
echo "Verified: Focus results never showed the other booking until globally expanded."
