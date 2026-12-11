# Chat-authored Home and notification replies

**Current base:** Lumo USB pilot, 6d80c08. No personal provider session or paid model is
needed for these checks. The Pi Durable USB health receipt is independent of Chat
and does not imply that an authored WhatsApp integration is installed.

## Production baseline

- `preview_source_reader` can propose an existing site's approved read-only row,
  title and same-origin link mapping. Its resolver excludes messaging profiles.
  It cannot inspect a linked browser session or bind actions into a chat.
- WhatsApp Web notification previews can select an exact, still-current cue and
  prepare a local draft. They do not contain a verified complete thread or a
  native send control. The shipping fallback copies the draft and opens WhatsApp Web.
- Native notification replies are different: use a currently active exact
  Android RemoteInput, and only show historical context already in that notification.

## Synthetic browser gate

`python3 docs/test/message-reply-workflow-browser.py --chromium /path/to/chromium`
runs a no-network browser fixture. It verifies duplicate display names, an exact
record handle, changed account and wrong-thread rejection, visible history where
available, an attachment placeholder, stale draft rejection, and layout drift with
a replacement mapping. The send test is **review only** and asserts zero sends.

This fixture supplies two example proposals. It does not verify that an actual
agent produced a mapping from Chat. It does not verify Android UI or WhatsApp.

## Next acceptance gate

First enable an isolated, disposable test profile, not a personal account.
Give the Mind only reduced structural observations and typed, read-only tools.
Submit from **Chat**:

> I want to see the thread when I tap Reply in Home or Notifications, and I
> want to be able to send my reply there.

Pass only if the Mind reports available/missing capabilities honestly, proposes
a source- and grant-scoped versioned recipe, and tests it against synthetic
same-name and changed-layout fixtures. Both Home and Notifications should share
one native thread view fed by the same approved binding. Normal taps make zero
model calls. A layout break must stop, record a content-free receipt, and
propose a repair, not guess a recipient.

Sending must be a separate reviewed action, bound to the verified conversation
and exact current draft. Canceled, stale, relinked, ambiguous, or duplicate
attempts must fail closed. Only a separately authorized test account with an
explicit recipient and message can exercise a real send.
