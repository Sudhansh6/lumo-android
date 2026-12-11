# Day-to-day acceptance replay

Use the real Lumo surfaces with invented records [Test]. Compare the **rendered card** and the **external destination** separately. A correct payload in a unit test is not proof that Android or the target app consumed it. See [the product spec](../SPEC.md) for the status of open requests.

## Run

```sh
# Before replacing a verified checkout's JUnit results, preserve the XML for comparison.
mkdir -p /tmp/lumo-previous-junit
cp app/build/test-results/testDebugUnitTest/TEST-*.xml /tmp/lumo-previous-junit/
./gradlew :app:testDebugUnitTest
python3 docs/test/day-to-day-matrix.py app/build/test-results/testDebugUnitTest \
  --baseline /tmp/lumo-previous-junit --strict
```

The first row is one synthetic day exercising production skills, projection, semantic answers and rendering. Subsequent cases tie assertions to earlier regressions. A skipped or missing result is not a pass. The baseline report describes only the previous **JVM** run, not the app installed on the S9.

## Phone acceptance checklist

Test only one matching-signed Lumo installation, updated in place. Confirm the package version, that Home opens, and that existing data remains. Use synthetic records or a separate designated test account already authorized to the app, never the owner's real mail or connectors for scripted checks. The user must tap or approve the handoff, and no real reply, payment, ride or booking should be sent.

| Flow | Given | Pass criteria | What isn't a pass |
| --- | --- | --- | --- |
| Commute/Maps | A test event with a place and a near-identical event with a different place | Tap Directions on the first event; Maps shows its exact destination, not its title or the second event's destination. An unsupported app yields an explicitly labeled fallback. | A URL in a log, generic launch, or wrong coordinates/place. |
| Cab | An explicit different starting point and destination | Tap the ride cue and review the app's destination. Missing map coordinates or unsupported provider give an honest, no-booking fallback. | Opening the app lobby with no destination or submitting a booking. |
| Email reply | Two messages with the same subject, sent to different addresses/accounts | Tap the newer message's review/reply cue. It shows or opens **that message**. If an exact native route isn't available, show the authorized local message, explain any limitation and keep any app launcher labeled separately. | Treating generic inbox launch, opening its sibling or preparing a reply to only a sender guess as success. |
| Returns | A confirmed return, a refunded lookalike and a deadline-less thread | Only the actual pending return gets the card; show exact verified drop-off/deadline and open its source. Missing deadline stays unknown. | Inventing a date, surfacing refunded item or opening a generic app without labeling it. |
| Trip | Two overlapping Focus trips, departure and arrival events, a ticket and an order confirmation | Wrong trip's records never leak; departure uses the **origin** airport, arrival uses the **destination** lodging; receipt is not a boarding pass; an explicit no-hold rule after midnight is respected. Only show the boarding pass action if grounded. | A categorical claim from a receipt, an incorrect airport or pass, or preview-only instead of a real exact handoff. |
| Home freshness | Two notification sources, each with matching fresh and week-old records | Home checks original timestamps; change one selected source's cutoff, preview then apply, and restart. The other source's policy and Inbox stay untouched. An “arriving today” card expires at local midnight without requiring a reclassification. | Clearing inbox, applying to the whole source kind, no rollback or resurrection from a stale cached frame. |
| Agent/Focus | A reviewed source or layout change in one Focus | Edit → Preview → Apply → reopen after restart → verify same config. A crossed-scope item does not appear. Undo works. Run the [six Agent prompt cases](ASK_DEMOS.md); inspect responses, not just the existence of Apply. | A UI toast without a committed revision, an unauthorized source attachment, or a synthetic answer called a live model pass. |
| Maintainer | An approved synthetic connector whose fixture shape changes after a success | Same record acknowledges failure and resumes after process restart. A tested repair keeps prior good state until approval/verification, binds the exact item, and avoids a second network read or write on retry where replay can verify it. | A canned retry, claiming repair from `200 OK`, or enabling arbitrary code/permissions. |

Current repair coverage verifies a user-approved reader fallback after a markup change. The automatic generation and validation of an unforeseen replacement is a separate acceptance criterion, not implemented by the fallback.

A phone pass means the outcome was observed on the matching-signed S9. An emulator or JVM pass and a static/spec-only check should be reported as such. If the S9 cannot be updated without risking its data, leave `device` unmeasured and do not mark the flow complete.
