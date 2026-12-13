<p align="center"><img src="https://sudhansh6.github.io/assets/img/lumo/lumo-card.webp" alt="Lumo" width="480"></p>

# Lumo

A local-first Android launcher with an agent that helps decide what belongs on your home screen.

**[Interactive demo](https://sudhansh6.github.io/projects/lumo/)** · [Architecture](docs/ARCHITECTURE_MAP.md) · [Roadmap](docs/SPEC.md) · [Changelog](CHANGELOG.md)

Most launchers start with a grid of apps. Lumo starts with what might need your attention: an upcoming event, a message worth a look, or a shortcut for what you're about to do. The goal is to make those suggestions useful without making Home another inbox. Search and the app drawer are still there when you know what you want.

## What you can do today

- **See timely items on Home.** Lumo ranks eligible records from the sources you've enabled. A deliberate dismissal hides the current card; repeated dismissals can lower the priority of similar items. Scrolling isn't a vote.
- **Search or talk to the Agent.** One input handles local search and conversation. The Agent can show interactive cards and preview supported changes to rules. Saved conversations can be reopened in Chat or read from the Journal.
- **Create a Focus.** A fresh install starts with Home. Add a Focus for a trip, project, or part of your day to scope what you see and search. The Journal uses the same editor across Focus tabs.
- **Connect a source and act on a result.** Android notifications, supported mail and calendar accounts, Notion, and websites can feed local context. What Lumo can read or open depends on the source and permissions. For example, a supported card can open the original notification, start Maps with a destination, or prefill a ride for you to review.

Lumo is a working prototype, developed on a Samsung Galaxy S9. The demo also shows intended flows; it isn't a checklist of shipped integrations. The [acceptance tracker](docs/SPEC.md) distinguishes phone-verified, partial, and open flows.

## How it works

**One Mind, several interfaces.** Home and Focus show the results; Search and Chat, live voice, source setup, and background work can ask the same on-device Mind to do work. The background job record is separate from chat history, so opening a chat isn't what keeps a background job alive.

```text
Android events / scheduled source reads / user requests
         ↓
Normalize and scope to the source, permissions, and Focus
         ↓
Mind: local rules → classifier when useful → reasoning when needed
         ↓
Home or Focus card / chat answer / proposed change for review
```

This is the usual order, not a fixed pipeline. A routine refresh can run a validated reader and update Home without a paid model. A harder judgment, a new reader, or a broken rule may be worth reasoning about. Supported jobs use a packaged **Pi Durable** runtime for checkpoints and recovery; Android executes the actual effects. Pi doesn't decide what to wake for or what to show. Some clients still retain feature-specific routing.

**Skills are the changeable layer.** The Kotlin/Compose host owns permissions, privacy boundaries, storage, and typed actions. Skills define reusable matching rules, reader recipes, tool definitions, and card behavior. The Agent can propose supported changes in the app, and you can preview, apply, or undo them without rebuilding. Web readers run with scoped access; a card is not permission to send, book, or unlock. Those actions require a user decision.

**Local by default where supported.** Search, matching, and routine ranking run locally. Optional hosted models use configured provider and source permissions, with redaction applied before requests. Live voice has separate controls. See [privacy and network details](docs/SECURITY.md) for what can leave the device.

## Try it locally

You'll need JDK 17, the Android SDK (platform 34), and an arm64 device on Android 10 or later.

```sh
./gradlew :app:testReleaseUnitTest :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Set Lumo as your default home app and grant access only for the sources you want to use. If an existing install has a different signer, use a matching-signed build to preserve its data. See the [device setup guide](docs/setup/DEVICE.md) for the x86_64 debug emulator, optional permissions, and [Gmail setup](docs/setup/gmail-oauth.md).

## Contributing

A good first contribution is a reproducible failure, a missing handoff, or a skill that works on a second source. Start with the [project rules](docs/RULES.md) and [flow tracker](docs/SPEC.md). For a bug, include the build, Android version, steps, and expected versus actual behavior. Use synthetic records; don't include credentials, message history, or account data.

| If you're changing… | Start here |
| --- | --- |
| A skill, reader, or source behavior | [Skill format](app/src/main/assets/skills/README.md) and [connector guide](docs/CONNECTORS.md) |
| Mind, Android integration, or UI | [Code map and request traces](docs/ARCHITECTURE_MAP.md) |
| A day-to-day flow | [Test matrix](docs/test/DAY_TO_DAY.md) and [tutorials](docs/tutorials/) |

Prefer a reusable skill or primitive over an app-specific launcher branch. Add a focused test, note user-visible changes in the [changelog](CHANGELOG.md), and say which checks ran on the JVM, emulator, or a physical phone. A passing fixture isn't evidence that a live account behaves the same way.

## Where Lumo is headed

The next milestone is a single Mind that can learn how to use a source it has never seen, test and repair its reader without a new APK, and surface the right record with an exact, safe handoff. Its background work should learn from explicit corrections and deliberate actions, use verified source events where available, and leave an inspectable record of why it ran and what changed. General event subscription discovery, adaptive routing, and end-to-end authoring and repair for signed-in sites are still open. WhatsApp Web is one acceptance case, not a special path; the same design must work on unrelated sources. See the [workflow design and acceptance examples](docs/design/AGENT_WORKFLOW_SPEC.md).

## License

[Apache License 2.0](LICENSE). Bundled third-party assets retain their own licenses.
