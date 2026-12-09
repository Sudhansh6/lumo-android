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
| D5 | Orders and returns | Order or return mail/page → row with status and return deadline → open the order | `assets/skills/` + Amazon reader | ? brand name fixed (R15 ✅); flow not verified on the phone |
| D6 | One tap to get there | A meeting with a place → ride row with fares → opens Uber/Lyft prefilled (person books) | ride skill, `RideQuotes` | ? |
| D7 | Ask, and get a card you can use | Ask a question → answer card with actions, tool calls visible, no cloud prompt for reads | `AskSession`, `Tools` | ⚠ ✅ 6 Dec no cloud prompt; tool steps shown and fed back to the model; Focus answers use the Focus items (R27 ✅) |
| D8 | Any app or website can be a source | Sources → Add → URL or app → Lumo learns to read it, showing live activity → items appear | `Connector*`, `connectors/*.js` | ⚠ works; live activity view done (R10); copy fixed (R14 ✅) · [tutorial](tutorials/sources.md) |
| D9 | Search everything, including voice notes | Type in the bar → apps first, then notes, transcripts, messages | `SearchRepository`, `IndexSearch` | ✅ 6 Dec recents capped at 5, cleared on Home; ? transcripts |
| D10 | Boarding pass when needed | Flight day → boarding pass row near departure → opens the pass | flight skill | ? |
| D11 | Everything for the trip in one place | Trip Focus → flights, stays, bookings, notes for the trip | trip skill, `FocusCollection` | ? |

## 2. Other flows

