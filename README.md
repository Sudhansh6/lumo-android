<p align="center"><img src="https://sudhansh6.github.io/assets/img/lumo/lumo-card.webp" alt="Lumo" width="480"></p>

# Lumo

A proactive AI assistant that becomes your Android phone's interface. One bar to search or ask, and a Home that shows
only what needs you right now.

**Project page and interactive demo: [sudhansh6.github.io/projects/lumo](https://sudhansh6.github.io/projects/lumo/)**

Phones still work the way they did before AI: a grid of separate apps, and getting one thing done often means opening
three of them and remembering the rest yourself. Lumo replaces the home screen with an assistant that knows your
context, notices what matters, and puts the right thing in front of you at the right moment. It is a base prototype
that runs every day on my own phone; many parts are still rough.

## What it does

- **One bar for everything.** Search and ask in one place, across apps, messages, mail, calendar, notes and the web.
  As you type, Lumo recognizes airports, places, dates, times, people, apps and amounts on the phone, so
  "flights sfo to portland next friday" already knows the route and the day.
- **A Home that changes with your day.** The next meeting, a message waiting on you, a package arriving, a return to
  drop off, the apps you usually open now. Everything else waits in the Notification Center.
- **Focuses.** One page for each part of life, like Work or an upcoming trip. A trip page gathers the boarding pass,
  the hotel, the plans and the messages about it from every app.
- **Notes that become context.** Double-press the side key and talk to save a voice note, or have a live voice
  conversation. Notes, chats, messages, mail, notifications and events all become context Lumo can search and reason
  over together.
- **Answers you can use.** An answer is a small card made for the question: a conversion, flights with prices you can
  change, a ride with the fare and one tap to book. Lumo never sends, pays or books by itself.
- **Any website can be a source.** Add a site, sign in once, and Lumo reads it in a hidden browser. A site it needs to
  query (flight prices, ride fares) gets a small read-only recipe, which Lumo repairs when the site changes.
- **Private by design.** Most of Lumo runs on the phone. Cloud AI is off until you choose which sources may use it,
  and every request is redacted on the phone first.

## How it works

Lumo is a small trusted **engine** (Kotlin) plus **skills** (data). The engine never names a site, an app or a flow;
everything flow-specific is a skill folder that Lumo itself can read, change and write from Ask, without a rebuild.
The rules are in [docs/RULES.md](docs/RULES.md).

```
 phone sources ──► items ──► skills (local match) ──► Home rows, Focus pages, Notification Center
 notifications, calendar, contacts, files, notes, Gmail, Notion, web sources

 the bar ──► on-phone entities ──► router ──► typed tool ──► card or Preview ──► Apply (you)
                                      └──────► agent (cloud, redacted) ──► tools, cards, skill edits
```

### Skills

Each flow is one folder, [`app/src/main/assets/skills/<id>/`](app/src/main/assets/skills), and every file in it is
optional. The formats are in [skills/README.md](app/src/main/assets/skills/README.md).

| File | What it is |
|---|---|
| `skill.json` | A Home rule: which items it matches, the questions a model answers about them, what Home shows, which Focus it fills |
| `read.json` | A read-only recipe: load a page, wait, run a sandboxed extract that returns JSON |
| `tool.json` | An Ask tool over that recipe: typed params, output checks, cache, messages and its card |
| `site.json` | What a web source needs from the one generic reader (user agent, sign-in, list to read, refresh) |
| `ride.json` | A ride service: app links, the fare page, and product names to compare across services |
| `prompt.md` | Instructions for the model |

Skill rules are matched on the phone. The nightly brain learns new ones from your patterns and marks them "Learned by
Lumo". You can also ask for a skill in plain words, and Ask shows the change as
a diff you apply.

### Ask

Typed text first goes through on-phone entity recognition (airports from OurAirports, contacts, apps, places, dates
and numbers). A router, one short model decision over the redacted text, then either runs one typed tool directly (flights, ride, directions, open app, call,
brightness, volume, phone status) or hands the request to the agent. The agent reads the phone through one generic
`phone_tool`, and Ask shows each tool it calls. Anything consequential (send, call, book, change a setting or a
skill) comes back as a Preview with an Apply button.

### Cards

Answers that need more than text are [OpenUI](docs/research/OPENUI.md) programs. They run in a sandboxed WebView
on OpenUI's lang-core, styled with Lumo's design tokens. A card's editable values (an airport, a date) rerun its tool on the
phone through `Query`, so changing a date reloads the prices without another model call. Past chats keep their cards.

### Sources

Phone sources come from Android APIs (notification listener, calendar, contacts, files). Gmail uses Google sign-in,
and Notion uses its API. Websites (WhatsApp Web, Uber, Ola, Instagram, Amazon, Hacker News…) are read by one generic
connector in a hidden WebView with its own cookie jar, configured only by each skill's `site.json`. Messages from web
sources also feed the Inbox. See [docs/CONNECTORS.md](docs/CONNECTORS.md).

### On-phone models

| Job | Model |
|---|---|
| Voice notes and speech | whisper.cpp (base, q5_1) through JNI |
| Search meaning, Focus matching | Universal Sentence Encoder (MediaPipe Text Embedder) |
| Notification meaning | A small classifier head over those embeddings; an optional EmbeddingGemma 2 second pass, downloaded once |

### Cloud AI

Cloud AI is optional and goes through OpenRouter with zero data retention. Settings › AI picks the models, and you
choose which sources may be sent. Before any request, `SemanticPrivacyGuard` runs on the phone. It drops passwords
and one-time codes, and masks names, phone numbers, emails, card and account numbers and booking codes with
placeholders. Live voice uses Gemini Live or OpenAI Realtime, each after its own consent. Lumo has no server, no
telemetry and no analytics. Every network destination is listed in [docs/SECURITY.md](docs/SECURITY.md).

## Build and run

Requirements: the Android SDK with JDK 17 (or Android Studio), and an arm64 phone on Android 10 or later.

```sh
./gradlew testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/*.apk
```

If the installed app's original signing key is unavailable, `./gradlew assemblePreview` builds **Lumo Preview**
(`com.sudhansh6.lumo.preview`) alongside it. Preview uses a dedicated local signing key at
`.local-signing/lumo-preview.p12` and `preview.properties` (`storePassword`, `keyPassword`, `keyAlias`). Keep both
files backed up together; the folder is ignored by Git. Subsequent Preview builds update that installation with
`adb install -r app/build/outputs/apk/preview/app-preview.apk`. It has its own notes, accounts and permissions;
the original Lumo data stays in the original app. Do not uninstall the original app to resolve a signing mismatch.

Then set Lumo as the default home app and grant notification access when asked. For cloud AI, add your own
OpenRouter key in Settings › AI. Optional permissions (calendar, microphone, accessibility for the side-key gesture,
display over other apps for web sources) and their `adb` shortcuts are in
[docs/setup/DEVICE.md](docs/setup/DEVICE.md). Gmail setup is in [docs/setup/gmail-oauth.md](docs/setup/gmail-oauth.md).

## Repository

| Path | What |
|---|---|
| `app/src/main/java/com/sudhansh6/lumo/` | The engine and UI (Kotlin, Jetpack Compose) |
| `app/src/main/assets/skills/` | Built-in skills, one folder per flow |
| `app/src/main/assets/connectors/` | The generic web reader scripts |
| `app/src/main/assets/genui/` | The card renderer (OpenUI shell, design tokens, icons) |
| `app/src/main/cpp/` | whisper.cpp JNI bridge |
| `docs/SPEC.md` | Every flow, open request and its status |
| `docs/tutorials/` | How to use each shipped flow |

## Status

Personal project, tested daily on a Samsung Galaxy S9. A few features, like the side-key shortcut, are Samsung-only.
The next step is to smooth the rough edges, then help Lumo write its own skills, so it learns new flows by itself.
Ideas and contributions are welcome. More about me and my other work: [sudhansh6.github.io](https://sudhansh6.github.io/).

## License

Lumo is licensed under the [Apache License 2.0](LICENSE). Bundled third-party files keep their own licences, next to
them in `app/src/main/assets/` (fonts under the SIL Open Font License, OpenUI lang-core and zod under MIT, the speech and
embedding models under their model licences, airports from OurAirports in the public domain).
