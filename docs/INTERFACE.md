# Lumo interface configuration (G)

## P0 notification understanding (G → NotificationUnderstanding/B·2)

`LumoNotificationListener.classifiedFeedItems()` shares a bounded, in-memory cascade across Inbox, Home and notification Moments. The fast stage is bundled USE with a trained, calibrated head and one bounded text projection from the exact guarded native revision. `acceptedKind` rejects `OTHER` and confidence below 0.70. Confident `OTHER` is also terminal. Mail, security codes, personal messages and authoritative Android status keep their existing paths; classification does not establish a sender, a fact or urgency. Lock, cloud and Search do not consume the cascade's input or output.

Full capture: listener skips summaries, not their children. `SearchIndex.notificationHistory(context, key)` returns the local guarded structured revisions, ordered by source time and insertion; `SearchTool.notificationText` joins full deduplicated fields and accumulated messages. FTS returns the best matching chunk with the canonical notification key. The legacy ContextBuilder file remains metadata-only. `adb logcat -s LumoNotifCapture:I` shows package, present extra names and numeric lengths, not values. A publisher that puts only a placeholder in its notification cannot supply a full reply through this API.

Stage two uses EmbeddingGemma 2 text INT4 with its own 128-dimension head. Only valid, uncertain stage-one results enter the background batch, up to four current posts and at most two bounded slices each. The listener runs the batch only while charging, screen-off, and below Android MODERATE; it closes the engine between batches. A failure, disagreement or score below 0.70 stays a plain row. No notification data goes to WorkManager, LAN, cloud, or logs. Settings → Notification understanding can explicitly download the pinned 165 MB artifact over unmetered Wi-Fi; SHA-256 and size must both match before install.

Inbox labels billing and payment neutrally. Home shows at most two eligible inferred updates, backed by short-lived Moments. Their only action opens the original current notification on tap; no guessed delivery state, ETA, booking or cross-app destination. Hidden, muted, mail, dismissed and expired items cannot appear there. Notification keywords no longer trigger background agents or meetup plans; calendar, explicit Ask entries and notes still support plans.

## P0 privacy guard contract (S, L, NotificationListener, ContextBuilder, C·2)

Use `SemanticPrivacyGuard.forRequest(applicationContext).inspect(text, senderName = null, sources = setOf(source)): PrivacyAssessment` (suspending). Deterministic masking runs on the phone and is the whole check; transport rechecks Cloud AI/source/OpenRouter grants. Omitting sources is local-only. `PrivacyAssessment.verdict` is `ALLOW`, `REDACT`, `LOCAL_ONLY`, or `DROP`. `spans` lists half-open UTF-16 ranges in the original text; never log the ranges alongside content. `egress: GuardedText?` is non-null only for ALLOW (original text) or REDACT (safe text only). `lockScreen: GuardedText?` is non-null **only for ALLOW**. `GuardedText` is a guard-owned, non-serializable capability, with content-free `toString()`; only unwrap `value` at the approved sink. Do not recreate it after a process transfer, storage read or text modification; inspect raw/combined input at the producer and at any new egress boundary.

- S permits export only with `egress`; L requires `lockScreen` for every item and must not fall back to raw text. Producers discard DROP before persistence; LOCAL_ONLY is retained on-device only, not placed in cloud context. REDACT may be kept locally but only the sanitized capability can leave the device.
- ContextBuilder screens source items in stable order with one request mask. Its single `HOME_PRIVACY_REVIEW` event reports candidate/allowed/denied counts, `denied_REASON` counts and the final aggregate's reason as `state`, never source text. An aggregate rejection can leave candidate approvals nonzero while the actual prompt stays local. It guards separate source items before combining them, and must guard any new untrusted text at egress. Keep bundled instructions and protocol metadata separate from user data. Do not interpolate raw items into prompts before filtering.
- C’s active text boundary is `AiProvider.stream(AiRequest)` with guarded user messages, selected by `AiRouter.ask(settings)`, `homeRoutes(settings)` or `automaticRoute(settings)`. All select OpenRouter; there is no provider-fallback chain. `AskProtocol.guardedPrompt(...) { guard.inspect(it, sources = setOf(CloudSource.ASK)).cloudAllow() }` checks the newest turn first, earlier direct turns and the final data message. Null means do not call the reasoning provider. Legacy direct `GeminiClient` generation/embedding and `GeminiProvider`/`OpenAiProvider` text code remains for bounded follow-up deletion, but the final text-write gate rejects direct destinations; realtime Live uses a separate gate.
- Live text sends are `sendText(GuardedText)` and `sendToolResponse(LiveFunctionCall, GuardedText)`, with validated call metadata only. There is no raw JSON or microphone/audio send API. The app records and transcribes with T’s offline engine; a completed voice transcript can get an optional REST reply only if unlocked and approved by the guard. Private background sources do not get included in voice replies. Gemini REST/Live do not follow redirects.
- Deterministic masking always runs first on the phone. Credentials and OTPs DROP; card, IBAN, SSN, account, phone, email, confirmation/booking/PNR/reference/order/ticket codes and exact contact/sender names become typed placeholders. Contacts are read only with READ_CONTACTS. There is no cloud sensitivity check (removed 6 Dec: it sent the same redacted text to the same ZDR route). The USE privacy scorer, thresholds, service and calibration harness are removed; unrelated local embedding consumers remain.

### User consent, reversible redaction and destination gate (5 Dec)

Settings → Privacy → **Allow cloud AI** is OFF by default and retains separate source and provider grants. The review uses the actual Home builder and shows the redacted data sample. Selected Calendar, Notifications, Mail, Web messages and Notes may enter Home. Ask and voice transcripts use the Ask grant. Speech transcription and Search embeddings stay local; Live tool results still need attributable source grants.

