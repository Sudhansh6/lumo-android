# Lumo rules

Read this before any change. It wins over every other doc. `docs/SPEC.md` is the one spec and tracker: flows, open requests, status.

## 1. Philosophy: a small engine, everything else is a skill Lumo can change

Lumo is a small trusted **engine** (Kotlin) plus **skills** (data and scripts) that Lumo itself can read, write and improve.

- **Engine (Kotlin, rebuilt by developers):** permissions, privacy guard, the Preview → Apply gate, storage and encryption, the sandboxed web reader, the skill engine, renderers, and typed **Tools** (primitives such as read phone status, read a page, open an app, call, ride). The engine knows nothing about WhatsApp, Amazon, Uber or flights.
- **Skills (assets + agent-written, changed by Lumo at run time):** everything flow-specific. A skill is a folder of data, `assets/skills/<id>/` (formats in `assets/skills/README.md`): when it applies (`match`/`ask`), what Home shows (`show`), which Focus it fills (`into`), how to read a site (`read.json`), the Ask tool and card that use it (`tool.json`), web source and ride settings, prompts, schedules (automations), ranking weights and theme tokens.
- **Test for every change:** "Could Lumo make this change itself, from Ask, without a rebuild?" If not, and the change is flow-specific, it is in the wrong layer. Move it into a skill.
- **Kotlin grows only for** a new kind of Item source (a new OS API), a new Tool primitive, or a new renderer primitive. Never for one site, one app or one flow. No `when (site)` / `if (pkg == …)` branches.
- **Skills are the examples.** When Lumo writes a new flow it first searches the existing skills and copies the closest one (WhatsApp is the reference for a messaging site, Amazon for orders, Google Flights for a recipe). It may look up the site or API on the web and inspect the page it reads. It keeps going until the flow works or it can say exactly what is missing.
- **Use the cheapest layer that can be right.** Validate source, normalize, deduplicate, check freshness, and run approved simple matchers locally first. Use the decision model for ambiguous classification and typed signals used by the ranker. Reserve the reasoning model for answering questions, learning what matters, proposing memories or automations, and authoring or repairing source readers and skills. A message arriving, a UI redraw, or an unread count is not itself a reasoning trigger. Choose the sequence per source; local-first is a cost preference, not a fixed pipeline order. Use only stages and triggers the runtime actually supports today.
- **Learn reusable filters, not fixed app flows.** Agent can propose a typed rule, bounded regex, or simple classifier for known evidence patterns. Preview it against positive and negative examples, apply only through the existing approval path, record why it exists, and keep Undo. Start with editable skills; treat explicit preferences and repeated intentional actions as evidence, not passive exposure.
- **Events with reconciliation.** Prefer supported, permissioned events when a source exposes them. Coalesce and deduplicate events, retain a bounded, backoff-aware scheduled read for missed changes, and refresh on relevant resume/sign-in events. Never claim a source offers a webhook or persistent live stream when it does not.
- **Visible work.** Ask shows every Tool Lumo calls and every skill it changes (a diff with Apply/Undo). Adding a source shows the same live activity while Lumo learns to read it.

## 2. What is and isn't possible

