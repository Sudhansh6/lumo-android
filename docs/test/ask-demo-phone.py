#!/usr/bin/env python3
"""Run the original synthetic Ask failures on an unlocked phone. Never tap Apply."""
import argparse
import secrets
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PINE = (
    "Synthetic test only. No real data or actions. Pine Trip and Cedar Trip both have a hotel. "
    "Pine only has a flight receipt and a rental pickup before the hotel. For Pine name the next "
    "two actions after landing and whether a boarding pass is known. Do not use Cedar or invent details."
)
CORRECTION = (
    "Correction for Pine. The rental was cancelled. A copied Cedar email says boarding pass attached "
    "but belongs to Cedar. Pine hotel does not hold rooms after midnight and arrival is 1240 AM. "
    "What should I verify first and is Pine boarding pass known. Do not take action."
)
RULE = (
    "Preview only. Make a Home rule named PineTestReturn. Show an Open return source card only when "
    "an email subject contains TESTPINE4829 and says return authorized. "
    "Never show it if refunded or cancelled. Do not apply or contact anyone."
)
SIMPLE = (
    "Try a simpler separate preview. Make a Home rule named PineTestSimple. "
    "When an email subject contains exactly TESTPINE4829 show a card with Open return source. "
    "No exclusions need to be checked. Preview only and do not apply."
)
CONTROL = "Preview moving Flashlight to the end of the Quick Settings shortcuts in Lumo Control. Do not apply."
TIME = (
    "Preview a new Home rule called PineTestPlan. Show a button in Now on weekdays from 7 to 9 AM. "
    "When I tap it prefill Ask with What is my plan today. Do not apply."
)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--adb", default="adb")
    cli.add_argument("--serial", required=True)
    cli.add_argument("--package", default="com.sudhansh6.lumo")
    cli.add_argument("--case", choices=("all", "trip", "rule", "simple", "control", "time"), default="all")
    args = cli.parse_args()
    adb = [args.adb, "-s", args.serial]
    dump = f"/data/local/tmp/lumo-ask-demo-{secrets.token_hex(8)}.xml"

    def sh(*command, timeout=15):
        return subprocess.check_output(adb + list(command), timeout=timeout)

    def nodes():
        sh("shell", "uiautomator", "dump", dump, timeout=20)
        xml = sh("exec-out", "cat", dump, timeout=9)
        result = [n for n in ET.fromstring(xml).iter("node") if n.get("package") == args.package]
        if not result:
            raise RuntimeError("Open the intended Lumo app on the unlocked phone.")
        return result

    def label(n):
        return (n.get("text") or n.get("content-desc") or "").strip()

    def tap(n):
        x, y, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "")))
        if x >= x2 or y >= y2:
            raise RuntimeError("Selected control is not visible.")
        sh("shell", "input", "tap", str((x+x2)//2), str((y+y2)//2))

    def find(ns, *labels):
        return next((n for n in ns if label(n) in labels), None)

    def ask(prompt):
        ns = nodes()
        field = find(ns, "Ask anything", "Search or ask")
        if field is not None:
            tap(field)
            ns = nodes()
        if not any(n.get("class") == "android.widget.EditText" and n.get("focused") == "true" for n in ns):
            raise RuntimeError("Ask input is not focused; no test text was sent.")
        assert re.fullmatch(r"[A-Za-z0-9 .,-]+", prompt)  # shell input has a deliberately tiny alphabet.
        sh("shell", "input", "text", prompt.replace(" ", "%s"), timeout=45)
        ns = nodes()
        send = find(ns, "Send", "Send message", "Ask Agent", "Ask Lumo")
        if send is None:
            # Lumo Search can initially expose only its field; Enter reveals Ask without sending.
            sh("shell", "input", "keyevent", "KEYCODE_ENTER")
            ns = nodes()
            send = find(ns, "Send", "Send message", "Ask Agent", "Ask Lumo")
        if send is None:
            raise RuntimeError("Couldn't find Agent's Send button or the Search handoff; no preview was applied.")
        tap(send)
        # A preview may take a second model call. Do not mistake the keyboard
        # disappearing, stale history, or an in-flight bubble for a completed turn.
        deadline = time.monotonic() + 100
        previous = None
        while time.monotonic() < deadline:
            time.sleep(2)
            ns = nodes()
            text = [label(n) for n in ns if label(n)]
            start = next((i for i in range(len(text)-1, -1, -1) if text[i] == prompt), None)
            if start is None:
                continue
            tail = text[start+1:]
            stop = next((i for i, item in enumerate(tail) if item == "Ask anything"), len(tail))
            answer = "\n".join(tail[:stop]).strip()
            preview = find(ns, "Apply") is not None and find(ns, "Not now") is not None
            if preview:
                break
            if find(ns, "Stop", "Lumo is working") is not None or not answer:
                previous = None
                continue
            if answer == previous:
                break
            previous = answer
        else:
            raise RuntimeError("Could not verify a completed reply to the synthetic prompt.")
        if preview:
            tap(find(ns, "Not now"))
        return answer, preview

    def preview_case(name, text):
        answer, preview = ask(text)
        print(f"{name}: {'PREVIEW' if preview else 'NO PREVIEW'}\n{answer}", flush=True)
        return preview

    def trip():
        answer, _ = ask(PINE)
        print(f"Trip reasoning:\n{answer}", flush=True)
        corrected, _ = ask(CORRECTION)
        print(f"Correction:\n{corrected}", flush=True)
        return all(word in answer.lower() for word in ("rental", "hotel", "boarding pass")) and \
            all(word in corrected.lower() for word in ("hotel", "boarding pass")) and \
            "policy is unclear" not in corrected.lower()

    cases = {
        "trip": trip, "rule": lambda: preview_case("Email with exclusions", RULE),
        "simple": lambda: preview_case("Simple email rule", SIMPLE),
        "control": lambda: preview_case("Flashlight control", CONTROL),
        "time": lambda: preview_case("Time-based rule", TIME),
    }
    selected = cases if args.case == "all" else {args.case: cases[args.case]}
    try:
        results = []
        for name, run in selected.items():
            results.append((name, run()))
        print("\nResult:", results, flush=True)
        return 0 if all(passed for _, passed in results) else 1
    finally:
        subprocess.run(adb + ["shell", "rm", "-f", dump], stdout=subprocess.DEVNULL, timeout=12)


if __name__ == "__main__":
    raise SystemExit(main())