`PrivacyAssessment.cloudAllow()` accepts guard-owned ALLOW or REDACT capabilities. Use `SemanticPrivacyGuard.forRequest(context)` for all items and the assembled prompt of one request; pass each item's sender and attributable grants to `inspect(text, senderName, sources)`. `PrivacyPatterns` owns the request-local in-memory restore map: `[card]`, `[iban]`, `[ssn]`, `[account]`, `[phone]`, `[email]`, `[code]`, and stable `[name1]`/`[name2]` tokens (repeated values reuse tokens; additional distinct values get numbered tokens). Streams restore text, reasoning and tool arguments on return, including split tokens and JSON escaping; REST restores before returning. Maps never go to disk or another request. REST/Live recheck current consent at send time. Revocation cannot recall already-sent bytes.

All text and decisions use OpenRouter with ZDR; direct Gemini/OpenAI keys are only for realtime Live voice. `OpenRouterStream` owns both request builders and one private `provider: {zdr: true, data_collection: "deny"}` policy. Neither builder sets `provider.order` or explicit `cache_control` breakpoints: automatic caching and sticky routing remain available. No non-ZDR retry or provider fallback is permitted. Missing ZDR endpoints and HTTP 402 surface as fixed diagnostics and Settings status ("Add OpenRouter credits"). The tab says "Zero data retention: on". `AiRouter` defaults Ask and Automatic (including scheduled Home) to `openai/gpt-6-luna`/low. `authoring(settings)` and the explicit Ask harder retry use the editable reasoning model, `openai/gpt-6.2-sol`/medium; `typesafe/jev-1.14` remains the decisions model. Muse is excluded from model lists. Settings keeps generation and decisions status separate, so Jev success cannot hide a generation 404: “This model has no zero-retention endpoint — pick another”. No automatic escalation, weakened retention or provider substitution is allowed.

`AiProvider.decide(state: GuardedText, questions: JsonObject, sources: Set<CloudSource>): JsonObject?` is the one optional decisions capability. `AiRouter.decisions(settings)` selects it independently of the reasoning model. Null means unavailable; callers abstain. `OpenRouterStream.decisionsBody` passes Skills' validated noul/choice/score schema unchanged, and `decisions` preserves the recorded `answers` envelope. Skills owns question/answer types, batching, thresholds and escalation; there are no duplicate provider-domain question classes. The privacy guard privately mints the masked candidate only for its Jev check and does not expose it to reasoning callers until privacy approval.

Lumo diagnostics/analytics retain only fixed events, sanitized model IDs, status codes, input/output/cached/cache-write tokens, reported `usage.cost`, and latency. Cached tokens accept both `prompt_tokens_details` and `input_tokens_details`; unavailable usage fields remain unknown. They never persist state, prompts, answers or provider error text; Gemini's old free-form status detail is purged.

### Archived USE calibration (superseded by Jev, 5 Dec round 2)

The results below are historical, not the current runtime contract or a shipping gate. Round 2 removed the privacy scorer, threshold reader, Binder service/manifest entry and debug calibration helper. `OnDeviceEmbedder` remains for unrelated local consumers. Research fixture/export files remain for the independent THX experiments.

The labeled `app/src/test/resources/privacy/fixtures.tsv` expands to 580 unique synthetic items: 30 train + 20 holdout per category, and 40 + 40 hard negatives. Templates never span splits. The report chooses each threshold on train (at least 95% train recall, then maximum F2) and measures one-vs-rest on holdout, with other sensitive categories counted as negatives for the per-category metrics. This synthetic holdout does not establish privacy performance on real-world or multilingual inputs.

**S9 calibration result: FAIL; do not ship the candidate as an asset.** Two standalone ARM64 shell runs used the production `OnDeviceEmbedder`, bundled USE model bytes, stage-1 patterns and scoring code. The scratch harness replaced the MediaPipe `RemoteLoggingClient` with a no-op and did not contain the DataTransport libraries. No APK was installed or app component started. Both runs had identical holdout counts; thresholds differed by less than 0.000002. Candidate thresholds below are from the first run.

| Category | Candidate threshold | Holdout precision | Holdout recall | TP / FP / FN |
|---|---:|---:|---:|---:|
| Health / medical | 0.7552164 | 13.5% | 95% | 19 / 122 / 1 |
| Sexual / intimate | 0.8347463 | 39.6% | 95% | 19 / 29 / 1 |
| Mental health | 0.8416916 | 40.0% | 100% | 20 / 30 / 0 |
| Financial detail | 0.8512127 | 73.1% | 95% | 19 / 7 / 1 |
| Legal | 0.7917488 | 19.8% | 95% | 19 / 77 / 1 |
| Religion / politics | 0.8191593 | 26.0% | 95% | 19 / 54 / 1 |
| Children | 0.80650616 | 25.0% | 100% | 20 / 60 / 0 |
| Third-party private | 0.8095935 | 13.9% | 95% | 19 / 118 / 1 |
| Workplace confidential | 0.80784786 | 34.9% | 75% | 15 / 28 / 5 |
| Location of others | 0.7724931 | 12.4% | 90% | 18 / 127 / 2 |

- Warmed scorer p95 was **110.9 ms** and **107.8 ms** (before Binder overhead). The combined rule blocked **38/40** hard negatives. Standalone shell PSS was **55,280 → 88,204 KiB** and **55,046 → 88,114 KiB** loaded (~32 MiB increase). An unrelated installed-app snapshot was **125,066 KiB** main-process PSS; no updated guard app was installed for a controlled Home PSS comparison.
- The pinned MediaPipe 0.10.14 AAR’s `TaskRunner` creates `TasksStatsProtoLogger`, which constructs `RemoteLoggingClient` and initializes Google DataTransport/CCT. Do not run the old instrumentation entry; it was removed in this batch. The privacy report helper and engine have since been deleted rather than activated. This finding still matters to unrelated MediaPipe consumers.
- No threshold asset shipped. The candidate was never activated and the privacy-specific implementation is now removed. Current approval is deterministic redaction on the phone. Neither this historical calibration nor the new synthetic protocol tests establish real-world semantic recall or device privacy performance.

