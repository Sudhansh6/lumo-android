<p align="center"><img src="https://sudhansh6.github.io/assets/img/lumo/lumo-card.webp" alt="Lumo" width="480"></p>

# Lumo

An Android launcher built around a proactive agent. Search, ask, and see what needs your
attention without starting from a grid of apps.

**[Project page and interactive demo](https://sudhansh6.github.io/projects/lumo/)** · [Changelog](CHANGELOG.md) · [Agent workflow design](docs/design/AGENT_WORKFLOW_SPEC.md)

Lumo is a working prototype. The goal is **one Agent that maintains the launcher**, not separate assistants for chat,
sources, and notifications. Home is where its decisions show up, Agent is where you talk to it, and Mind is where you
can see what it knows and what rules it uses.

## What works today

- **One bar for Search and Agent.** Search local and connected items, or ask a question. Lumo recognizes places, dates,
  apps and other entities on the phone as you type. Some answers are interactive cards; changing a flight date can
  rerun the same tool without asking a model to interpret your request again.
- **Home, Focus, and Journal.** Home uses local context and rules to surface timely items. A fresh install starts with
  just Home. Add a Focus to scope what you see and search, and use the same Journal editor in each Focus.
- **Connected sources and useful handoffs.** Android sources, connected email, Notion, and supported websites feed
  local context. Coverage depends on permissions and what a provider exposes. Where supported, a card can open an
  exact notification or email, start Maps with a destination, or prefill a ride for you to review.
- **Editable rules and a visible Mind.** Agent can preview supported changes, such as a source's Home freshness or
  which actions it shows. You can apply or undo those edits. Mind shows the actual skill rules, learned routines and
  memory or skill-run receipts. A starter messaging skill separates freshness and importance from unread volume.
- **Local-first by default.** The phone handles search, matching, and much of the ranking. Cloud models are optional,
  permissioned by source, and redacted on the phone. Voice notes can be transcribed locally; live voice is separate.

## How it works

The Kotlin runtime provides the trusted parts: source access, local storage, permissions, typed tools, and UI. Built-in
skills supply reusable rules, reader recipes, prompts, and action definitions. Agent can inspect and propose edits to
supported parts of that system without an app update. Some connector and action support still lives in Kotlin.

### One backbone (in development)

The target architecture gives Agent one durable context across Home, Sources, notifications, Search and conversation.
Sources produce evidence through available events or scheduled checks. Agent can learn from explicit corrections and
deliberate actions, then propose changes to a shared set of skills, memories, and automations. It should be able to
replay a proposed change, explain the result, and undo it without changing source permissions.

```text
source events + scheduled checks → normalized evidence
                                      ↓
             Agent-configured workflow: local rules / classifier / reasoning
                                      ↓
                    rank or draft → Home, Focus, or user review

             Mind: skills, memories, automations, and run history
```

Stages are meant to be composable, not one fixed funnel. A local predicate can skip noise before classification;
another source might classify first. Reasoning is reserved for work that needs it, such as answering a question,
learning a preference, or repairing a reader. The goal is to inspect why a workflow ran, what it skipped, and what it
cost. **The general runtime for configurable stage order, wake triggers, and run traces is not shipped yet.** Web
WhatsApp is a test of that shared design, not a special-purpose workflow. The
[spec and hero flows](docs/design/AGENT_WORKFLOW_SPEC.md) describe how we'll test it.

### Skills, data, and actions

Built-in skills live in [`app/src/main/assets/skills/`](app/src/main/assets/skills). A skill can contain matching and
display rules (`skill.json`), a read-only recipe (`read.json`), a typed tool (`tool.json`), site or ride configuration
(`site.json`, `ride.json`), and model instructions (`prompt.md`). See the [skill format](app/src/main/assets/skills/README.md)
and [connector guide](docs/CONNECTORS.md).

Web readers use an isolated WebView session and only read what the approved source makes visible. A public page
doesn't imply account access. Some sites need manual sign-in or aren't readable at all. Home freshness controls don't
delete indexed history. An app handoff is not a completed action: external actions such as sending a message or
booking a ride require user confirmation. [OpenUI](docs/research/OPENUI.md) renders interactive answer cards in a
sandboxed WebView.

### Models and privacy

Settings groups text models into **Small**, **Reasoning**, and **Classifier** roles; **Voice** has separate controls.
Local models support semantic search, notification classification, and voice-note transcription. Optional cloud text
goes through OpenRouter endpoints that meet Lumo's zero-data-retention requirement. Live voice uses the selected
Gemini Live or OpenAI Realtime provider with separate consent. Lumo has no app server, telemetry, or analytics.
See the [privacy and network details](docs/SECURITY.md) and [project rules](docs/RULES.md).

## Build and run

Requirements: the Android SDK with JDK 17 (or Android Studio), and an arm64 phone on Android 10 or later.

```sh
./gradlew testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/*.apk
```

Then set Lumo as the default home app and grant notification access when asked. For cloud AI, add your own
OpenRouter key in Settings › AI. Optional permissions (calendar, microphone, log access for the Samsung Bixby shortcut,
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

Lumo is a personal prototype tested on a Samsung Galaxy S9. Device shortcuts and provider integrations vary.
See the [changelog](CHANGELOG.md) for recent changes and the [spec](docs/SPEC.md) for what's been verified and what's
still open. Ideas and contributions are welcome. More about the project: [sudhansh6.github.io](https://sudhansh6.github.io/).

## License

Lumo is licensed under the [Apache License 2.0](LICENSE). Bundled third-party files keep their own licences, next to
them in `app/src/main/assets/` (fonts under the SIL Open Font License, OpenUI lang-core and zod under MIT, the speech and
embedding models under their model licences, airports from OurAirports in the public domain).
