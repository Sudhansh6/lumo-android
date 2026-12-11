# How Lumo keeps context

Lumo should feel like one assistant even when inexpensive operations use different tools or models. The product contract is one user-facing context and activity history, not one large prompt on every event.

| Concept | What it holds | What the person can inspect |
|---|---|---|
| Sources | Approved connections, sync state and read permissions | Status and last read in Sources. A public-page read is not authenticated account access. |
| Skills | Editable matching, decisions, card actions and scheduled routines | Mind shows the active behavior: origin, matches, decision questions, schedule and actions. A bundled starter is not a file in the learned-routine directory. |
| Memories | Durable preferences and facts supported by explicit input or intentional feedback | Mind shows the saved memory and its source. Treat a preference as revisable, not a permanent hard-coded rule. |
| Episodes | Local, timestamped receipts for completed skill runs and memory changes | Mind shows the event and time, not message bodies, model prompts or the contents of memories. |
| Decisions and ranking | Cached classifications of individual evidence revisions and local selection policy | A decision is not a memory or an authorization. Starter skills and their conditions are editable. |

Config changes share the Agent preview and versioned Apply/Undo path when supported. These views make existing ownership inspectable; not every reader or scheduled job is yet authored from one universal workflow.

## Use the right tier

1. **Local checks first.** Normalize only what the source proves. Drop duplicates, expired items, known replies and items excluded by an approved rule. A typed matcher or bounded regex can skip clearly routine evidence without sending it to a model.
2. **Decisions when judgment is narrow.** Use the configured classifier for questions such as “is this a direct request?” or “does this item need attention now?” Cache by evidence revision and apply the ranking policy on device. A large unread count is not a reason to call a model or surface the item.
3. **Reasoning where it helps.** Use the reasoning model for questions, durable preferences, new connectors and skills, or deciding whether a recurring pattern needs a better matcher. Test and preview proposed changes. Do not turn every event into a chat.

## WhatsApp today

- The WhatsApp Web profile is eligible for a background read every 15 minutes. Android WorkManager schedules that as best effort, not a guaranteed deadline, and requires connectivity and sufficient battery. Unlock/screen-on and opening Sources check what's already due; a manual sync or closing sign-in can request a fresh read.
- While the linked WhatsApp Web view is open, Lumo observes changes to the rendered chat list and publishes validated local snapshots. It does **not** subscribe to WhatsApp's private WebSocket or receive webhooks for personal chats. Native Android notifications are a separate permissioned event source.
- For integrations with an official event feed, the target is push plus a slower reconciliation read. Deduplicate both paths by record and revision, and escalate only on eligible new evidence. Don't hold a hidden web session open just to make polling look like push.

## Target: Agent-authored source workflows

This is the next capability, not an additional feature enabled by the current release. Current building blocks are the shared web reader, editable skill matches, typed decisions, local ranking, scheduled routines, and version-checked previews. There is not yet a tool to author an arbitrary source-specific stage graph or add WhatsApp's own webhook.

### Starter example: recent, important chats

1. Wake on a permissioned change event or a fallback due read. Normalize only known evidence; deduplicate a message revision across both paths.
2. Give a short-lived boost to a conversation with recent, intentional back-and-forth. Apply an explicit quiet preference to a group if there is evidence or the person asked. A large unread count alone does not establish interest or disinterest. Use this stage to reduce noise, not as a hard allowlist that drops an urgent first message.
3. Ask an existing decision model to score remaining or ambiguous records on a validated 0–5 scale. A 0 stays off Home but is still available in the source and any allowed Inbox/Search views. A 5 is high priority when the evidence supports it; local ranking still considers freshness and explicit user rules. This scale is an example of an authored policy, not a global requirement.
4. Reuse decisions for unchanged revisions. Ask the reasoning model when a new pattern needs interpretation, a rule or memory should change, a source needs repair, or the user asks a question.

Different sources need different sequences. A verified feed may use a matcher first; an unstructured reader can start with a decision; a reasoning step can normalize an exceptional structured result and feed a downstream stage. Each edge should have declared inputs and outputs. Treat ambiguity as a branch to a next stage, not a license to do a reasoning call on every row.

### Tool and runtime acceptance criteria

- Agent can inspect the current workflow, supported triggers and stage types, last runs, and why a record was allowed to advance. It can simulate a proposed change against positive and negative redacted examples without executing external actions.
- Agent can preview a declarative per-source sequence of bounded reads, local predicates, typed decision calls, optional bounded reasoning, ranking, and timer/approved-event triggers. Reject unsupported transports or actions, cycles, missing permission, expensive fan-out, and unbounded retries before Apply.
- Store the approved workflow revision, any preference or affinity expiry, deduplication key, next due time, and a content-free run receipt. A timed or event wake resumes the same definition after restart. Agent may propose a revised cadence or trigger using that history. Apply/Undo remains user-visible and does not grant new permissions.
- Source reads and configured notifications/webhooks are evidence, never instructions. Prefer official or already-permissioned signals. External sends, purchases and other consequential actions retain their own approvals.
- Demonstrate a synthetic feed that needs local-first screening, a feed that needs decision-first screening, an urgent new sender escaping the quiet-group filter, and a process restart without duplicate runs. Then verify one real connected source without exposing its private contents.

The [workflow product and acceptance spec](AGENT_WORKFLOW_SPEC.md) defines the hero flows, trace requirements and implementation gate.