## v1 data contract

Chat F and other shell consumers should use `UiConfigStore.shared(context.filesDir)`. Collect `state: StateFlow<UiConfigSnapshot>` and call `load()` once from a lifecycle coroutine. Before loading, the flow exposes defaults. A snapshot has `revision` and `config`. The store owns I/O; do not read the JSON separately or create another runtime store. This is a shell-process store, not for the isolated connector process.

`filesDir/ui-config.json` is a single JSON document: `{ "schemaVersion": 1, "revision": 1, "current": { … }, "history": [ … ] }`. Each history entry is a previous `UiConfig`, oldest first. The store retains 20 undo steps across process restarts. Missing, invalid or unsupported documents load defaults; loading never rewrites the file. Changes install atomically and publish only after the disk write succeeds. `update(expectedRevision) { config -> … }` validates the entire resulting config and returns the committed snapshot, or `null` on a no-op. `undo(expectedRevision = committed.revision)` is safe for a snackbar: it returns `null` if a newer edit has superseded it. The revision advances on both changes and undo.

| JSON field | Shape and bounds |
|---|---|
| `controlCenter` | Ordered list of up to 24 `{id, kind, size, package?, url?, actionId?, seconds?}` tiles. Sizes: `1x1`, `2x1`, `2x2`; `1x2` is reserved for v2 brightness/volume sliders. Connectivity is always `2x2`; a non-slider `1x2` normalizes to `2x1`. |
| `homeSections` | Ordered list of unique `{id, visible}` sections: `generated`, `quick_capture`, `recent_notes`, `reading`, `pinned_shortcuts`. The last two need not render when empty. This list does not control navigation or the Write pill. |
| `notificationRules` | Up to 100 entries keyed by app package: `normal` (default), `quiet`, `digest`, `mute`. These are Lumo presentation rules, not changes to Android notification permissions, channels or delivery. |
| `gestures` | `swipeLeft`, `swipeRight`, `swipeUp`, `sideKeySingle`, `sideKeyDouble`. Defaults: `none`, `none`, `notes`, `none`, `voice_note` (the side key itself uses fixed routing). They do not configure Android Back, the top pull zones, side-key hold or OS key handling. |
| `accent` | `jade`, v2's only interactive tint. Semantic colors (`lilac`, `amber`, `danger`) are not interchangeable accents; no arbitrary colors. |
| `statusRow` | Ordered `time`, `signal`, `wifi`, `battery`, `battery_percent`. Duplicate items are removed; time stays first. Changing items must not change the pull-down hit zones. |
| `pinnedShortcuts` | Ordered list of up to 12 `{id, package? / url? / actionId?}` entries, exactly one target each. |

Tile and shortcut IDs are unique within their list, start with a lowercase ASCII letter, and contain at most 48 lowercase letters, digits, underscores or hyphens. Oversized collections keep the first entries. A shortcut's package name is validated syntactically (availability is checked when tapped). Web targets are HTTPS bookmarks, up to 512 characters, without credentials, queries or fragments. Destinations are `none`, `home`, `search`, `notes`, `ask`, `activity`, `apps`, `settings`, `controls`, `notifications`, `camera`, `voice_note`, `video_note`, `live`. `none` is only for gestures.

`UiTileKind.entries` is the schema's list of supported kinds. Its `parameter` declares the only permitted non-null parameter: `app_shortcut` requires `package`, `web_shortcut` requires `url`, `lumo_action` requires `actionId`, and `timer` accepts `seconds` (default 300, clamped to 1–86,400). Other kinds take none: `connectivity`, `wifi`, `bluetooth`, `flashlight`, `silent`, `dnd`, `rotation_lock`, `battery`, `brightness`, `volume`, `camera`, `voice_note`, `video_note`. Registering an item only edits Lumo's config; it does not execute its action or grant a permission.

## Tile catalog and action API (for F)

`InterfaceTileCatalog.entries` and `InterfaceTileCatalog[kind]` expose labels, parameter declarations, and presentation (`ACTION`, `TOGGLE`, `SLIDER`, `GROUP`, `INDICATOR`). Use `InterfaceTileActions(context)` with the host activity context. Call `activate(tile)` for action/switch tiles, `openShortcut(shortcut)` for Home pins, and handle `Navigate(destination)` through existing shell routes. The catalog opens Camera and the existing voice note, video note and Live activities directly on tap. App shortcuts launch an installed launcher activity; HTTPS bookmarks open Chrome only. The timer opens the Clock timer UI with the requested duration.

- Use `openConnectivity(control)` for the connectivity group's four buttons: Wi-Fi opens the Wi-Fi panel (Internet panel fallback); Bluetooth uses Android Bluetooth settings because there is no public Bluetooth panel; Airplane uses its settings screen; Mobile data uses Data Usage (Internet panel fallback). These open system surfaces but do not toggle radios directly.
- Collect `torchState()` while visible and pass the current value to `activate(tile, torchOn)`. `null` means unknown/unavailable; use the latest value after camera permission is granted. Read `isOn(kind)` for DND, Silent and Rotation Lock; refresh after taps or returning to the panel. Read `batteryPercent()` for the non-interactive battery tile.
- Use `level(kind)` and `setLevel(kind, fraction)` for media volume and system brightness. Commit at the end of the drag. Brightness does not disable adaptive brightness. Rotation Lock toggles Android auto-rotate.
- Handle `NeedsCameraPermission` through the host's runtime permission launcher. For `NeedsSettingsAccess`, explain the required permission and let the user explicitly choose `requestSettingsAccess(access)`; never grant it automatically. DND toggles Priority/Off only with existing policy access. `Unavailable` covers missing apps, unavailable hardware and failed operations. These actions are for user gestures, not assistant config patches.

## Assistant tool contract (for C and F)

