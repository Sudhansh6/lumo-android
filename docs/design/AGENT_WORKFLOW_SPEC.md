# Agent-authored workflows: product and acceptance spec

**Status: design, before runtime integration.** WhatsApp is one acceptance test, not a feature-specific scheduler. The goal is for Agent to maintain a source and its own workflows using the same tools across providers, without shipping an APK for each flow.

## The shared surface

A workflow is a versioned local resource linked to a source's capabilities and current permission. It declares its trigger, an ordered set of typed stages, branches, expiry, and output permissions. It is data, not arbitrary Android code. Readers can evolve inside the approved site sandbox; modifying the device, permissions, external accounts, or destructive actions is outside that capability.

| Agent operation | Observable contract |
|---|---|
| Inspect | Show the active revision, source quality/permissions, available triggers and stages, next due time, and recent run summaries. Identify what can't be accessed. |
| Author and simulate | Propose stage order and branches; replay current and proposed definitions on the same redacted fixture and clock. Give positive, negative, and ambiguous examples and compare time/cost. Simulation makes no external writes. |
| Apply and undo | Save only the reviewed revision. Validate capabilities, source identity, type edges, bounds, cost budget and trigger availability. Undo restores the previous flow without changing source access. |
| Wake and run | Use an approved event or time cadence, honoring expiry, backoff and network constraints. Merge event and reconciliation signals for the same evidence. Persist an occurrence/outcome ledger so a restart can't duplicate a draft or other effect. |
| Observe and repair | Explain what passed, what was skipped, which stage cost money or time, and where a source stopped producing evidence. Agent can propose and replay a replacement revision instead of silently broadening permissions. |

The available stage families should include scoped reading, normalization, local predicates, typed decision calls, bounded reasoning, ranking, and draft/render outputs. Choose order per source. Local filters are preferred when they help; the design must also support decision-first and a typed decision result routed into a bounded reasoning step. Reject cycles, unbounded fan-out, invisible external actions, and invented transports.

## Hero flows, in test order

| Flow | What Agent must do | Must not happen |
|---|---|---|
| **1. WhatsApp relevance** | Start from a generic connected-message workflow. Replay a fresh direct ask, an old answered revision, noisy unread groups, recent intentional back-and-forth, and an urgent new sender. Compare local-first with decision-first. A preference expires or can be undone. When using a 0–5 decision, 0 means off Home only. | No WhatsApp-specific ranking code, unread-count threshold as an importance proxy, lost urgent new sender, or subscription to a private socket. |
| **2. Important email** | On a second source, use the same authoring tools to put a typed decision first where simple matches wouldn't help. Show why an actionable email appeared and a mailing list didn't. A local exact record links back to the item. | No special pipeline engine per connector, no claiming an exact link when only an app launch is available. |
| **3. Instagram or another unread source** | Inspect actual metadata and permission. Replay a synthetic provider with available events, then a scheduled-only provider. When it can't read a real source, show what is missing and an authorized next step. | No claiming messages or webhooks that aren't available, no hidden always-on login session. |
| **4. Brokerage-notification digest** | Classify authorized notices, group related developments, and summarize only what the notices reported. State coverage, time window, and unknowns. Compare a no-change run with an actual update. | No claim of account access, comprehensive market coverage, investment recommendation, or order execution. |
| **5. Person + topic → two drafts** | With synthetic names, match a specific sender and topic, check time/place evidence, then compose a calendar draft and a supported ride prefill. Show independent review steps. Gracefully hand off ambiguities. | No event creation, invite, ride booking, or new permission merely because a rule matched. No fabricated time, pickup, or destination. |
| **6. Self-maintenance and restart** | Feed duplicate event + poll results, kill/restart midway, then use a trace to diagnose a bad matcher. Agent replays and previews a cheaper revision, applies only if approved, and can undo it. | No duplicate effect, silent schedule or permission change, or developer hand-writing a new flow to pass. |

