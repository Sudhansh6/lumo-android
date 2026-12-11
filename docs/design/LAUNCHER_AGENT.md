# One Agent maintains Lumo

## What breaks today
Chat previews write revisioned launcher configuration through InterfaceTools. The
Orchestrator already handles events and schedules workers, but HomeRefresh
subscribes independently and can lose its pending refresh across process death.
Home renders locally and originally had no default notification age limit; a
notification left active in Android can outlive its relevance. Cached semantic
answers are about the evidence revision, not the current day.

## Contract and rollout
1. **Share ownership, not a prompt.** One orchestrator accepts launcher work.
   Chat approves versioned desired state; notification, source, clock and boot
   signals ask the same maintainer to reconcile current state. Home remains a
   fast local projection. A classifier is a worker, not a second agent.
2. **First slice: Home.** Persist one coalesced generation of pending
   reconciliation and its last completed config revision. Save before wake,
   acknowledge only that generation after successful work, and retry unfinished
   work on the next event or process start. The ledger stores only counters and
   fixed reason flags, never message contents, URLs, or account IDs. Repair is
   idempotent; this is not an exactly-once promise for cloud calls.
3. **Freshness.** Native notifications and web notification previews default to
   48 hours from original post time. No deletion, Android dismissal, or change
   to Inbox or Search. Explicit future travel/reminder evidence can survive
   until its start. An approved per-source override can change or remove the
   default. Relative rule copy can opt into an evidence-local-day boundary;
   re-evaluate the display window at midnight without requiring a new answer.
4. **Next migration.** Make connector and native action definitions revisioned
   resources of this same maintainer. Workers return typed result codes; the
   agent proposes a bounded repair against the current revision, verifies it
   on fixtures and provider-supported read-only paths, and can roll it back.
   The generic runtime owns permissions, schema validation, retries and
   restart recovery. This slice does not add connector authoring or arbitrary
   native app control, and existing workers continue to run as before.

## Demo and acceptance
- Put a synthetic current and a seven-day-old post in the source feed. Home
  shows the current one by default; Inbox's input remains intact.
- Agent: “Only show the last six hours of notifications on Home.” Preview
  the typed change, verify no mutation before Apply, then use the normal
  revisioned Apply path. Home uses the new cutoff without a model call.
- Recreate the maintainer store with unfinished source work. A connector
  event joins that work. Verify the same saved policy revision is acknowledged
  and a newer wake that arrived during the run is not discarded.
- Validate exact cutoff, local midnight, new posts, explicit future evidence,
  overrides, no private data in the work record and rejection of stale edits.
  Use synthetic inputs and run the Android build and existing unit suite.

## Maintainer acceptance for Sources and native bindings
The end state is one durable resource record, not a set of named chat flows:

- **Desired state:** resource type and stable key, approved source scopes,
  revision, tested definition, bound action capabilities and rollback pointer.
- **Observed state:** last good revision, last verified result, failure category
  (e.g. schema changed, provider sign-in needed), next eligible retry.
- **Execution:** denied capabilities fail closed; untrusted records are data,
  not prompts that can grant access. Validate the candidate on synthetic
  evidence before touching live data. Preserve the previous working revision
  until the new one passes. Coalesce repeated failures and back off.
- **Unseen-source demo:** point Agent at a read-only test feed it has never
  seen. It authors a connector, returns a precise preview, and after approval
  syncs an exact record into the index with its supported open action. Change
  the test feed’s schema. A background failure resumes the same maintenance
  record after restart, and Agent repairs and verifies the same binding
  without a new chat turn or APK. If the provider cannot open the exact
  record, show the authorized local record or an explicitly labeled Open app
  fallback. A generic launch does not count as passing.

Run the implemented slice with `./gradlew :app:testDebugUnitTest`; then use
`python3 docs/test/render-launcher-maintenance-demo.py /tmp/lumo-demo.html`
to replay the two rendered snapshots from the retention test.

## Reader and handoff implementation

Agent can now preview a row/title/link mapping for a website already enabled in
Sources. A second, reviewed mapping is optional. Both are data (simple read-only
DOM selectors), not executable scripts. On a source wake, the existing connector
worker checks the primary and then the backup, verifies unique same-origin record
links, and keeps the last good data if neither matches. The applied mapping and
observed outcome survive restarts. Search indexes by exact link identity; a
local Home rule can show and open that same record. This does not discover a new
mapping from arbitrary broken pages or install Android app plug-ins.

Agent can also preview Home expiry for one installed app, connected email
account or enabled web source. The override changes Home only, not source
retention, Inbox, or Search. On tap, directions prefill the grounded place;
a live notification can use its exact native open/reply action, and synced
email without that action opens the authorized local message instead.

See [day acceptance matrix](../test/DAY_TO_DAY.md) and
`python3 docs/test/authored-reader-browser.py --chromium /path/to/chromium`.
A replay pass is not a live native-provider or S9 pass.