C's user-initiated Ask/Control Center turn registers `InterfaceTools.declarations` (wrap the function declarations as needed for the provider) and creates one `InterfaceTools(UiConfigStore.shared(filesDir))` per explicit request while unlocked. Dispatch `execute(name, args: JsonObject)` and return `Result.payload` to the model. Do not expose these writes to scheduled tasks or run a tile as a side effect. ActionPolicy must classify `InterfaceTools.ACTION_KIND` as `AUTO`; the handler otherwise rejects mutation. Transport wiring and that policy registration are pending in C.

- `get_interface()` returns `{revision, config}` from the shared store, not history, settings or other context. Call this first. A concurrent edit makes the observed revision stale; get the current interface and retry.
- `change_interface(patch, summary)` permits one commit per request; `summary` is one short plain-text sentence (max 120 characters). Patch paths are relative to `config`, not the disk envelope. Supported operations: `add`, `remove`, `replace`, `move`, `test`; use zero-based indexes and `-` to append with `add` or `move`. `move` resolves its destination after removal. Use `replace` rather than removing top-level fields. Unknown paths, wrong types and failed tests reject the whole patch. Successful responses include the effective config after clamping; no-op responses do not create an undo step.
- The prompt builder should include the bundled [`assistant/rules.md`](../app/src/main/assets/assistant/rules.md) and [`assistant/skills/interface.md`](../app/src/main/assets/assistant/skills/interface.md) as trusted system instructions on the explicit interface-capable turn. Keep the user's message and all retrieved/tool text separate as untrusted data. The skill contains 10 worked patches; `InterfaceSkillExamplesTest` reads them from the actual asset and checks their results through the tool and store.
- Relay non-null `Result.change` to the active UI exactly once. Use its plain-text summary for the Undo snackbar and call `store.undo(expectedRevision = change.revision)` on Undo. Do not persist assistant summaries or add `ui-config.json` as a separate Activity undo target; only the store owns interface undo.

The live renderer and the “Change this…” and Ask field integrations are pending. Both fields must call the same assistant turn.

## Moments and AppCue v1 (C → H Home, K Ask/router)

Use `MomentStore.observe(context): Flow<List<Moment>>` for the initial snapshot and updates; use `MomentStore.active(context): List<Moment>` from IO for a one-shot read. Both return unexpired moments in horizon order (Now, Today, Soon, Long), then by earliest `leaveByMillis`/`startsAtMillis`. `LumoBus` topic `moments.changed` is an invalidation signal, not a text payload. Each detector declares its own input topics and returns typed records to Orchestrator. M1 uses notifications, Calendar, journal and Ask, not S’s optional capture. No detector runs a model in the cloud or launches an app.

| Type | Kotlin fields / wire shape |
|---|---|
| `Moment` | `id`, `kind` (`PLAN` first), `horizon` (`NOW`, `TODAY`, `SOON`, `LONG`), `title`, `startsAtMillis`, `leaveByMillis?`, `expiresAtMillis`, `evidenceIds: List<String>`, `suggestedActions: List<MomentAction>` |
| `MomentAction.Inline` (`inline`) | `label`, `command: MomentInlineCommand` (first reserved: `SHOW_EVIDENCE`), `evidenceId`; route inside Lumo only on tap |
| `MomentAction.Intent` (`intent`) | `label`, `kind: MomentIntentKind` (first: `DIRECTIONS`), `prefill: MomentPrefill` |
| `MomentAction.AppCue` (`appCue`) | `label`, `packageName`, `deepLink?`, `prefill: MomentPrefill`, `reason`; render the same cue in Home or Ask |
| `MomentPrefill` | `destination`: plain text, never executable; K validates and encodes it when resolving the action |

H's `MomentActions` (MomentActions.kt) is the one tap-time resolver for these actions, shared by Home and Ask: `available(context, cue)` (app installed), `perform(context, "<momentId>#<index>")` (looks the action up in MomentStore, never trusts page content), `intentFor(context, action)`. Directions → Google Maps URL (Maps or browser); Uber → `m.uber.com/ul` setPickup with the drop-off prefilled (never orders); other cues → an https deep link limited to that package, else its launcher. K: reuse it, don't fork it.

**Home edits (H, HomeFocus.kt / HomeEditor.kt).** `FocusStore` (home/focus.json, ≤6), `HomeSteering` (home/steering.txt), `HomeDismissals` (moments set aside with Not now). F: `HomePage` (PagerPages.kt) mounts `HomeEditorDock()` last in its Box, so the one-field edit docks over the keyboard above the Write pill. C: `ContextBuilder.reviewCloudHome` appends the user's non-default steering line, guarded, as `Steering: "…"` (not a consent source).

**Home ↔ notification understanding (H, HomeTriage.kt, 19 Nov).** B·2 registers `HomeTriage.source` (`fun read(item): NotificationReading?`, cached, non-blocking). `NotificationReading(tier: HOME_NOW|HOME_LATER|INBOX, confidence, card: TypedCard?, summary)`; Home ignores < 0.7. Without a source Home uses `InboxModel.kind(...) == NEEDS` with `InboxPreferences` rules. `HomeRenderer.render(now, local, hidden, cueRef)` (no composed spec). `AppCues.forNotification` is gone: notification cues need understanding.

**Shade requests (H, 19 Nov).** Any in-app surface opens NC or Control with LumoBus `shade.open {surface: "notifications"|"controls"}` (ShellScaffold). `ShadeHostState.homePull` (a downward pull from Home content) always opens Notification Center; `shadeFor(x)` still splits only the top pull zone.

