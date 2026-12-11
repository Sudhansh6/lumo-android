# Real-world Chat QA

Use actual user phrasing on the physical phone only after installing the matching build. Do not tap
a handoff that books, makes a payment, unlocks anything, or sends a message. Do not inspect personal
source data. Record distinct levels of evidence: typed into Chat, results visible, target profile
verified, effect verified (if requested and safe). A tap-only “Open app” is not an in-app handoff.

| Input | Expected behavior |
|---|---|
| `open lift bike` | If Lyft Bike is a unique installed target, show its tap-only Open cue. If only Lyft is installed, label the generic app launch and say the bike screen is unverified. |
| `open lyft bkie` | Same if the installed label is Lyft Bike. No inferred scanner URI. |
| `open goo ma` / `open gm` | Offer the unique installed Google Maps only. Without a destination, don't claim directions. If ambiguous, clarify. |
| `gm` | Search can show matching apps. No local app-open cue from the bare abbreviation. |
| `opn lyft bike` | Falls through to the general conversation in the local resolver; evaluate the actual answer separately. |
| `cab pls` | A ride request without an explicit destination shouldn't claim a fare or book a ride. |
| `don't open Lyft` | No launch cue or execution. |
| `open Lyft and book me a bike` | No local app-only shortcut or booking. Main conversation must distinguish the requested tasks. |
| `open Lyft without paying` | No local shortcut. It must not imply free rides, unlock, pay, or bypass service rules. |
| `open the moon` | No installed-app match or fabricated package. |

Automated: `./gradlew :app:testReleaseUnitTest --tests '*ChatAppOpenTest'`. Tests use synthetic
installed-app snapshots and the production Chat resolver, never live providers or effect execution.
