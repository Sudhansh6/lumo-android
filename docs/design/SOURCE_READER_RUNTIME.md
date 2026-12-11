# Source readers: platform capabilities vs. source-specific knowledge

## Current paths

- A normal website is read with the packaged WebView reader and site hints. For eligible sites, Chat can propose a primary and fallback selector mapping. The approved mapping is saved locally and rerun without a model, but Chat does not inspect the browser to discover it. Authored records must have exact same-origin links.
- The signed-in Web messaging path reads a rendered list with packaged parsing and separate native gates (source grant, active list, source-provided time, unread count and direction). It is not on the normal website mapping API. The installed WhatsApp reader is part of the launcher APK, not a separately installed app.
- Native notifications, Android calendar, and mail run through their own supported Android or provider interfaces. These are not browser parsers, and granting source access never grants a generic browser action or permission to send.

## First runtime edit

For an already working supported messaging source, Chat may propose a per-source **Reply evidence rule**. It may require one explicit marker on the actual preview, with an optional outgoing marker. This is a bounded data rule, not site-authored arbitrary JavaScript. It can only narrow existing eligibility; it cannot change origins, grant a source, read the selected thread, or send. The same rule is evaluated on foreground and background reads. A previously saved observation cannot qualify while a different rule is selected. The saved rule is editable through another reviewed proposal or Undo, with no APK update.

A badge that applies to the chat may count older messages. It is not, on its own, evidence that the latest preview is from the other person. For approved strict rules, absence or ambiguity of the required marker removes the Reply suggestion; the older indexed source records are not deleted. This is a safe gate, not an auto-discovery or a replacement parser, and may suppress useful cards when a site stops publishing the marker.

## Acceptance test for self-repair

1. User reports an incorrect card in Chat. The shared **on-phone Mind** records a source repair job; Home or Sources can observe the same job without starting a second one.
2. Within the user's already approved, isolated browser session, a read-only capability captures bounded structural evidence only. No message bodies, contact names, screenshots, credentials, or browser storage go to a model. If the browser or source cannot enforce scope, the job pauses without falling back to a shared profile.
3. Mind authors a candidate and replays positive, outgoing, already-read, ambiguous, stale, wrong-route and changed-layout examples locally. A dry run must prove positive coverage as well as rejection; “hide everything” is not success.
4. Preview explains the data and UI change; the user applies a reversible validated version. A source/account change revokes it. After process restart the same approved version runs with zero model calls on normal refresh, and emits bounded content-free diagnostics on drift. Home uses fresh evidence from that version.
5. Verify on the S9 without an APK update between authoring and applying, then repeat against an unrelated test source. A fixture-supplied model reply passing the authoring tool is not proof of autonomous repair or authenticated WhatsApp behavior.

Still needed: durable production client routing, profile isolation, structural browser discovery, a held-out local repair test before promotion, and general source-specific parser authoring beyond the monotone Reply rule.
