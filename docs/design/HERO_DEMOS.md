# Lumo: first useful phone demos

The goal is a launcher worth using every day: one persistent assistant, a Home that shows the next useful action, and a Focus that keeps a project's or trip's context together. Keep the existing index, connectors, Focus collections, skill files and card renderer. Add behavior only where a replayable demo shows a gap.

## How these demos are built

Lumo's Ask authors and revises the rules. Keep these scenarios as synthetic tests, not bundled workflows. The app supplies reusable input types, time anchors, preview and apply, local actions and undo. It does not ship a trip stage machine or install a ride shortcut by default. An unlocked Focus supplies only its own records to a rule explicitly written against Focus evidence. Before the user applies anything, the Ask preview reports how the candidate differs on current local evidence. A date-only booking is not a precise departure or arrival, and a reservation is not a boarding pass.

An example prompt inside a trip Focus: “Make a rule named Flight reminder for flight records in this Focus. Bring up the flight booking in Now in the three hours before its confirmed departure. Show me the preview.” Then: “Revise Flight reminder to show only in the last hour before departure.” The same rule should be replaced rather than duplicated. For a global Home shortcut, ask from global Ask, not inside a Focus.

The offline regression test supplies a canned model tool call to Ask's real stream handler and checks preview → apply → Home output → revision → undo. This verifies the plumbing, not that any particular live model will author the right rule from those prompts.

## 1. Trip Focus: trust the right booking

Create two synthetic trips with bookings that use the same words but different destinations. Keep the correct booking in one Focus even though the booking itself doesn't name the trip. Open that Focus, search for `hotelconfirmation`, and check that only its booking appears. **Search everywhere** should reveal both. **Back to Focus** should narrow the same query again. With the correct booking absent, report that it wasn't found in this Focus; don't borrow the other trip's answer. This tests the lookup, not the quality or reach of the email connector.

Next, use a fixed clock and a synthetic itinerary. Before departure, the card should put the pass and anything missing first. After arrival, the same Focus should put the hotel and directions first. Switch to another trip while the first card is visible to check that no content carries over. Verify real itinerary retrieval on the S9 only after the fixture works end to end.

## 2. Commute: save a real interaction

Start with a manual **Bike to work** shortcut. On the S9, time the full path from unlocking the screen to the Lyft bike scanner against the normal workflow. Verify how deep the official handoff goes; don't claim one-tap unlock if the provider only opens its app. Only then add a suggestion for office departures. Replay office departures alongside errands, weekends, and ambiguous departures; silence is preferable to an irrelevant button. A ride alternative opens for review and never books silently.

## 3. Return: earn a proactive interruption

Use one active return the user chooses. Search should find the source and show the explicit deadline, drop-off instructions, and a path back to the original confirmation. Simulate the approach of the deadline and surface one deduplicated Home card. Show an unknown deadline as unknown, and clear the card when the return is handled. Distinguish a connector that never saw the message from an indexed message that search ranked poorly.

## Once the loops work: teach Lumo to change its behavior

Use the persistent chat to correct a card, such as “only surface venue changes within two hours of leaving.” Replay the proposed change on synthetic cases before saving it as a versioned rule. Then vary the connector (message versus email) and prove the same rule applies. Let the assistant author and run bounded recipes through typed tools; keep permission checks, external-action confirmation, execution budgets, and rollback independent of anything the assistant generates. Add worker agents only when a real demo needs scoped delegation.

## Test boundaries

Use synthetic records and no personal connector credentials on emulators. Verify lexical search and navigation there. The S9 is the gate for real connector coverage, semantic search with the phone's model, provider handoffs, physical scans, voice and Samsung gestures. Record the first failure at capture, indexing, ranking, scope, card, or handoff instead of marking the whole workflow green.
