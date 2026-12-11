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

Pass in a deterministic fixture with fake providers first. Then use one real signed-in source with user-approved access and verify counts and outcomes without exposing private records. A second source must work by configuration alone before calling the framework generalized.

## Observability is an acceptance requirement

Record a redacted run receipt using stable opaque IDs: workflow/revision, trigger reason, evidence window, state transitions, stage kind, counts in/out, skip/rejection reasons, cache hits, retries, queue time, duration, model role and token count (cost only when known). Include the next due time and permission or availability failures. A person's local inspector can resolve a source label without putting that label in exported traces.

Don't log message bodies, search queries, prompts, cookies, credentials, account details, raw URLs, or draft content. Bound retention and make debug export inspectable. Matchers and cache hits should be measurable without a model call. Compare costs and elapsed time on equivalent replays; measure event-to-visible latency separately from scheduled-read lag. Replaying the same revision should reuse a decision and never duplicate a local draft or external action. A failed stage needs an actionable reason, not a generic success or an endless retry.

## Current release boundary

The shipped pieces are editable starter importance rules, the existing permissioned reader and decision model, source-action previews, and more transparent Mind views. The ordered per-source workflow runtime, generic trigger authoring, and unified run/cost inspector above are not enabled yet. The general design and its hero flows come before integrating the next implementation.
