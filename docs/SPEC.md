# Lumo spec and tracker

The one place for what Lumo must do and what is still open. Rules are in `docs/RULES.md`. Every user request lands here the moment it is made and leaves only when it is verified on the phone. Git history keeps older trackers.

Status: ✅ verified on the phone (date) · ⚠ works partly · ❌ broken or missing · ? not checked since the last change.

## 1. Demo flows (acceptance tests)

The website demo (`site-lumo/src/components/lumo/day.ts`) is the spec of what the person sees. Each beat must work on the phone.

| # | Flow | Trigger → what shows → outcome | Owner | Status |
|---|---|---|---|---|
| D1 | Home shows only what matters now | Open Home → about four rows under "Needs you", "Apps for now", More → each row has one action; quiet when nothing needs you | `assets/skills/*`, `HomeComposed` | ✅ 6 Dec previews show the latest message (R6); empty sections hidden (R7) · [tutorial](tutorials/home.md) |
| D2 | Notes in a second | Double-press the side key → voice note records, live transcript → saved into today's journal; or swipe to live chat | `CaptureActivities`, `VoiceNoteSheet`, `SpeechTalkService` | ⚠ live voice hears itself (R1) |
| D3 | A Focus for each part of life | Tabs on Home (Work, a trip, …) → each Focus shows only its sources and kept items | skills' `into`, `FocusCollection` | ✅ 6 Dec (Work no longer shows old journals) |
| D4 | Reply without opening the app | A message arrives → Home row with the full message and Reply → inline reply sends after Preview → Apply | `reply.json`, `InboxReply` | ⚠ WhatsApp Web rows reach Home ✅ 6 Dec; latest message shown (R6 ✅) · [tutorial](tutorials/reply.md) |
| D5 | Orders and returns | Order or return mail/notification → row with status and return deadline → open the order | `assets/skills/` | ? brand name fixed (R15 ✅); no bundled parser for authenticated Amazon Your Orders |
| D6 | One tap to get there | A meeting with a place → ride row with fares → opens Uber/Lyft prefilled (person books) | ride skill, `RideQuotes` | ? |
| D7 | Ask, and get a card you can use | Ask a question → answer card with actions, tool calls visible, no cloud prompt for reads | `AskSession`, `Tools` | ⚠ ✅ 6 Dec no cloud prompt; tool steps shown and fed back to the model; Focus answers use the Focus items (R27 ✅) |
| D8 | Any app or website can be a source | Sources → Add → URL or app → Lumo learns to read it, showing live activity → items appear | `Connector*`, `connectors/*.js` | ⚠ works; live activity view done (R10); copy fixed (R14 ✅) · [tutorial](tutorials/sources.md) |
| D9 | Search everything, including voice notes | Type in the bar → apps first, then notes, transcripts, messages | `SearchRepository`, `IndexSearch` | ✅ 6 Dec recents capped at 5, cleared on Home; ? transcripts |
| D10 | Boarding pass when needed | Flight day → boarding pass row near departure → opens the pass | flight skill | ? |
| D11 | Everything for the trip in one place | Trip Focus → flights, stays, bookings, notes for the trip | trip skill, `FocusCollection` | ? |

## 2. Other flows

| # | Flow | Trigger → what shows → outcome | Status |
|---|---|---|---|
| F1 | Video note | From the capture sheet (and a visible button) → camera records with transcript → saved to the journal | ❌ only reachable by tapping above the voice sheet (R3); not in the website demo |
| F2 | Live voice | Talk to Lumo → it answers aloud; it never hears its own voice | ❌ echo (R1) — fix in build 90, verify |
| F3 | Models | Settings → Models → one row per role (Ask, Home, transcription, live voice) → same configuration menu for every provider (key, model, test) | ❌ (R4) |
| F4 | Cloud AI set once | Settings → Cloud AI on, provider, which sources may be used → never asked again for reads; Preview → Apply only for consequential actions | ✅ 6 Dec (Work Focus question, no prompt) |
| F5 | Pull to close | Pull the Search/Ask sheet down from anywhere → Home | ✅ 6 Dec (Search and Ask) |
| F6 | Notifications and Controls | Top pull on Home → Notifications; Controls from the header | ✅ 6 Dec top pull only on Home |
| F7 | Notes | Swipe up from the bottom pill → the active Focus's notes; left/right switches Focus | ✅ 6 Dec (R11) |
| F8 | Dismiss | Swipe a Home row away, or ⋯ → Not now | ❌ swipe missing (R12) |
| F9 | Routines | More → Routines → each says what it does and why; tap → Ask explains it and can turn it off | ✅ origin + plain description; tap → Ask explains, can turn off or remove with a diff |
| F10 | Phone status | Ask "how much storage / battery" → answer from the phone | ✅ 6 Dec via `phone_status` Tool |
| F11 | Back | Back closes Search in one press | ❌ takes three (R16) |