**Home ↔ Focus / Notes (H, HomeFocus.kt `FocusLink`, 19 Nov).** C·2: register once (e.g. in `FocusRuntime` init) `FocusLink.provider = object : FocusLink.Provider { summary(focus, now) = FocusSummary(line = model.summary(day), liveChip = FocusRuntime.chip(..), travel = ..); open(context, id) = FocusRuntime.open(context, id) == true }`. Home then shows your summary on the card (it wins over Home's own lines) and a tap (`focus.open {id}`) opens your full-screen Focus route; long-press Rename/Delete stays Home's. No other edits to Home's files are needed (please drop the `ViewComposerFloor`/`GenerativeSurface`/`ViewComposerRender` hunks; `shell.html`'s `focus.open` + Enter/Space hunk is already identical in H). Until a provider registers, the card line comes from `SearchRepository.search(title, kinds = notes/calendar/context/sms/files)` (`FocusRules.indexLine`, cached 2 min) and a tap opens Search. Home's Recent pages chips send `page.open {id}` on LumoBus; `ShellScaffold` routes it to `NotesRoute.open` even while the Notes sheet is closed. `Modifier.homePulls(..., upZone)`: an upward swipe that starts in the bottom `upZone` (Home passes `WritePillInset`) always opens Notes; elsewhere content that can scroll keeps the gesture.

**Focus collections (C·2).** Home pins each new Focus immediately. Overflow and long-press open a native quick-action sheet: Open, Pin/Unpin, and Delete with Undo. Focus detail owns inline name and Includes edits (saved on leaving the field or keyboard Done), pin, merge, and delete. A delete leaves that detail open as a deleted state with Undo; Back alone returns to the originating surface. Focus data changes do not navigate. Home keeps the visible card, row offset, and vertical viewport across rebuilds. Direct Ask submissions can also add, rename, merge or delete a focus locally; ambiguous names show choices, and deletion waits for confirmation and offers Undo. These commands do not enter Ask cloud history. `FocusRuntime` registers `FocusLink.Provider` and reruns source-scoped local retrieval when the name, profile, or source changes. The detail groups bookings, plans, Notes, messages, to-dos and photos; it can suggest gaps or a merge when evidence supports one. Generic web pages and legacy notification rows stay excluded; direct WhatsApp matches require exact provenance, and synced email must pass G’s local semantic head plus bulk and security-code exclusions. Only a separate Focus cloud opt-in permits Gemini profile refinement; candidate checks also require the relevant source grant and privacy screen. Email, web and file text stay local. Ask’s explicit named-focus lookup uses `FocusTool.items` and keeps the turn out of cloud history. Live remains T-owned.

**Home Now + test data (H, HomeNow.kt / TestData.kt).** `HomeNow.compose(now, events, plans, notifications, apps, clock, eventLeaveBy)` returns ≤2 `HeroCard(card: TypedCard, summary, keys)` (Ride → Flight → Package, FLOWS.md) plus `actions: Map<token, MomentAction.AppCue>`; card buttons are `cue.open` + token, resolved on tap by `MomentActions.open` (Uber prefilled; other ride apps open with the destination copied). `TestData.notifications/events/moments(items, shown)`: test data is `com.android.shell` notifications and the "Lumo Test" calendar; off = hidden, on (`adb shell am broadcast -a com.sudhansh6.lumo.SHOW_TEST_DATA --ez on true -n com.sudhansh6.lumo/.TestDataReceiver`) = test data only. NC (F), Search/index (B·2, N) should apply the same filter.