| **7. Leave home → bike scanner** | Agent detects an installed app and inspects its public app links or publisher shortcuts. Given an authorized local departure signal, it previews a short-lived Home card. A tap opens the scanner only if the target has been verified to land there; otherwise label the action “Open app.” Use Lyft Bike for live validation. | No provider-specific workflow code, new location grant, reading private app storage, sending a QR payload, automatic camera launch on departure, unlocking a bike, or starting a ride. |
| **8. Arrive home → door app** | Reuse the same discovery, preview, apply, expiry, and tap-to-open tools with a second app. Verify an exact opening-only route if available. Otherwise show “Open DOOR” and distinguish the provider's separately configured Android widget from a Lumo action. | No direct unlock test, access-code capture, invocation of widget unlock intents, passing device or location details to a cloud model, or treating a travel arrival signal as arrival at home. |
| **9. Suggest an official widget** | Discover widgets published to the current Android profile, show a contextual suggestion with provider identity, and let the user add and configure it. DOOR should use the official widget; compare a calendar provider widget with a Lumo-rendered card from already connected calendar evidence. | No auto-binding, no invented widget contents, cross-profile leakage, locked-screen display of sensitive controls, simulated widget taps, or imitation of credential/unlock controls. |
| **10. Read context and reply from a notification** | Show bounded recent messages only from the exact conversation. Label previews as previews. Keep the composer above the keyboard on short screens. If the source exposes a verified reply capability, tap to send the exact draft and distinguish handoff, accepted, and delivered. Otherwise offer an honestly labeled source handoff. | No fabricated history, recipient by title alone, automatic sends, silent retries after unknown outcome, or use of unofficial private transport. |

Pass in a deterministic fixture with fake providers first. Then use one real signed-in source with user-approved access and verify counts and outcomes without exposing private records. A second source must work by configuration alone before calling the framework generalized.

### Native capability verification

Use the OS's visible packages, public HTTPS links, and publisher-provided shortcut or widget metadata. A route that resolves to a package
is only a **candidate** until an interaction check confirms the specific screen. An installed app is not proof that its account is linked.
Invalid or stale bindings degrade to an honestly labeled app-only handoff or go away when the app is removed. Fixture replay should cover
no location permission, still at home, departure, arrival, an expired signal, an unavailable route, a removed app, and restart/duplicate events.
No app should open on a trigger alone.

On the S9, Android resolved the regional Lyft Bike scan link to the installed app. Camera landing remains unverified. DOOR exposed its
[Android widget](https://support.door.com/hc/en-us/articles/39996925411735-Setting-up-the-DOOR-widget-on-Android), but no direct door-opening
screen link was verified; the safe fallback is opening the app. Neither is a pass for Agent authoring or a location trigger.

### Widget suggestions are not widget placement

Discover providers and sizing/configuration metadata through the [Android app widget host APIs](https://developer.android.com/develop/ui/views/appwidgets/host).
A contextual suggestion neither allocates nor binds a widget. Only the user's Add action starts the Android bind and provider configuration flow.
Keep provider-supplied views and interactions within the Android host, with unlock and profile boundaries, and clean up removed or cancelled
instances. Rank only eligible, relevant options; dismissed suggestions should not keep coming back. A Lumo-generated calendar card
uses already authorized local calendar evidence and is clearly not a provider widget. Official discovery plus hosting is not shipped.

### The same authored messaging workflow serves Home and Agent

Agent inspects what a newly connected source can actually do and identifies its content capabilities from the evidence,
not its brand name. For a messaging source, Agent can propose a bounded thread reader, relevance skill, and Home
interaction together: learn from deliberate opens, replies, and corrections, compare an edited ranking on a replay,
and build a card with an honest preview or conversation and a permitted action. If a capability is missing, surface that
limit rather than substituting another chat or presenting an app launch as delivery. A Home card is one client of this
workflow, not a separate implementation.

“Reply to all unread” in Agent should reuse the same source enrollment, exact conversation lookup, and bounded context.
Show the resolved scope, recipients, drafts, and exclusions together for review. A reviewed batch is a set of independently
bound exact drafts: a supported transport may accept one while another is stale, unavailable, or has unknown outcome.
Never silently retry or treat a handoff as delivery. For personal WhatsApp Web, the current reader provides a list preview,
not an exact thread or a supported inline sending transport. Prove the generalized authoring flow on a second messaging
source or a configurable provider fixture, plus real-device verification only for actions the user has authorized.

## Observability is an acceptance requirement

Record a redacted run receipt using stable opaque IDs: workflow/revision, trigger reason, evidence window, state transitions, stage kind, counts in/out, skip/rejection reasons, cache hits, retries, queue time, duration, model role and token count (cost only when known). Include the next due time and permission or availability failures. A person's local inspector can resolve a source label without putting that label in exported traces.

Don't log message bodies, search queries, prompts, cookies, credentials, account details, raw URLs, or draft content. Bound retention and make debug export inspectable. Matchers and cache hits should be measurable without a model call. Compare costs and elapsed time on equivalent replays; measure event-to-visible latency separately from scheduled-read lag. Replaying the same revision should reuse a decision and never duplicate a local draft or external action. A failed stage needs an actionable reason, not a generic success or an endless retry.

## Current release boundary

The shipped pieces are editable starter importance rules, the existing permissioned reader and decision model, source-action previews, and more transparent Mind views. The ordered per-source workflow runtime, generic trigger authoring, and unified run/cost inspector above are not enabled yet. The general design and its hero flows come before integrating the next implementation.