| # | Flow | Trigger → what shows → outcome | Status |
|---|---|---|---|
| F1 | Video note | From the capture sheet (and a visible button) → camera records with transcript → saved to the journal | ⚠ visible entry verified in R3 and website beat added in R25; recording/transcript not rechecked 9 Dec |
| F2 | Live voice | Talk to Lumo → it answers aloud; it never hears its own voice | ⚠ R36 loudspeaker mic gate implemented; still needs a real conversation test |
| F3 | Models | Settings → Models → one row per role (Ask, Home, transcription, live voice) → same configuration menu for every provider (key, model, test) | ✅ 9 Dec six job rows reachable on the installed phone; R4 provider configuration verification remains dated 7 Dec |
| F4 | Cloud AI set once | Settings → Cloud AI on, provider, which sources may be used → never asked again for reads; Preview → Apply only for consequential actions | ✅ 6 Dec (Work Focus question, no prompt) |
| F5 | Pull to close | Pull the Search/Ask sheet down from anywhere → Home | ✅ 6 Dec (Search and Ask) |
| F6 | Notifications and Controls | Top pull on Home → Notifications; Controls from the header | ✅ 6 Dec top pull only on Home |
| F7 | Notes | Swipe up from the bottom pill → the active Focus's notes; left/right switches Focus | ✅ 6 Dec (R11) |
| F8 | Dismiss | Swipe a Home row away, or ⋯ → Not now | ? R12 records the swipe implementation; dismissal persistence not rechecked 9 Dec |
| F9 | Routines | More → Routines → each says what it does and why; tap → Ask explains it and can turn it off | ✅ origin + plain description; tap → Ask explains, can turn off or remove with a diff |
| F10 | Phone status | Ask "how much storage / battery" → answer from the phone | ✅ 6 Dec via `phone_status` Tool |
| F11 | Back | Back closes Search in one press | ✅ 9 Dec one Back closes Search with its keyboard open (R16) |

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
| R10 | Ask can improve a source or flow and shows the diff | Skill/automation diffs with Apply/Undo; the same live activity view while a new source is learned. ⚠ Routines diff rows (Added/Removed/Turned off/Changed) + named Apply/Undo done; ✅ 7 Dec: live source-learning view — Sources shows each reading stage as it happens (Opening · Connected, waiting · Found N rows, scrolling · Read N rows, saving · Saved or why it stopped); verified on the phone with a WhatsApp sync. |
| R11 | Notes swipe shows the active Focus | Left/right switches Focus. ✅ Notes opens on the Home tab's Focus (its chats, kept pages; Work adds Glean work notes); sideways drag moves Journal ↔ each Focus in Home's order. |
| R12 | Swipe to dismiss Home rows | Today only ⋯ → Not now. ✅ drag past a third → slides out, "Not now"; tab swipe still works off-row. |
| R13 | Move flow-specific code into skills | WhatsApp, email, rides, storage branches → skills + generic Tools (one generic phone-read Tool). Ranking weights into Lumo-editable config. ✅ 7 Dec: Ask already reads through one generic `phone_tool`, and Home ranking comes from each skill's `priority`/`maxAge`. Search's weights (open/agent boost, ignore penalty, meaning share, per-source half-life) are now `UiConfig.searchRanking`, editable from Ask with `change_interface` and clamped. WhatsApp-only host/URL checks are now `sites.json` profile lookups (kind "messages": `messagesProfile`, `listUrlFor`), Ask's citation names come from the profile, and notification rules apply per app (muting one site no longer hides the rest). Preview fields and types are generic (`previewDirection`, `previewSender`, `listScope`, `PreviewDirection`, `ChatListScope`), stored under the original keys via `@SerialName`. Ride services, booking and quote links, product categories and ride-app packages are data in `assets/connectors/rides.json` (link templates with placeholders); `RideCompare`, `MomentActions`, `AskLocal`, `TypedCards`, `AskTravel`, `ContextBuilder` and the inbox read `Rides`. The unreachable Ask topic panel (`AskTopicActions`, `AskTopicRows`; nothing ever set it) is removed, and the evidence key `whatsapp` is now the kind `messages`, labelled from the site profile. ✅ Done: remaining branches are on the engine's three source kinds (notes, email, web messages), not sites or apps. |
| R14 | ✅ 6 Dec Add-website copy | Says "not banking or sign-in services", but only chatgpt.com is blocked. Make the copy match the rule. |
| R15 | ✅ 6 Dec Brand names in Notifications | Show "Amazon", not "return@amazon.com". |
| R16 | ✅ 6 Dec Back closes Search in one press | The keyboard takes the first Back; Search now closes with it, but not when Lumo hid the keyboard itself (a tap or drag on the results). Verified. |
| R17 | ✅ 7 Dec One colour scheme, light and dark | `LumoPalette` is one `LumoScheme` per mode (dark unchanged; light on a warm paper canvas with a darker green and yellow dot). Compose and Home's HTML both follow it: `lumo-tokens.css` is generated with a `:root[data-theme=light]` block, the shell reads `Lumo.theme()` and flips are pushed live. Settings › Display & search › Appearance: Follow phone, Light, Dark. The last hard-coded CSS overlays now mix `--label`. Verified on the phone: Home, Search and Settings in light; dark looks as before. The phone's own night mode is locked, so Follow phone was checked only in dark. |
| R18 | ✅ 7 Dec The Lumo dot points at what needs you | Each time Home opens with something in Needs you, the shared orb glides from the header to the first row's edge, rests, then fades (1.8 s; transform and opacity only; never with reduced motion; never takes taps). Shell `lumoPoint()`, called by GenerativeSurface when Home becomes visible. Checked with the real shell and CSS in headless Chrome; on the phone, Needs you was empty, so the live run is still to be seen. |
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
| R35 | ✅ 7 Dec Flights: departure date | When the cloud model looked up flights, only its text reached the screen, and it was told "No results" because the card's rows never reach it, so there was no date to change. A read that brings its own live card is now the answer, shown directly with no extra model round. Checked on the phone: SFO → LAS showed prices, the date chip opened the calendar, and picking Tue 22 Dec reloaded the prices. |
| R36 | ⚠ 7 Dec Live voice still echoes | On the S9 loudspeaker, call mode and the echo canceller still left enough of Lumo's voice for the provider to answer it. Now, while Lumo is audible on the loudspeaker plus 350 ms, the mic sends silence of the same length (`LiveEcho`); a wired, USB or Bluetooth headset keeps full duplex. Trade-off: on the loudspeaker you can't interrupt Lumo by talking; use stop. Needs your test: talk to Live on the loudspeaker and confirm it no longer answers itself. |
| R37 | ✅ 7 Dec Past chats lose Lumo's answers | Text answers were kept, but answers that were only a card (a checklist, flights) were dropped, so those chats reopened as questions only. The archive now keeps the card's OpenUI program, a reopened chat draws the card again, and Notes shows it as the card. Checked on the phone: a beach-day checklist reopened from Past chats with its card. Chats saved before the fix can't get their cards back. |
| R38 | ✅ 7 Dec One format for skills and recipes | Every flow is one folder, `assets/skills/<id>/`, with optional `skill.json` (Home rule), `read.json` (recipe), `tool.json` (Ask tool and card), `site.json`, `ride.json` and `prompt.md`; formats in `assets/skills/README.md`. `recipes/`, `connectors/sites.json`, `connectors/rides.json` and `assistant/skills/` are gone, and so is `Flights.kt`: flights is data, run by the generic `SkillTools`. On the phone: Home rows, Sources, and SFO→LAS prices with a date edit that reloaded them. |
| R39 | ✅ 7 Dec README like the website, more technical | README now has the website's story and features, then how it works: engine plus skill folders, Ask routing and tools, OpenUI cards, sources, on-phone models, cloud AI and privacy, build and setup, and a repository map. It links the project page (sudhansh6.github.io/projects/lumo) and the site. |
| R40 | Audit the project against the website and connected phone; fix padding and broken behavior at their shared owners | ⚠ 9 Dec first audit and shared layout/keyboard repairs verified on the S9 through a separate `.audit` install. Original app cannot be updated with this Mac's different signing key. Details and remaining checks below. |
| R41 | Use a new signing key; unblock testing without the old key | ✅ 9 Dec generated a dedicated local PKCS12 key and installed release-mode **Lumo Preview** (`com.sudhansh6.lumo.preview`, `1.0.55676-preview`) alongside the original. Key and signing properties stay in Git-ignored `.local-signing/`, owner-readable only. Preview has independent task identities, app data and optional permissions. Verified APK signature against the new key, installed and opened on the S9; Search gave `= 4` for `2+2`, and Back returned Home. Original app's version/update time unchanged. `testDebugUnitTest lintPreview assemblePreview` passed (1,012 tests, zero lint errors; existing warnings remain). Added explicit handling for a denied phone-state read in the mobile-data tile. Build/update instructions in README. |

