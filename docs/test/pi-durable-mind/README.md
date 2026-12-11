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

## USB pilot on an Android test device

The Mind screen’s **Pi Durable companion** entry is manual and disabled until
paired. Use a short-lived certificate with IP subjectAltName 127.0.0.1, a
random 32-byte token stored as 64 lowercase hex digits, a private local state
directory and read the certificate's SHA-256 DER fingerprint. Start
`node host.mjs` using the explicitly configured private certificate, key and
token file. The current Android fixture uses port 8848, generation 1 and
revision 1. Forward only that port via an authorized USB debugging connection.
The Android phone validates the pin, and the host accepts only loopback
connections, the pairing token and the closed event schema.

Pair in Mind, run **Run synthetic Mind check**, restart the host using the
same state, and tap **Replay previous check** before its ten-minute expiry.
A repeated receipt is compared, not applied again. The host uses the real
Pi Durable runtime and a synthetic provider. No private phone events, arbitrary
URLs, real paid model, or browser automation is wired in this pilot.