## 3. Surfaces: one home per feature

Each feature renders in one place; other surfaces only link to it.

| Feature | Owning surface | May link from |
|---|---|---|
| Proactive flows (rides, flights, orders, money, meeting prep) | Home "Needs you" | Ask shows the same card when asked |
| All notifications, history, reply, held | Notification Center | Home |
| Device state and controls | Controls | — |
| App cues ("Open in …", "Directions") | The item they belong to | — |
| Focus | Home scoped to the Focus | Home tabs |
| Journal, pages | Notes | Search ("New note: …"), Home recent pages |
| Find anything | Search (Home's bar "Search or ask") | — |
| Conversation, live voice | Ask / Live | Search's "Ask Lumo about …" row |
| Memories, skills, routines | Settings → Lumo's mind | Home More → Routines |
| Cloud AI, models, permissions | Settings | one-line "Turn on" links |
| Sources | Settings → Sources | — |

## 4. Open requests (work in this order)

| # | Request | Notes |
|---|---|---|
| R1 | Live voice hears and answers its own audio | Playback was `USAGE_MEDIA`, so the echo canceller had no reference. Now voice-communication audio in call mode on the loudspeaker; also covers sessions started from a voice note. Verify. |
| R2 | ✅ 6 Dec Cloud consent asked during queries | Every question the person sends may use cloud AI once it is on in Settings; the `direct`/`localOnly` draft split is gone. |
| R3 | ⚠ Video note entry lost | ✅ 6 Dec a Video pill sits beside Live on the voice-note sheet and switches to recording video (verified). Website beat done (R25). |
| R4 | ✅ 7 Dec Models page | Settings › AI › Models: one row per job (Ask, Ask harder, Home and background, Privacy checks, Voice notes, Live voice), each with its own model, a list to choose from and its effort. Every provider tab has the same menu (API key, Paste, Connection). Verified on the phone (329 OpenRouter models listed). |
| R5 | ✅ 6 Dec Home row overflow | A new message must be readable in full before replying: tap a row to expand the message with Reply inline. |
| R6 | ✅ 6 Dec Messy message previews | Show the latest message text only ("~Jordan: …"), not "3 unread messages · : ·". |
| R7 | ✅ 6 Dec Empty section headings | Hide "Opened recently" (and any section) when it has no rows. |
| R8 | Unexplained routines | Each routine shows its origin (built-in / made by Ask on date); tap → Ask explains and can turn it off or remove it. Remove the stray battery routine. ✅ origins stamped on save; built-ins read "Built in"; strays removed via Ask on the phone. |
| R9 | ⚠ Ask shows its tool calls | ✅ 6 Dec each phone_tool call is a step line, and its privacy-checked result goes back to the model (agent loop, ≤ 3 reads). ✅ 7 Dec: tap a step to open what that read found (the reply's first lines and up to eight result rows); tap again to fold it. Verified on the phone. |
| Contextual source actions | Public page with verified sign-in affordance → show public-only label and manual Log in without claiming account access. Confirmed authentication block remains distinct. Agent can preview the order or visibility of existing per-source buttons; Apply changes display only and Undo is reversible. S9 11 Dec: Amazon public-only status and manual Log in verified; no order access implied. |
| Agent-authored source workflows | Open: inspect, simulate, preview and save per-source ordering and safe wake triggers across local filters, typed decisions, bounded reasoning and ranking. See [acceptance criteria](design/AGENT_CONTEXT.md#tool-and-runtime-acceptance-criteria). The current starter skill is not a general workflow builder. |
| Notification thread and composer | The shared focused message composer stays above the keyboard, with preview and draft separated. WhatsApp Web still shows one message and opens the chat list; it does not send inline. Compose and transport regressions pass off-device; physical small-screen/IME verification and exact thread support remain open. |
| Contextual native app handoffs | Open: Agent discovers supported entry points, previews an app action, and surfaces it after verified departure or arrival. Lyft Bike scan route resolves on S9; screen landing and Agent-created rule are unverified. DOOR widget is available; exact screen link unverified, so label any fallback “Open DOOR.” [Acceptance](design/AGENT_WORKFLOW_SPEC.md#native-capability-verification). |
| Important new messages | Home excludes verified replied/stale revisions and honors user control. Editable skills and durable intentional signals decide what matters; group size, unread volume and passive scrolling are not importance. Keep Inbox and Search distinct. Foreground reader regression covers observed read and outgoing state; cold launches do not reuse a saved live-message frame. Ordering of delayed polls and live S9 acceptance remain open. |
| Lumo’s Mind overview | Settings → Lumo’s mind → Activity, Learning, and Skills; show actionable suggestions first, preserve editable memories/skills/rules, and present content-free history as Activity rather than files. Pi Durable USB test controls are debug-only. Test release on S9. Automatic reusable learning and authoring are tracked in Agent-authored source workflows. |
| Google accounts and synced calendars | Keep adding Gmail accounts via Android's account picker, verify the mailbox before linking, and never replace same-address IMAP. In Sources, distinguish Android Calendar permission, sync, and provider state, refresh on return, and keep per-account opt-in. S9 baseline has Calendar permission off; real Gmail consent remains unverified. |
| Analytics and diagnostics | Show measured cloud-call failures with the known-outcome denominator and show stops and interruptions separately; group recorded diagnostic errors without inferring an all-source failure rate. Verify both on S9. |
| Pi Durable on the phone | Package the exact harness in the single Lumo APK. Explicit local Chat or offline Voice health check uses the private Android runtime, with no companion or network, and recovers the same stored result after process restart. S9 proof pending. Full learned wake policy, provider routing, and agent-authored browser flows are separate acceptance cases. |
| Personalized Home sections | Treat default categories as starter skills; allow Lumo to preview, reorder, rename, create and retire context-scoped sections, with Apply/Undo. Keep trusted renderer primitives and actionable exact items; no content means no heading. A trip and a messaging workload must be expressible using the same tools, not hard-coded demo logic. |
| Shared web reader crash | WhatsApp and Amazon both showed “Reader crashed.” A detached WebView shadowed the runner’s own handler inside page-finished callbacks. Scope callbacks to the runner; keep per-site sign-in unchanged. ✅ 11 Dec S9 1.0.58078: WhatsApp read and saved fresh rows; Amazon read a generic page without a process crash. |
| R10 | Ask can improve a source or flow and shows the diff | Skill/automation diffs with Apply/Undo; the same live activity view while a new source is learned. ⚠ Routines diff rows (Added/Removed/Turned off/Changed) + named Apply/Undo done; ✅ 7 Dec: live source-learning view — Sources shows each reading stage as it happens (Opening · Connected, waiting · Found N rows, scrolling · Read N rows, saving · Saved or why it stopped); verified on the phone with a WhatsApp sync. |
| Notes-dismiss | Pulling down from Notes opens Control Center or Notifications | Notes open from Home → drag its labeled header down or tap Back to Home → return to the same launcher page. Home keeps its shade gesture; Android keeps the actual top edge. ✅ Verified 10 Dec on S9 build 1.0.58049: center-handle swipe and tap each returned to Home; Home still opened Notifications. |
| R11 | Notes swipe shows the active Focus | Left/right switches Focus. ✅ Notes opens on the current Focus (its chats and kept pages); sideways drag moves Journal ↔ each pinned Focus in Home's order. |
| R12 | Swipe to dismiss Home rows | Today only ⋯ → Not now. ✅ drag past a third → slides out, "Not now"; tab swipe still works off-row. |
| R13 | Move flow-specific code into skills | WhatsApp, email, rides, storage branches → skills + generic Tools (one generic phone-read Tool). Ranking weights into Lumo-editable config. ✅ 7 Dec: Ask already reads through one generic `phone_tool`, and Home ranking comes from each skill's `priority`/`maxAge`. Search's weights (open/agent boost, ignore penalty, meaning share, per-source half-life) are now `UiConfig.searchRanking`, editable from Ask with `change_interface` and clamped. WhatsApp-only host/URL checks are now `sites.json` profile lookups (kind "messages": `messagesProfile`, `listUrlFor`), Ask's citation names come from the profile, and notification rules apply per app (muting one site no longer hides the rest). Preview fields and types are generic (`previewDirection`, `previewSender`, `listScope`, `PreviewDirection`, `ChatListScope`), stored under the original keys via `@SerialName`. Ride services, booking and quote links, product categories and ride-app packages are data in `assets/connectors/rides.json` (link templates with placeholders); `RideCompare`, `MomentActions`, `AskLocal`, `TypedCards`, `AskTravel`, `ContextBuilder` and the inbox read `Rides`. The unreachable Ask topic panel (`AskTopicActions`, `AskTopicRows`; nothing ever set it) is removed, and the evidence key `whatsapp` is now the kind `messages`, labelled from the site profile. ✅ Done: remaining branches are on the engine's three source kinds (notes, email, web messages), not sites or apps. |
| R14 | ✅ 6 Dec Add-website copy | Says "not banking or sign-in services", but only chatgpt.com is blocked. Make the copy match the rule. |
| R15 | ✅ 6 Dec Brand names in Notifications | Show "Amazon", not "return@amazon.com". |
| R16 | ✅ 6 Dec Back closes Search in one press | The keyboard takes the first Back; Search now closes with it, but not when Lumo hid the keyboard itself (a tap or drag on the results). Verified. |
| R17 | ✅ 7 Dec One colour scheme, light and dark | `LumoPalette` is one `LumoScheme` per mode (dark unchanged; light on a warm paper canvas with a darker green and yellow dot). Compose and Home's HTML both follow it: `lumo-tokens.css` is generated with a `:root[data-theme=light]` block, the shell reads `Lumo.theme()` and flips are pushed live. Settings › Display & search › Appearance: Follow phone, Light, Dark. The last hard-coded CSS overlays now mix `--label`. Verified on the phone: Home, Search and Settings in light; dark looks as before. The phone's own night mode is locked, so Follow phone was checked only in dark. |
| R18 | Contextual Lumo light | Idle Home keeps a quiet avatar. When an existing Needs you section has an actionable item, a thin amber light washes the upper edge of the section; no icon or flying marker, no fake urgency, no additional model call. Reduced-motion remains static. |
| R19 | Ask chats filed into a Focus | ✅ a chat asked from a Focus tab is filed in that Focus (Home and Notes); verified on Grand Canyon trip. |
| R20 | ✅ 7 Dec Samsung-only code under `platform/samsung/` | `KeyWatcherService`, `BixbyGestureDetector`, `SamsungCamera` and the new `SamsungFingerprintGesture` (split out of `ShellAccessibilityService`) plus their tests live in `platform/samsung/`. They keep the `com.sudhansh6.lumo` package so manifest component names, and the grants tied to them, don't change. `BannerSettings` is generic and stays. Verified the side-key service still runs. |
| R21 | Security answer | ✅ 7 Dec: [SECURITY.md](SECURITY.md) — every network destination and what reaches it, no telemetry, tracking risks (added sites, Google, link previews), OpenRouter ZDR routing that fails closed. Checked against the code (hosts grep, `CloudConsent` text gate). |
| R22 | OpenUI in Ask | ✅ 7 Dec answer in [research/OPENUI.md](research/OPENUI.md): cards show lists (verified on the phone) but cannot tick or save yet; hero cases ranked; smallest to-do path is a Check component, then a note checklist block, then a previewed "Save as note". Tutorial: [tutorials/ask-cards.md](tutorials/ask-cards.md). Open: the Google Flights read returned nothing for SFO → LAS on 7 Dec. |
| R23 | Tutorials | ✅ 7 Dec [tutorials/](tutorials/README.md): one page each for D1–D4 and D6–D9. D5, D10 and D11 wait for a phone check. |
| R24 | ✅ 7 Dec Public release | Public at github.com/Sudhansh6/lumo-android under Apache-2.0, published as one fresh commit so old commits with personal details are not in its history. The audit found no keys or tokens, no screenshots, and only placeholder emails; a contact's name, a hotel stay, the device serial and home paths were removed first. |
| R25 | Website | ✅ 7 Dec committed in `~/workspace/site-lumo` (branch `lumo-project`, not pushed: pushing publishes the site): the demo follows the site's light/dark theme, and the voice-note sheet shows Live and Video with the caption naming both. Checked in headless Chrome in both themes. |
| R26 | ✅ 7 Dec Remove source-grepping tests | 45 tests that asserted on one Kotlin file's text are gone (4 files deleted, 19 trimmed); their behaviour asserts stay. Kept: whole-tree lint guards (logging privacy, no demo data, no placeholder copy, cursor and keyboard-inset policy, Gemini egress) and asset tests (CSS, JS, JSON). |
| R27 | Ask in a Focus answers from the Focus | Give the model the Focus's items (privacy-checked) instead of a keyword search that finds nothing.  ✅ a search inside a Focus also returns every privacy-checked Focus item with dates; "what do I have for this trip" answered from them. |
| R28 | ✅ 6 Dec Whisper writes noise as words | Background noise came out as "*munt* *munt*"; sound tags (`*…*`, `[…]`, `(…)`, ♪) are now dropped from every transcript. User to confirm on the next noisy note. |
| R30 | ✅ 6 Dec Sources say "Waiting for login" | A source that needs the person to log in says so (web and email), with a Log in button; the reader spots login pages by address and Log in buttons, not only password fields. Verified on Instagram. |
| R31 | ✅ 7 Dec Search finds Settings pages | Sources, AI models, Privacy, Voice, Phone and Display & search are results that open that page; the keyboard closes when a result opens. Also fixed: results that arrived after the debounce were scrolled out of view (the list kept "Web" anchored), so Search showed no hits at all. Verified "sources" → Sources, "gemini" → AI models. |
| R32 | Ask answers are a wall of text | Lead sentence, short paragraphs, "- " bullets for 3+ items; Ask renders bullets with a hanging indent and **bold**. ✅ |
| R33 | ✅ 7 Dec Home cold start | Checked: after a plain restart the cached Home shows within 1.5 s and nothing shifts. Only the first launch after an install is blank until the first build (~5 s), because the display cache deliberately never crosses a build. Tap automation now waits for a stable screen. |
| R34 | ✅ 7 Dec Brain re-learns near-duplicate routines | A newly learned skill with the same apps, senders and Home section as one Lumo already learned now updates it; duplicates in one run collapse. Never merges user-made, built-in, Focus or app-less skills. `LearnedSkillsTest`; not yet seen live (needs a Brain run that repeats itself). |
| R29 | ✅ 6 Dec Swipe between Home tabs | Swipe left/right on Home moves to the next/previous tab (Home, then each Focus); sideways-scrolling rows keep their own swipe. Verified Home → Work → Grand Canyon trip → Work. |
| Focus swipe symmetry | A plain button on one page must not block the reverse swipe at the same height. A tap still opens the button; real scroll rows, editors, and dismissible cards keep their gestures. Gesture distances scale with viewport width. ✅ 11 Dec S9 1.0.58078: both directions at two identical start lanes; browser replay passed four widths. |
| Focus swipe follow-through | Drag in the content gutter → adjacent page follows the finger while tabs stay fixed; release lands once without waiting on source reads. Cards, vertical scrolling and nested rows keep their gestures. ✅ S9 10 Dec, 1.0.58066: same 220 px drag moved ~220 px instead of ~52 px; Home ↔ Work both landed. |
| R35 | ✅ 7 Dec Flights: departure date | When the cloud model looked up flights, only its text reached the screen, and it was told "No results" because the card's rows never reach it, so there was no date to change. A read that brings its own live card is now the answer, shown directly with no extra model round. Checked on the phone: SFO → LAS showed prices, the date chip opened the calendar, and picking Tue 22 Dec reloaded the prices. |
| R36 | ⚠ 7 Dec Live voice still echoes | On the S9 loudspeaker, call mode and the echo canceller still left enough of Lumo's voice for the provider to answer it. Now, while Lumo is audible on the loudspeaker plus 350 ms, the mic sends silence of the same length (`LiveEcho`); a wired, USB or Bluetooth headset keeps full duplex. Trade-off: on the loudspeaker you can't interrupt Lumo by talking; use stop. Needs your test: talk to Live on the loudspeaker and confirm it no longer answers itself. |
| R37 | ✅ 7 Dec Past chats lose Lumo's answers | Text answers were kept, but answers that were only a card (a checklist, flights) were dropped, so those chats reopened as questions only. The archive now keeps the card's OpenUI program, a reopened chat draws the card again, and Notes shows it as the card. Checked on the phone: a beach-day checklist reopened from Past chats with its card. Chats saved before the fix can't get their cards back. |
| R38 | ✅ 7 Dec One format for skills and recipes | Every flow is one folder, `assets/skills/<id>/`, with optional `skill.json` (Home rule), `read.json` (recipe), `tool.json` (Ask tool and card), `site.json`, `ride.json` and `prompt.md`; formats in `assets/skills/README.md`. `recipes/`, `connectors/sites.json`, `connectors/rides.json` and `assistant/skills/` are gone, and so is `Flights.kt`: flights is data, run by the generic `SkillTools`. On the phone: Home rows, Sources, and SFO→LAS prices with a date edit that reloaded them. |
| R39 | ✅ 7 Dec README like the website, more technical | README now has the website's story and features, then how it works: engine plus skill folders, Ask routing and tools, OpenUI cards, sources, on-phone models, cloud AI and privacy, build and setup, and a repository map. It links the project page (sudhansh6.github.io/projects/lumo) and the site. |
| R40 | Search from a Focus stays in that Focus | Open the bar in a trip Focus. A booking with the same search terms in a different trip must not appear. **Search everywhere** can find both; **Back to Focus** narrows again. Ask still uses the selected Focus. Pending emulator and S9 verification. |
| R41 | Commute card earns a place on Home | First test a manual **Bike to work** card against the current Lyft flow. Verify the deepest supported native handoff on the S9. Only then test suggestions on office departures and control cases (errands, weekends, evenings); silence when the destination is unclear. A cab opens for review, never books itself. |
| R42 | Returns make a useful proactive Home | Find the real deadline and the drop-off instructions on demand before surfacing a return proactively. Link to the source and never guess a missing deadline. |
| R43 | A trip Focus changes from departure to arrival | Give the same Focus distinct departure and arrival cards tied to its own records, including a booking that does not use the Focus name. Use fake records on emulators; verify real connectors separately. |

| R44 | Stale notifications still appear on Home | Expire native and web notification suggestions from original post time (48h default, Agent-editable). Keep Inbox/Search untouched and don't restore expired cached cards. Relative-date rules stop at the original evidence’s local midnight. Implemented; S9 verification pending. |
| R45 | Agent is the launcher maintainer, not a collection of prompts | Approved chat edits set revisioned desired state. Source events and restart resume the same maintenance work; Home uses the same revision without waiting for a model. First slice: Home freshness. Full acceptance: Agent authors, verifies and later repairs an unseen source and exact native binding without rewriting the APK. [Plan and replay](design/LAUNCHER_AGENT.md). |

| R46 | Per-source freshness and exact actions | Request a TTL for one named app, account or website. Preview → Apply should affect only that source. Tap Directions, the exact notification/reply, or a ride review with its destination filled. Missing provider support must be labeled; no background app takeover, sends or bookings. [Day replay and phone checklist](test/DAY_TO_DAY.md). S9 verification pending. |
| R47 | Agent authors a read-only source reader | Choose an already enabled website. Agent previews a bounded record mapping and optional backup, Apply schedules the existing reader; Home/Search can open the scoped record. A known layout change can use the approved backup without a second chat. Generating an unseen replacement and arbitrary app bindings remain open. |
| R48 | Home is the only default Focus | A new install shows Home alone and a visible Add Focus control. No default Work scope or company-specific Notion lookup; an update preserves existing scope data. |
| R49 | Focus swipe, add and Settings work on a small screen | Focus content follows the finger with stationary controls and no snap-back while the next scope loads. Verified on S9: swipes switch both directions from Home content (not cards or the bottom dock), Add Focus works, Settings opens without the keyboard, and all four shortcuts stay above it. Smoothness under real load has not been measured. [S9 visual checks](test/LAUNCHER_VISUAL_QA.md). |
| R50 | Three text models, with voice separate | Verified on S9: Small handles everyday and low-effort background text; Reasoning handles deeper work; Classifier handles structured decisions. A provider connection does not pick more text models. Local transcription and live voice settings are separate. Existing OpenRouter stayed connected across the update. |
| R51 | ✅ Exact native Maps and Uber handoff from Agent | S9: Agent's Directions button opened Maps with Ferry Building as the destination. Agent accepted the public Ferry Building pickup locally and its Uber row opened the provider with Golden Gate Park visible. No navigation started or ride was requested. Paid fare and connected-source flows were not tested. |
| R52 | Agent fills the screen on submit | Search remains a drawer. Send opens a full-page Agent thread, hides the launcher clock and controls, dismisses the keyboard, and keeps replies and action rows scrollable. Back returns to the launcher. Protected phone/route turns keep screenshot protection. |

See [hero demo acceptance tests](design/HERO_DEMOS.md) for device-specific checks.

## 5. Standing requirements

Condensed from every earlier request (147 items, 19 Nov – 6 Dec). New work must keep these true.

- **Shell.** Lumo is the Android home: context-first, native-feeling, fast on the S9. Native app drawer and apps stay reachable. No placeholder copy or mock data anywhere.
- **Home.** Built from skills and triggers, never empty, never placeholder; action-needed items first; one clock; live data (fares, prices) only from Tool results with source and time.
- **Focus.** A Focus gathers from its sources and kept items, never by matching its name.
- **Search.** One bar, "Search or ask"; apps first with icons, then content by words and meaning; recent searches (5); no keyboard jump or clipping; Lumo can search the same index.
- **Ask.** One agent; configurable providers per role with backoff on limits; answers stream; generative cards with app handoffs (the person taps; Lumo never drives another app on its own).
- **Notes.** Freeform journal with pages and nested pages; voice and video blocks play, show transcript, delete with the file; date recognition and month navigation; Notion import keeps hierarchy.
- **Capture.** Side-key shortcuts (Samsung), voice and video notes, on-device live transcription (whisper.cpp) with cloud transcription optional; vocabulary improves over time.
- **Notifications.** Lumo's own Notification Center and banners; classified before surfacing; no duplicates.
- **Controls.** Lumo's own Control Center, editable in plain language, one component library.
- **Sources.** Phone notifications, mail, calendar, Notion, any website or app through a sandboxed reader; event-driven sync; only accounts the person chose.
- **Privacy.** Redact on the phone before egress; zero-data-retention routes for automatic data; secrets never leave; consent once in Settings.
- **Memory.** Lumo's memories, skills and files are visible and editable in Settings; it learns skills from use.
- **Design.** One coherent, polished design language (tokens), One UI-friendly, calm motion, every screen reviewed on the phone.
- **Quality.** Clean, non-duplicated architecture and good performance on older phones. Build and install each fix on the S9 as soon as a matching-signed in-place update is ready. Verify the actual phone result; don't clear data or add a second installation to work around signing.