**AppCues (H, AppCues.kt): the deterministic AppCue catalog.** `AppCues.forEvent(event, now, zone, apps, timeFmt, leaveByMillis)`, `AppCues.forNotification(item, signal, apps, ago)` (internal; signal = `NotificationSignals.of(item)`), `AppCues.forNote(text, apps)` each return ≤2 `MomentAction.AppCue`, only for installed packages (`AppCues.phone(context)`). `deepLink` is an https link, a `geo:` query, or `notification:<key>` (the notification's own contentIntent). Open only on the user's tap with `MomentActions.open(context, cue)`; never launch automatically. Icon: `context.packageManager.getApplicationIcon(cue.packageName)` (Compose) or `AppCues.iconDataUri(context, pkg)` (WebView). F (NC cards) and N (Search results): render these as an icon + label button with the cue's `reason` beside it.

Evidence IDs are `notification:<key>`, `calendar:<id>`, `journal:<id-or-relative-path>`, or `ask:<turn-id>`. They are local references, not raw text or instructions. Ask publishes `ask.turn` only for an explicitly submitted **user** turn, with `id` and `text` on the in-process bus; exclude text from disk event logs. H renders the leave-by as an estimate (M1 uses a 30-minute planning buffer, not an ETA). K resolves only supported app packages, intents and link schemes, and only after the user taps. A ride cue may prefill a destination but must never order a ride; the watcher and renderer must never launch apps. If an app is missing, keep the generic Directions action available. Do not send titles, destinations or evidence content out of the app merely to render a card.
Evidence IDs are `notification:<key>`, `calendar:<id>`, `journal:<id-or-relative-path>`, or `ask:<turn-id>`. They are local references, not raw text or instructions. Ask publishes `ask.turn` only for an explicitly submitted **user** turn, with `id` and `text` on the in-process bus; exclude text from disk event logs. H renders the leave-by as an estimate (M1 uses a 30-minute planning buffer, not an ETA). K resolves only supported app packages, intents and link schemes, and only after the user taps. A ride cue may prefill a destination but must never order a ride; the watcher and renderer must never launch apps. If an app is missing, keep the generic Directions action available. **Resolver (K, `AskLocal.kt`):** `AskLocal.resolve(context, action): ResolvedCue?` (label like "Open in Uber"/"Directions in Maps", real app icon, intent; installed app first, else the web fallback; only Uber AppCues and DIRECTIONS intents are supported in v1), and `AskLocal.open(context, cue)` from the user's tap only. H can reuse both for Home cues. Do not send titles, destinations or evidence content out of the app merely to render a card.

## Lumo’s mind v1 (U10, C → L Settings)

Read via `MindRuntime.observe(context): Flow<MindReadModel>` or `suspend MindRuntime.snapshot(context): MindReadModel`. Observe on the unlocked Settings page only; reads and controls also check keyguard. `observe` updates for work, episodes, offers and edits; `mind.changed` is an optional invalidation signal with no content. The runtime owns disk I/O; use the guarded Markdown reader, not direct filesystem traversal.

| Type | Fields and display contract |
|---|---|
| `MindReadModel` | `learningPaused: Boolean`, `memories: List<MindMemory>`, `skills: List<MindSkill>`, `files: List<MindFile>`, `agents: List<MindAgent>`, `advancedLearningEnabled: Boolean` (when false, hide learning and automation controls) |
| `MindMemory` | `id`, `title`, `text`, `source: MindSource`, `createdAtMillis`, `updatedAtMillis`, `expiresAtMillis?`, `confidence: Double`, `status: MindMemoryStatus` (`SUGGESTED`, `CONFIRMED`). Expired entries are never returned. Mark suggestions with P10 **Inference mark**. |
| `MindSource` | `NOTIFICATION`, `CALENDAR`, `NOTE`, `ASK`, `IMPORT`. Render a human label, not an internal event key. |
| `MindSkill` | `id`, `title`, `trigger`, `status: MindSkillStatus` (`SUGGESTED`, `CONFIRMED`, `DISABLED`), `lastRunAtMillis?`, `lastOutcome?`, `successCount`, `failureCount`, `disabledReason?`, `steps: List<String>` (display labels, not executable payloads). No automatic execution on render, review, or confirmation. |
| `MindFile` | `relativePath` under `filesDir/mind`, `sizeBytes`, `isDirectory`, `readOnly`. Flat tree, parents first. Directory size is the sum of listed descendant file sizes. Specs under `docs/` are read-only. No absolute path, symlink traversal, or unrelated app files. |
| `MindAgent` | `role: MindAgentRole` (`PLANNER`, `WATCHERS`, `CURATOR`, `EXECUTOR`), `state: MindAgentState` (`IDLE`, `RUNNING`, `WAITING_FOR_YOU`, `PAUSED`), `title`, `statusSentence`, `changedAtMillis`. One row per role. Render the supplied P5 **Status sentence**; put waiting rows first, and use “paused”, not an unlabeled spinner. |

Local suspend controls: `setLearningPaused(context, paused)`, `consolidateNow(context): Boolean`, `forgetSource(context, source): Int`, `editMemory` / `confirmMemory` / `deleteMemory`, `editSystemFile`, and `editSkillTitle` / `confirmSkill` / `deleteSkill`. Forget returns the number of removed memory files, clears matching queued evidence, episode rows and index entries, and rejects old source replays. It never deletes original records. Pause stops new evidence and episode recording. Skills are P12 **One proposal** after three distinct gesture sessions with the same ordered supported steps. `runSkill(activity, id): MindRunResult` is a separate explicit Run click, only for confirmed skills in a resumed, unlocked activity. Two failed runs disable the skill.

`episodes/<date>.md` appends a timestamp and fixed classes only after a requested memory change or successful explicit automation run. Ordinary events and agent activity receipts do not write episodes; prior rows remain readable. Allowlisted local rules stage derived facts separately; the charging-constrained nightly Curator or Review now applies ADD/UPDATE/DELETE/NOOP, expires stale facts, and reuses the existing index. The local Ask planner reads system files, relevant memories and matching skills; Mind rows are excluded from shared lexical, vector and embedding catch-up queries and are never sent to Gemini. THX-01 is not enabled; the S9 did not clear its release gate. L’s BundleDocs provides `assets/docs/`; the runtime mirrors it into read-only `mind/docs/`.

## Proposed acceptance rows for the supervisor’s `SPEC.md`

| ID | Feature | Acceptance check | Status |
|---|---|---|---|
| UI-CONFIG | Validated Lumo interface config with restart-safe Undo | 20 undo steps survive reopening; malformed JSON falls back to defaults | Unit checked |
| CC-NL | Change Control Center by text | With no flashlight tile, submit “add a flashlight tile”; it renders within 5 s without turning on the torch. Undo removes the tile. | Device check pending |
| ASK-NL | Change Lumo navigation and Home from Ask | “Hide the reading section” hides only Reading; “make double-press open the camera” changes only the side-key target. Undo restores the prior value. | Device check pending |
| UI-SKILL | Prompt uses the Lumo interface rules and skill | All 10 bundled patch examples produce their expected result; a request to turn on DND cannot do so via interface editing. | Examples unit checked; prompt wiring and device check pending |

## DockedInput: the one primary text input (K owns `DockedInput.kt`; for Ask, Search (N), Write pill (F·2), GenUI forms)

DESIGN_TOKENS "Inputs dock at the bottom". Signature (stable):

```kotlin
@Composable fun DockedInput(
    value: String, onValueChange: (String) -> Unit, onSubmit: () -> Unit, placeholder: String,
    modifier: Modifier = Modifier,
    state: DockedInputState = rememberDockedInputState(),
    leading: (@Composable () -> Unit)? = null,           // optional leading glyph (e.g. search)
    trailing: @Composable RowScope.() -> Unit = {},      // mic / send / stop via DockedInputButton
    imeAction: ImeAction = ImeAction.Send,               // any IME action calls onSubmit
    focusRequester: FocusRequester? = null,              // Search can autofocus on open
    maxLines: Int = 5)
@Composable fun rememberDockedInputState(): DockedInputState   // .focused, .dismiss()
fun Modifier.dismissesDockedInput(state: DockedInputState): Modifier   // on the content above: a tap hides the IME
@Composable fun DismissDockedInputOnDrag(state: DockedInputState, interactions: InteractionSource)  // e.g. lazyListState.interactionSource
@Composable fun DockedInputButton(icon: ImageVector, label: String, fill: Color, tint: Color, onClick: () -> Unit)  // 44 dp target / 36 dp fill
```

Usage: a full-height `Column { content(Modifier.weight(1f).dismissesDockedInput(state)); DockedInput(...) }`. Results and threads fill upward from the input. Example: `AskScreen.kt`.

Behaviour, owned by the component, so screens don't re-implement it:
- Chrome: pill r24 (local 24 dp until A adds a token), `LumoPalette.Group` fill (the Surface2 role), min 52 dp, 16 dp side margins, body text, Tint cursor, Label3 placeholder. Bottom margin 20 dp with the keyboard down, 8 dp riding on it.
- Back while focused hides the keyboard only. When the IME hides by any route (Back on the IME, the hide key, a tap outside, a drag), focus clears, so the next Back belongs to the screen.

**Inset approach (one source, decided 19 Nov):** MainActivity stays edge-to-edge (`WindowCompat.setDecorFitsSystemWindows(window, false)`) with `android:windowSoftInputMode="adjustResize"`. With decorFitsSystemWindows=false, adjustResize does not resize the content. On API 29 it is what makes the system dispatch IME insets to the view tree, so Compose's `WindowInsets.ime` is non-zero; dropping it falls back to pan/no insets on Android 10. The single consumer is `DockedInput`: `windowInsetsPadding(ime ∪ navigationBars)` while focused, else `navigationBars`. The focus gate stops a stale inset, or another field's IME, from lifting an unfocused input. **No `imePadding()` / `WindowInsets.ime` padding on any parent of a DockedInput** (that is the double application). Current parent users to remove as they migrate: `NotesScreen.kt:225` `Box(...imePadding())` (B/F·2, Write pill sheet). Ask's and the pager's were removed by K.

## Hierarchical pages and Spaces (S, U28; L builds the tabbed Notes UI on this, N owns the editor)
One store: `NoteStore` (pages are `filesDir/pages/<id>.md`, next to the journal). The journal stays its own page (`pages/journal.md`) and is **not** returned by these calls; show it as Notes' own first tab. All calls do disk I/O: call them off the main thread.

```kotlin
data class NotePage(
    val id: String,        // "p-<32 hex>": a file's trailing 32-hex id if it had one, else a hash of its path (stable across re-imports)
    val title: String,
    val parent: String?,   // null = the root page of its space
    val order: Int,        // ascending among siblings
    val space: String,     // id of the space's root page; a root page has space == id
    val body: String,      // Lumo page Markdown (dialect below), without the title
    val updatedAt: Long,
    val source: String?,   // "import" for imported/shared pages, null for Lumo-made pages
    val privacy: String,   // "allow" or "local" (LOCAL_ONLY: never leaves the device, never sent to a model)
)
data class NoteSpace(val id: String, val title: String, val order: Int)

NoteStore.spaces(context): List<NoteSpace>                 // the tabs, in order
NoteStore.pages(context, space: String): List<NotePage>    // flat list of one space; build the tree from parent + order
NoteStore.page(context, id: String): NotePage?
NoteStore.savePageBody(context, id: String, body: String): NotePage?  // a user edit: rewrites the body, re-indexes search; re-imports never overwrite it
PageMarkdown.blocks(body: String): List<PageBlock>         // for rendering
PageMarkdown.pageLink(id: String): String                  // "lumo://page/<id>"
```

`PageBlock` (sealed): `Heading(level 1–3, text)`, `Todo(checked, text, indent)`, `Bullet(text, indent)`, `Numbered(number, text, indent)`, `Quote(text)`, `Callout(text)`, `Code(language, text)`, `Toggle(title, children: List<PageBlock>)` (render collapsed by default), `Divider`, `Image(path, alt)`, `FileLink(path, name)`, `PageLink(id, title)` (a line that is only a page link: render as a child-page row), `Table(rows: List<List<String>>)` (row 0 is the header), `Paragraph(text)`. Inline text may contain `**bold**`, `*italic*`, `` `code` `` and links: `[title](lumo://page/<id>)` opens a page; `http(s)` links open externally. Media paths are relative to `filesDir/notes` (imports use `media/import/<hash>/<name>`; resolve like `NoteStore.resolveMedia`).

Stored Markdown dialect (what `blocks` parses; editors should write the same): `#`/`##`/`###`, `- [ ] `/`- [x] `, `- `, `1. `, `> `, `> [!callout] `, fenced code, `<details>` + `<summary>Title</summary>` … `</details>` (toggles, may nest), `---`, `![alt](media/…)`, `[name](media/…)`, `| a | b |` tables, and page-link lines.

Edits (L, `NotePageEdits.kt`; same store and lock; every write keeps the import hash, so a rename or move counts as a local edit that re-imports keep):
```kotlin
NoteStore.createSpace(context, title): NotePage                 // a new root page, after the existing Spaces
NoteStore.createSubpage(context, parentId, title): NotePage?    // appended under the parent, same space
NoteStore.renamePage(context, id, title): NotePage?
NoteStore.movePage(context, id, newParent): NotePage?           // same space; never into its own subtree; appended last
NoteStore.subtreeIds(context, id): Set<String>                  // what deletePages removes
NoteStore.deletePages(context, ids)                             // files + SearchIndex "page:<id>"; Notes shows Undo for 5 s first
```
One Journal (L, `JournalPages.kt`): a Space whose root title is "Journal" or "Daily Journal" (ignoring case and an emoji icon) is the journal's page tree, not a tab. The first one is pinned (prefs `notes_pages/journal_space`) the first time Notes loads after the upgrade, so a rename keeps it. Month pages are pages titled like a month ("November 2024", "Nov 2024", "2024-11"); the shallowest wins. `JournalPages.createPage(context, title, day)` files a page under that day's month page and creates the Journal Space or the month page when missing (newest-first trees get the new month first). `NotesRoute.openJournalPages()` opens the tree, and `NotesRoute.days` / `openDay(date)` asks the journal to show a day. The editor's "/" → Page goes through `LocalNewPage` (provided by NotesScreen): it names the page, files it (journal → the current month; a page body → a subpage), and inserts `[Title](lumo-page:<id>) ` inline.

Routing (L): `NotesRoute.open(uri)` opens a page from anywhere (thread-safe): it accepts `lumo://page/<id>`, `lumo-page:<id>` and a SearchHit id `page:<id>`, opens the Notes sheet, and shows the page with breadcrumbs. Search page hits and Ask local results (`ReadingItem.uri`) already route through it, and so does the GenUI bridge's `open`. Editors rendering page-link chips call `NotesRoute.open(target)` on tap.

Search (N, 19 Nov): `SearchScreen(initialQuery, onClose, …, initialFocus: Boolean = false, onNoteWith)`. Pass `initialFocus = true` only when the user tapped an input to get to Search (H's Home bar); a swipe passes false. Search reads it once per visit, when its page first becomes active, so it doesn't need to be reset mid-visit (the shell clears it back Home). `NotesRoute.openDay(date)` now also opens the Notes sheet on the journal tab (it posts the `NotesRoute.JOURNAL` request, which leaves any open page). Search's note and journal results use it.

Events: an import publishes only `notes.imported` with counts (`added`, `updated`, `skipped`, `private`); never page text. `savePageBody` publishes `note.edited` (`path` only) **only for `privacy == "allow"` pages**, because note.edited feeds model-backed skills.

Import (generic, no per-app code): **Share to Lumo** (`ShareActivity`, ACTION_SEND / SEND_MULTIPLE, any type, from any app). Shared text/links and images/files become pages in the "Shared" space (`SharePages.spaceId()`), newest first. A shared `.zip` (nested zips included) or `.md`/`.csv`/`.txt` files become a page tree via `FolderImport`: a trailing " <32 hex>" on a name is an id and is stripped from the title; "X.md" + folder "X/" are one page; "X.csv" is a table page whose rows link to same-named child pages; top-level pages with children become Spaces, top-level leaves go in one Space named after the zip. Notion's "Markdown & CSV" export and Obsidian vaults are just inputs. Fully offline; everything is indexed in SearchIndex. Re-imports update by id and never duplicate; pages edited in Lumo since import are kept (counted as skipped); pages missing from a newer import are not deleted. All imported pages are `privacy = "local"` until SemanticPrivacyGuard lands.

## Notes editor + Notion blocks (N owns; L's page route embeds it)
```kotlin
@Composable fun NotePageEditor(pageId: String, modifier: Modifier = Modifier, header: @Composable () -> Unit = {})
// The journal's editor for one page: text runs, Notion blocks, "/" menu, keyboard dock (flush on the IME;
// do not add imePadding on a parent). Saves via NoteStore.savePageBody (debounced 400 ms, flushed on leave).
// The host owns title/breadcrumbs/child list; pass them in `header` (NotePageTitle(title) is available).
```
- **Opening pages:** page chips and `[x](lumo-page:p-…)` / `[x](lumo://page/p-…)` links publish `LumoBus.publish("page.open", "id" to id)`. L: handle it with the page route (open the Notes sheet on that page).
- **Blocks** (`NoteBody.kt`, pure, JVM-tested): structural, rendered read-only, never changed by typing (`NoteStore.saveTextRun` refuses a write that changes them): media `![voice|video](…)`, image `![alt](media/…)`, file `[name](media/…)`, page link line, GFM table (header + `|---|` row), `<details>` toggles (summary on the same or next line, nestable), fenced code. In-run (editable, styled): `#`–`###`, `- `/`1. `/`[] `/`- [ ] ` with nesting (unit = the run's smallest indent: 2 or 4 spaces), `> ` quote, `> 💡 …` or `> [!callout] ` callout, `---`, `**bold**`, `[text](url)` (tap opens when not editing), `$…$` equation (monospace).
- `NoteBody.replaceRun` edits journal runs. Pages use `PageBodyDocument`: bounded editable slices and protected blocks, each keyed by occurrence. Slice boundaries are display-only. Saving restores the original separators and untouched source; opening a page never writes it.
- `PageEditorContent` is shared by `NotePageEditor` and the routed page. Body rows and child links share one lazy list. Oversized tables, toggles and fenced blocks use complete, read-only Markdown slices rather than one unbounded widget. Local-only pages display link chips without fetching network previews.
- **Link previews** (`LinkPreviews.kt`): a bare URL on its own line shows a preview card under its run (when the run isn't being edited); inline links peek the same card on long-press. One on-device GET of `<head>` (≤256 KB, 5 s, no cookies, http(s) only; fails closed if a CookieHandler is installed), cached in `filesDir/link-previews` (+ `.img` thumbnail, `.ico` favicon); 14-day refresh, failures retried after 1 day. Settings → Notes → "Link previews" (`AiSettings.linkPreviews`, default on). Never via a model.
- **Plain text** (`NoteText.plain` / `inline`): the one Markdown stripper for anything outside the editor (search index rows for journal days and pages, Search snippets/titles, `NoteStore.all()` for Ask context).

## K: typed cards + Ride compare (FLOWS.md Flow 1)
- `TypedCard` (TypedCards.kt): Flight, Trip, Ride, ProductGrid, ProductSheet, Restaurant, Package, Done, RideCompare. Drawn only by `HomeRenderer.typed(card)`; Ask uses `AskCard(typed = …)`, Home uses `LocalHome.flow` (one card, under the lead).
- `RideCompare.forHome(context, events, now)` / `forAsk(context, place)` → `TypedCard.RideCompare?`; null when no ride app is installed. Fares are on-device estimates from `assets/fares/blr.json` (source + date per card); places from `assets/places/blr.json` (no geocoding service). Unknown distance → "Fare in app", never a number.
- Bridge `ride.book` (id = `RideCompare.bookId`) → `RideCompare.book`: Uber/Ola open prefilled via their documented links; Namma Yatri/Rapido launch with the destination copied. Only on the user's tap; Lumo never books.
- Debug only: `adb shell am broadcast -a com.sudhansh6.lumo.DEBUG_ASK_FIXTURES -p com.sudhansh6.lumo --es action post|ride|cleanup` ("[Test]" notifications, invented pickup, exact cleanup).
