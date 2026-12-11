# Mind harness restart proof

Requires Node 22.19 or newer. Run `npm ci --ignore-scripts`, then `npm test`.
Dependencies are pinned. The test itself calls no real model, signed-in account,
phone, or provider. It creates temporary SQLite stores, crashes the first
process while the faux provider is generating, and crashes a second after the
receipt commits. The final process asserts stable private Mind and distinct Chat
conversation IDs, one local receipt and zero model calls for the duplicate wake.

This is a standalone companion-harness proof, not an active Android transport,
a real Home card test, or exactly-once delivery to a third party.
