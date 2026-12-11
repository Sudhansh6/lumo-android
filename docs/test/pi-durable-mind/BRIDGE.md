# Companion bridge: first integration boundary

This is a development-only, metadata-only bridge contract. It does not add an
internet endpoint, an Android network permission, a source/login grant, a
paid model, or a device-control capability.

- A phone-generated event carries a random, one-occurrence token, a policy
  generation and expiry, and only enumerated workflow facts. No sender,
  account, package, address, URL, raw notification, photo, clipboard item,
  provider cookie, or arbitrary text can fit the wire schema.
- The harness receipt is a bounded proposal or observation, never an action.
  Android checks generation, expiry, and the exact persisted pending
  occurrence before accepting it. Consuming the receipt and recording the
  decision must share one transaction.
- Test transport on localhost with generated credentials and synthetic
  events. Never expose an Android debugging port, accept remote hosts by
  default, or connect an existing live source to the test harness.
- Persistent IDs belong to the private Mind and foreground Chat threads.
  A retry reuses a harness submission key, but the Android state service
  remains authoritative for cue and effect commitment.
- After host proof, wire a dedicated, explicitly paired phone companion with
  revocation, authenticated transport, and non-network fallback. Home
  continues on the last valid local rule when the host is unavailable.

No claim of Android pairing or end-to-end phone operation until verified.
