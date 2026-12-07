# Security and privacy: where your data can go

Short answer: Lumo has no Lumo server, no telemetry, no analytics or crash-reporting SDK, and no ads. Everything it reads is
stored on the phone. Data leaves the phone only to the services below, and cloud AI is off until you turn it on per source.

This page answers "what talks to the network". The detailed findings and fixes are in [SECURITY_AUDIT.md](SECURITY_AUDIT.md).

## Network destinations

| Destination | When | What is sent |
|---|---|---|
| `openrouter.ai` (zero data retention) | Cloud AI is on, and only for the sources you picked in Settings › AI | Redacted text for Ask, Home and Focus. See "Cloud AI" below |
| `generativelanguage.googleapis.com`, `api.openai.com` | Live voice only, after its own consent and microphone grant | Your voice session audio and transcript |
| `gmail.googleapis.com`, `www.googleapis.com`, Google Play services | You link Gmail | Gmail read requests with your OAuth token |
| `api.notion.com` | You link Notion | Notion API reads with your token |
| Websites you add as sources (for example `web.whatsapp.com`, `news.ycombinator.com`) | Sync, in a hidden Lumo browser | Whatever the site itself receives when you use it in a browser: your session cookie, IP address, normal page requests |
| `huggingface.co` | Once, to download the on-device embedding model (pinned revision) | A file download; no personal data |
| `api.frankfurter.dev` | A currency answer | `base=USD`; not your amount or query |
| Pages linked in your notes | Link previews, if on | One cookie-less GET of the page's `<head>` |
| `www.google.com` (Search, Maps), ride apps | Only when you tap a web, map or ride action | It opens the browser or the app; Lumo does not call these in the background |

There are no other hosts in the code. To check: `grep -rhoE "https://[a-zA-Z0-9.-]+" app/src/main | sort -u`.

## Telemetry

None leaves the phone. `LumoLog` is the only log API. It records typed metadata (counts, states, latency, status codes, token
counts and reported cost) to app-private files, never content. Release builds strip debug logging, WebView console output is
swallowed, and crash records keep only the exception class and Lumo frames. `docs/privacy_canary.sh` plants a unique token in
a notification, a note, a search and a voice transcript, then checks that the token appears in no log.

## Tracking risk

- **Sites you add as sources** run their own scripts in Lumo's hidden browser, as they would in Chrome. They see your IP and
  your signed-in session, and their trackers run. Lumo keeps that browser profile separate from Chrome; Forget clears its
  cookies and storage.
- **Google**: Gmail sign-in uses Google Play services, and Live voice (if on) uses Google's or OpenAI's realtime API.
- **Link previews** reveal your IP to the linked site when a note is opened. They are off when Settings › Link previews is off.
- **Nothing is shared with other apps.** Lumo has no SDK that tracks you across apps, and no advertising ID use.

## Cloud AI and OpenRouter zero data retention

- Off by default. You choose which sources may be sent (Calendar, Notes, Mail, Web messages and so on) and which providers.
  Lumo re-checks that choice just before each request.
- Before anything is sent, `SemanticPrivacyGuard` runs on the phone. It drops passwords and one-time codes. It masks card and
  account numbers, IDs, phone numbers, emails, booking codes and contact names with placeholders. Text it cannot check stays
  on the phone. Placeholders are filled back in only on the phone.
- Text requests go only through OpenRouter, with `provider: {zdr: true, data_collection: "deny"}`. OpenRouter then routes
  only to model endpoints that keep no prompts or outputs and do not train on them. Lumo checks the model against
  `openrouter.ai/api/v1/endpoints/zdr`. If no such endpoint exists, the request fails and the text stays on the phone. Lumo
  never falls back to a direct provider for text: a request to any other text endpoint (an old preset or custom URL) is
  blocked before it is sent.
- Your API keys are stored encrypted with the Android Keystore.

## What is on the phone

Notes, journal, the search index, synced source items, notification history and settings live in Lumo's app-private storage.
Uninstalling Lumo deletes them. Forgetting a source clears its sign-in. Captured items stay until you remove them; this is a
known gap, listed in the audit.
