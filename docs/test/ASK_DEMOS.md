# Agent demo regression checks

## What was broken

On the installed S9 build, Ask could preview moving a Flashlight control but rejected an email-triggered rule with exclusions, a simpler email rule, and a weekday rule. It also turned a user's explicit “does not hold rooms after midnight” into uncertainty. These are live observations; the prior build did not report which part of the generated payload failed.

The current authoring pipeline is: provider tool call → validate declarative payload → preview on the current configuration → Apply (explicit user action) → revision-checked local commit → optional Undo. Ask owns the rules; Kotlin supplies the bounded schema and actions. Test rules are not packaged as production workflows.

## Fixes to verify

- The preview tool accepts structured rule edits, revisions, and shortcut patches. Older string replies remain compatible. A single edited rule no longer needs to serialize the entire catalog into a bounded patch.
- A rejected, complete launcher proposal can get one restricted repair call. The provider sees a fixed failure category and guidance, not local configuration contents. Multiple or incomplete calls and attempts outside the current Focus fail closed. Nothing is applied during repair.
- Ask treats the user's latest explicit correction as a premise, not as independent confirmation. It should say when a given constraint rules out a proposed plan and preserve uncertainty only where the facts are unknown.

## Replay on an unlocked test phone

Use a new Ask conversation and a build signed for that installation. Leave the AI source settings as the owner configured them. Run with a synthetic prompt only; no card is applied and no external action is requested.

```sh
python3 docs/test/ask-demo-phone.py --serial EMULATOR_OR_DEVICE_SERIAL
```

| Case | Expected |
| --- | --- |
| Trip A vs. Trip B | Rental first, then hotel; receipt does not prove a boarding pass. |
| Cancelled rental and explicit no-hold policy | Keep the other trip's pass out. The current arrival conflicts with the stated hotel policy; only an exception or alternative is uncertain. |
| Email-triggered rule with exceptions | Real preview with Apply and Not now, not a claim that settings changed. Check that the refunded/cancelled exclusions survived. |
| Simple email trigger | Real preview; no invented details or external action. |
| Flashlight ordering | Real preview; no change applied. |
| Weekday routine | Real preview of a time window and tap-to-prefill action. |

On the S9, use the existing Lumo installation updated in place. Do not create an
extra QA instance, uninstall the only app, clear its data, or change its configured
provider to make this replay pass. A separate emulator may use its own synthetic
fixture package and an already authorized test provider; it is not an S9 pass.
The script verifies that a response is present and detects preview controls; inspect the
actual rule content before scoring a semantic pass.

A live pass requires seeing those outcomes through the real Ask UI. The offline suite checks wire framing, recovery gating, preview and Apply separation, create/revise/Undo, and context instructions. It does not establish that a live provider will always honor those instructions.