### R40 — 9 Dec audit evidence

Read the public project page and its published demo bundle, README, rules, design/pattern guidance and tracker; traced the shell, native inputs, Home renderer, source/skill boundaries and existing tests. Inspected the installed `1.0.52176` on the Android 10 S9 at 360 dp. The interactive website was not exercised in a browser. This is a first audit, not a claim that every integration or every source line has been verified.

| Finding | Repair / evidence |
|---|---|
| Home's short action buttons consumed message width; a six-character cutoff decided whether a button moved below the text | Removed the cutoff and alternate markup. The shared Home row grid reserves a text column and puts the action beneath it. On the phone, production-rendered synthetic rows had 218 dp for text at 360 dp; a long title, 500+ character message and three-line action stayed within the viewport. Tap-to-expand showed the complete message without horizontal overflow. P11 in-place actions and P17 options remain. |
| Home reserved 88 dp and positioned its grabber and bar with separate fixed offsets | Derived the reservation, gesture zone, grabber and bar from the action-height token and `max(bottom system inset, resting margin)`. Home now shares the resting-margin token with DockedInput. Home's dock and light appearance checked on the phone. |
| Search never subscribed to the shared scroll-to-hide-keyboard helper, and its quick actions did not dismiss the input | Connected the list interaction source and cleared focus before each quick action. Phone: dragging results changed `mInputShown` true → false while Search stayed open; tapping Past chats with the keyboard up opened Chats with the keyboard hidden. |
| The existing visual fixture blocked bundled fonts along with external requests | Reused the production locked WebView and asset loader, with a fixture-only action bridge. Phone: Manrope loaded; measured wrapping used the real renderer and styles, without granting the audit app access to personal sources. |
| Fresh lint failed before any UI change could ship | Used BluetoothAdapter's connection-state constant for its API. Documented a narrow WrongConstant exception for AOSP's hidden capability 24 (partial connectivity); retained the existing fail-closed network policy and its tests. Final lint: zero errors, 82 warnings and 6 informational findings. |
| Some feature rows contradicted their own completed request rows | Corrected F1/F2/F3/F8/F11 above. Models and one-press Search Back are working UI, not currently broken flows. |

Validation: `testDebugUnitTest lintDebug assembleRelease` passed: **1,012 tests, zero failures/errors/skips**. Debug assembly also passed. Phone checks used the separate audit package because its signing certificate differs from the installed release; no uninstall or data migration of the original app was attempted. Screenshots were deleted after inspection. No messages, calls, bookings or payments were sent and no personal source grants were added.

Remaining: restore the original signing key to update the user's existing app; recheck live voice echo (R36), source repair/reply, orders, boarding passes and trip gathering with suitable test accounts/data. Search's zero-state heading can scroll out of view when the keyboard leaves a short viewport; this was observed and is not claimed fixed. The release build still emits R8 Kotlin-metadata warnings and dependency/API lint warnings; toolchain alignment needs a separate tested change. The engine/skills split is useful but R13 overstates completion: `HomeRenderer.skillRow` still explicitly branches on the orders/returns skill IDs. Large owners such as AskSession also exceed the repository's size guideline; no broad rewrite was made in this pass.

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
- **Quality.** Clean, non-duplicated architecture; functional end-to-end checks on the phone; good performance on older phones.
