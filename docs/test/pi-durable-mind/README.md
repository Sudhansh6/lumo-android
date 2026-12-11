# Mind harness restart proof

Requires Node 22.19 or newer. Run `npm ci --ignore-scripts`, then `npm test`.
Dependencies are pinned. The test itself calls no real model, signed-in account,
phone, or provider. It creates temporary SQLite stores, crashes the first
process while the faux provider is generating, and crashes a second after the
receipt commits. The final process asserts stable private Mind and distinct Chat
conversation IDs, one local receipt and zero model calls for the duplicate wake.

This is a standalone companion-harness proof, not an active Android transport,
a real Home card test, or exactly-once delivery to a third party.

`npm test` also reopens the metadata-only companion bridge and checks the
closed frame schema, policy revision, expiry, and revoke-during-run behavior.
The test host runs in-process and never listens on a socket. The matching Kotlin
codec is tested by the Android JVM lane, but pairing and Android receipt
commit are not integrated yet. See [bridge boundary](BRIDGE.md).