| Lumo can do itself (no rebuild) | Needs a developer (Kotlin) |
|---|---|
| Write or edit skills: Home rows, Focus membership, actions offered | A new kind of source (an OS API Lumo can't reach yet) |
| Write or repair a site reader or recipe (read-only, sandboxed) | A new Tool primitive or permission |
| Change ranking weights, theme (light/dark, accent), layout options | Changes to the privacy guard, encryption or the Apply gate |
| Schedule automations and keep memories | Anything that sends, pays or books without Preview → Apply |
| Read phone status and any typed Tool output | Running native code or reading another app's files |

Consequential actions (send, pay, book, change a source's data, delete) always show a Preview and wait for Apply. Reads never ask.

## 3. Work order: demo → spec → build → verify

1. **Demo first.** A flow starts as a beat in the website demo (`site-lumo/src/components/lumo/day.ts`). The demo is the spec of what the person sees.
2. **Spec row.** Add or update the flow in `docs/SPEC.md`: trigger → what shows → outcome, and its skill.
3. **Build** the smallest change that makes the phone match the demo, as a skill when possible.
4. **Verify on the phone** against the demo, then mark the row ✅ with the date. A flow is not done until it works on the device.
5. **Tutorial.** Each shipped flow gets a short entry in `docs/tutorials/` so people know it exists and how to use it.
6. **Track every request.** Every user request goes into `docs/SPEC.md` (Open requests) the moment it is made, and leaves only when verified on the phone. Work the list in order; don't drop items. Change an existing flow, row or doc rather than adding a new one; never start a second tracker.

## 4. Code

- **Minimal and elegant.** The smallest change that works. Delete what you replace in the same change. No shims, no parallel old/new paths, no "phase 2" scaffolding.
- **Clean abstractions.** One owner per concept (below). Extend the owner; don't add managers or registries. A new interface only when two real implementations exist.
- **Platform code is isolated.** Samsung-only code lives under `platform/samsung/` behind a small interface; Lumo runs on any Android 10+ phone without it.
- Kotlin + Compose, minSdk 29. Files under ~400 lines. Composables are pure UI; I/O and AI run off the main thread. Handle errors at boundaries with one log line (`LumoLog`), then degrade gracefully.
- **Tests guard contracts, not implementations.** A few focused tests per concept (skill engine, privacy redaction, provider request body, Tools argument mapping). No tests that pin lists, layouts or exact strings; no tests that block a reasonable change.
- **Git.** All work lives in this repo (`github.com/Sudhansh6/lumo-android`). Commit each verified change with a message that says what changed and why, and push. Never delete code or docs that aren't committed; recover old work from history (`git log -S`), not from copies.
- **Changelog.** Update `CHANGELOG.md` for every user-visible change before publishing. Group fixes by feature, describe what changed in plain language, and call out important limitations. Do not put private examples, account details, or unverified claims in release notes.
- **Hygiene.** Build, test and install after every change. No scratch copies or worktrees outside git; delete any at the end of a task.

## 5. Concepts (one owner each)

| Concept | What it is | Owner |
|---|---|---|
| Item | One normalized record (notification, mail, event, web message, note, device signal) | `ContextBuilder` |
| Source | Produces Items | listener, `EmailSync`, `CalendarSources`, `Connector*`, `NoteStore` |
| Skill | Validated JSON (+ reader scripts) deciding what shows and where | `SkillEngine`, `assets/skills/` |
| Tool | Typed primitive capability; the model sees the catalogue | `Tools` |
| Agent | The one assistant (Ask + scheduled runs); writes skills, memories, automations | `AskSession`, `Brain` |
| Collection | A Focus: scoped Home filled by skills' `into` and its sources | `FocusCollection` |
| Ranker | priority × freshness × attention; weights are skill data | `SkillEngine` |
| Privacy | Redact before egress; restore on the phone | `PrivacyPatterns`, `SemanticPrivacyGuard` |
| Provider | Model access per role (Ask, Home, transcription, live voice) | `AiProvider`, `AiRouter` |
| Memory | What Lumo knows about the person, editable | `MindFiles` |

## 6. Privacy

- Cloud AI is set up **once** in Settings (provider, key, which sources may be used). After that Ask never asks again for reads; it asks only before consequential actions.
- Redact names, numbers, emails, cards and codes on the phone before any request; restore them in the answer. Secrets and OTPs never leave.
- Automatic data (notifications, mail, web, calendar) goes only to zero-data-retention routes (OpenRouter `provider.zdr`, `data_collection: deny`). No such route → it stays on the phone.
- Never log prompts, responses, message text, keys or cookies. Tests, docs and screenshots use invented `[Test]` data only.

## 7. Design

Use [the visual system standard](design/LUMO_VISUAL_SYSTEM.md) and the shared tokens for any new or changed screen. Verify type roles, text-rail dividers, semantic groups, contrast, reduced motion, hit targets, and keyboard behavior before publishing.

- One scheme, from `docs/DESIGN_TOKENS.md` through `LumoTheme`: no hard-coded colours, sizes or durations. Light and dark both supported.
- Home answers "what needs me?" in about four rows. Every row can be dismissed (swipe or ⋯ → Not now). One primary action per row.
- Gestures: top pull on Home → Notifications/Controls; pull a sheet down → back to Home; bottom pill → Notes; side edges → system back.
- Check every visible change on the phone at 360 dp with long text.

## 8. Device rules (for agents driving the test phone)

- Read-only adb and driving Lumo itself are fine. Never drive other apps, change system settings, call, send or pay.
- Delete screenshots after viewing; never copy real messages into docs, tests or chats.
- Paid APIs: test sparingly.
