# Lumo: code map

This is the current launcher, not an implementation claim for the full Mind design. Start with the first table; the rest is a trace of what actually happens.

| Layer | Where to look | What it owns today |
|---|---|---|
| Interfaces | `MainActivity`, `Home*`, `Search*`, `AskScreen`, `Live*`, `Notes*`, `ConnectorScreens`, `MindScreen` | Home and Focus, search, chat, voice, notes, sources and settings. Screens render local state and collect input. Some still invoke feature code directly. |
| Ingress | `LumoNotificationListener`, `NativeNoticeIngress`, `ConnectorSync`, `EmailSync`, `CalendarSources` | Android events, account or website reads, polling and sync. A notification is evidence of a post, not proof that a provider message is unread. |
| Mind | `MindClient`, `MindDeviceRuntime`, `MindWork`, `MindReasoning`, `MindSourceJobs`, `MindMemoryJobs` | Local dispatch for selected commands, durable job admission/recovery, reasoning permits and shared source, Home and memory work. The Pi runtime is packaged in the app; Android still performs the actual effects. |
| Decisions and learning | `SkillEngine`, `HomeSignalPolicy`, `HomeRefresh`, `HomeWakeBudget`, `WebSourceCadence`, `MindLearning`, `MindRuntime` | Local eligibility and ranking, model-backed classification where approved, memory curation and bounded timing rules. Home wake, scheduled website eligibility, and model eligibility share `MindPolicy`; fully adaptive routing remains open. |
| Connectors and actions | `AuthoredConnector*`, `MindReaderAuthor`, `WebSites`, `WebSources`, `LauncherCueGate`, `LauncherCueActions`, `NotificationTap` | Read and validate scoped sources. Resolve exact actions against current evidence. A read or suggestion is not permission to send, book or unlock. |
| Data and presentation | `SearchRepository`, `UiConfigStore`, `MemoryStore`, `ViewComposerFloor`, `ViewComposerRender`, `assets/skills/` | Indexes, preferences, memories, reviewed rules, typed cards and starter skills. Home is a projection, not the owner of the underlying records. |
| QA and release | `app/src/test/`, `app/src/androidTest/`, `docs/test/`, `app/build.gradle.kts`, `CHANGELOG.md` | JVM contracts, Android tests, browser fixtures, physical-phone checks and release configuration. A fixture pass is not a live account pass. |

Most Kotlin is under `app/src/main/java/com/sudhansh6/lumo/`. `assets/connectors/` holds web reader code; `assets/mind-device/` holds the packaged runtime. Repo documentation and acceptance requirements are under `docs/`.

## Current paths, in pseudocode

```text
Chat.submit(text):
    show local SearchRepository results
    if MindClient recognizes a supported local request: return local result
    otherwise AskSession builds context, then requests a MindReasoning permit
    stream provider output only under its existing privacy and consent checks
    show tools or proposals; apply reviewed changes through the host

Voice.turn(input):
    offline: try shared local commands and voice-specific tools
    hosted: ask Mind for a permit to open the provider connection
    audio and the live conversation stay in the voice pipeline, not the job ledger

AndroidNotification.post/update/remove(post):
    reject summaries or own posts; collapse duplicate evidence
    redraw eligible feed data immediately
    for a reviewed native workflow: batch a Mind Home review
    Home reconciles actual active posts; removal can withdraw an exact cue

Sources.refresh(connection):
    Android schedules work for that exact connection
    Mind admits/checkpoints supported website jobs
    connector revalidates scope and collects the permitted evidence
    approved public reader runs locally; a layout mismatch can stage a repair
    save outcome and invalidate Home/Search
    signed-in site discovery/repair is not wired end to end

Source.commit(before, after):
    compare changed rows and the current link/reader/access state
    publish one local evidence invalidation; sync progress alone is not evidence
    Home and Inbox reread current source data; Mind persists and batches the review
    a new event cannot be absorbed by an already checkpointed review after restart

Home.render(focus):
    resolve current scoped evidence and freshness
    run local eligibility, rules and existing decisions
    render useful cards; resolve exact actions again at tap
    separate background work can classify approved items or reason on an approved budget
```

## Simplest target: one Mind, several interfaces

```text
on trusted input from Chat, Voice, Home, or a source:
    identify origin, scope, permission, freshness and exact evidence
    persist a job only if work survives the current interaction
    try local script or rule; use a small decision model for approved ambiguity
    spend reasoning only for planning, learning or repair worth the wake
    test changes against held-out evidence; stage and review as needed
    record outcome without payloads or secrets
    update UI from committed state; exact consequential actions still need approval
```

The background Mind's work history is separate from a person's Chat history, but both should refer to the same saved knowledge and capability revisions. Pi is the execution/recovery mechanism, not a policy engine by itself. Do not add a framework per interface or background workers per website.

For a new source, the Mind should inventory only capabilities it can establish: Android posts if accessible, an official subscription if documented and approved, or a scoped reader with bounded refresh. An event is a hint that can wake or re-rank; it does not grant access to content. Configurable local rules should handle freshness and dedupe immediately. The classifier or LLM only sees data cleared by the privacy boundary. Measure freshness, duplicates, time and model cost using content-free receipts.

**Async admission:** the runtime services one short ledger transaction at a time. Explicit Chat and Voice reasoning and the local Mind check use an interactive lane; routine jobs still get a turn under sustained interactive load. Queued transactions cancel with the caller. Browser and model work execute outside the admission queue. Existing durable source and Home workers own their checkpoints and coalescing. Scheduled website work and sign-in continuations now use the same per-source jobs as Chat and Sources. An exact website has one writer; two anonymous downloads can overlap. The offline reader parser and shared signed-in browser are each serialized. Phone acceptance is tracked in R55.

**What still isn't unified:** free-form client routing, long-lived adaptive wake decisions, learned capability selection and authenticated reader authoring/repair. The bar is a previously unseen source, a learned reader tested and repaired without an APK update, a fresh exact Home cue, and repeatable local execution after restart. Test a non-messaging source too so WhatsApp cannot become a special case.
