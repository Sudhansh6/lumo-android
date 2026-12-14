# Lumo changelog

## Unreleased

- Learned website readers preserve a verified record date for Home. Reading an undated or older page again no longer makes it look new.

- Eligible public websites can open the Mind’s read-only reader review from Sources, using the same Apply and Undo rules as Agent.

- Website and mail changes reach the durable Mind queue even when no screen is listening for updates.

- A website refresh keeps eligible Home cards visible while it checks for changes. An actual sign-out, reader failure, or withdrawal still removes the affected cards.

- A new context change no longer inherits the heartbeat or other wake reasons of an older job that finishes or recovers just before it.

- Mind → Clients and wakes shows recent client activity and what woke the Mind, including heartbeats and context changes. It records outcomes locally without storing prompts, messages, or source names. Ordinary search and UI redraws do not create a wake.

- Website and mail updates now wake the same Mind-to-Home path when committed evidence appears or is withdrawn, including an unchanged sync after reconnect. Routine progress and duplicate reads do not trigger another review.
- A new source event arriving while the Mind recovers an older Home checkpoint now gets its own reconciliation instead of being absorbed by the older job.

- Agent keeps its working conversation on the device instead of automatically filing each answer in Journal. Use Save to Notes and clear to keep a copy, or Clear chat to start over. Home distinguishes the ongoing chat from Notes pages.
- Agent follow-ups don't add another search panel. An explicit search from Home still shows matches. Send works with the keyboard composing, and a trailing colon no longer gets in the way of a local lookup.

- Hiding the keyboard no longer closes Search. Only the visible pager screen handles Back, and Agent uses consistent spacing for messages and previews.

- Journal has a Chats button that opens the same saved conversations as Chat history, without running the original search again.

- Not now dismisses the current card, not future items from the same sender. Repeated deliberate dismissals gently lower the priority of similar items in that source; scrolling stays neutral.

- A website refresh that already saved its result no longer flashes back to “refreshing” while the Mind recovers its acknowledgement.

- Saved conversations show original app and settings result summaries without rerunning Search. Journal opens saved chats in a read-only conversation view; personal search results and live actions are not replayed.

- An approved Home rule can now offer a review of an exact official Android widget. Android still handles adding it; no home-arrival trigger or unlock behavior is added.

- Scheduled website checks and refreshes after sign-in now use the same saved jobs as manual refreshes. Independent public pages can download in parallel without delaying Chat or sharing a signed-in browser.

- Moved the Mind health check into Settings → Diagnostics. Agent replies keep paragraph and list breaks and avoid unnecessary technical status details.

- Interactive Chat and Voice reason requests can move ahead of queued background steps in the on-phone Mind. Source downloads and model streams do not hold the Mind admission queue.

- The Mind decides when a routine website refresh is due. Sync progress still updates Sources, but only changed evidence wakes Home.

- Home classification and deeper reasoning now use one Mind rule for source permissions and freshness. Quiet updates still avoid deeper reasoning. Chat and offline voice use the same local entry point for Mind checks.

- Normal Sources no longer offers a second sign-in for a connected website. Existing connections are unchanged. The experimental website layout check remains available in development builds and never reads messages or sends anything.

- An on-device Home source rule now covers both automatic decisions and reasoning. Public authored reader records stay local in both paths. Home reasoning sends only intentional feedback tied to eligible redacted items, not a global list of attention keys or passive impressions.


- The Mind learns a slower schedule separately for each public reader after three unchanged routine refreshes. New results or a different reader reset the schedule. Sync now is unaffected, and signed-in or native event-driven sources keep their own cadence.

- The public browser diagnostic can explicitly test a source’s existing desktop-site profile and distinguishes same-origin path changes from redirects to another origin. This does not sign in or enable a connector.

- A due public authored reader runs through the same on-device Mind job as a manual refresh. If the saved mapping stops matching, the Mind can derive a replacement from the same anonymous page and save a review proposal. Agent reviews it with “review reader repair for [source]”; nothing is installed without Apply.

- Agent can check a supported source’s public sign-in screen in a fresh phone browser without opening an existing session. It reports a visible sign-in gate, a browser warning, a blocked redirect, or an inconclusive result. It does not connect an account or test signed-in features.

- Native notification repaints and duplicate posts with the same source evidence redraw immediately without waking the Mind or starting an email refresh. New, changed, and withdrawn evidence retains its existing wake path.

- Agent can review a per-source on-device Home ranking rule without a model call. Applied rules skip automatic decision-model calls for that source and stop reusing old model results in Home; Undo restores the previous setting. No change to provider grants or other clients.

- Sources can link an explicitly labeled practice site and review, apply, refresh, undo, or unlink its locally learned reader. Unlink revokes reads and checks that the isolated test storage is clear. Live sources and existing browser sessions are unchanged.

- Add a synthetic signed-in reader check in Chat: review a mapping learned from a practice site, apply it, refresh in a cold isolated browser, then undo. It does not connect a real account or change production reader behavior.

- Hosted Voice opens its existing provider connection through the same durable on-device Mind plan as Chat and Home. The existing microphone and provider grants still apply; speech and transcripts never enter the plan.

- The Mind now learns when routine source updates are uneventful. It spaces out those background checks after repeated no-change results and resets after useful work. Foreground, timed routines, config, and arrivals keep their own scheduling; live Home content still uses the immediate local path.

- Chat, preview repair, and Home use one durable Mind plan before an approved reasoning stage can call the existing provider. An interrupted plan cannot issue its permit again. Prompts, model output, and grants stay in the existing Android privacy pipeline; local actions do not start reasoning.

- Chat and offline Voice can answer “what do you remember about …?” from the same current memory store used by the Mind’s curator, without a model call. Expired or deleted memories aren’t returned; a Focus can’t read the global memory store through this command.

- Batch routine Home wakes and reuse the offline Mind process during an active job. Chat, offline Voice, Mind Learning, and the nightly schedule now share the real on-device memory review job. Learning pauses invalidate pending reviews; no new provider calls.

- Background Home maintenance now resumes in the same on-phone Mind that handles website refreshes. The existing default rendering stays immediate; the background job checks the launcher revision and records completion before advancing. Existing provider, privacy and cost limits remain in force.

- Chat, offline Voice, Sources, and a web notification’s Home detail can request the same local website refresh. Chat and offline Voice can check the result for the exact linked website. Duplicate pending requests share one job; ambiguous names and external URLs do not grant access.

- Manual website refreshes now run as resumable jobs in the on-phone Mind. Sources and Mind Activity show the latest job outcome; Chat and offline Voice can read it without a model. Periodic reads, automatic parser authoring, and general conversation routing are unchanged.

- Route production Home notification reviews through the on-phone Pi Durable conversation. Save typed source-refresh and approved Chat edit checkpoints to the same Mind without a model call. Chat, Voice and Mind Activity can report those local receipts. Normal reasoning and source repair are not migrated yet.

- Package the exact Pi Durable runtime in Lumo. A local health check verifies a synthetic result in persistent Android-backed storage without USB, a companion host, a paid model, or access to sources. This does not yet replace normal Chat or background routing.

- Show phone calendars directly in Sources. Distinguish permission, sync, and provider problems and refresh the list after coming back from Android settings. Each account still needs an explicit opt-in.

- Keep Add Gmail available for additional accounts. Android chooses the account, Lumo verifies the mailbox before linking, and any existing IMAP connection is preserved. Show actionable errors when the Gmail profile request fails.

- Analytics shows cloud-call failure rates with sample counts and separates stopped calls from restart interruptions. Diagnostics surfaces frequent recorded errors and keeps the Android snapshot separate. No new data collection.

- Lumo’s Mind now opens to Activity, Learning, and Skills instead of internal folders. Activity shows recent memory changes and completed skills without their contents. Existing data and controls are preserved. The Pi Durable USB pilot controls are developer-only.

- Added a synthetic browser acceptance probe for thread identity, private-attachment placeholders, layout drift, and reviewed send previews. No change to live messaging.

- Added an opt-in USB pilot in Mind that connects to actual Pi Durable with a pinned HTTPS certificate and encrypted local pairing token. Only synthetic test events are supported; no access to notifications, profiles, or browser effects is granted.

- Track an opted-in native notification workflow in the background without calling a model. Duplicate observations do not create another background receipt; Mind, Chat, and offline Voice can read the result. This is local groundwork, not a connected Pi Durable deployment.
- Added the Mind acceptance plan covering process restart, client isolation, security gates, and device evidence.

- Added repo standards for shared launcher typography, spacing, dividers, and contextual light, plus the hero-flow and trace requirements for Agent-authored workflows. These are design and migration guides, not claims that every existing screen or workflow has been migrated.

### Home and messages
- Chat can offer a clearly labeled app launch for short installed-app requests with typos or initials. An unverified in-app screen is never presented as a deep link.
- WhatsApp Web no longer mistakes numbers in a preview or hidden unread labels for an unread badge. Older previews stay searchable and are rechecked before showing Reply.
- For an explicit trip Focus, review the title, destination, and date range before creating it. Saved-source matching keeps dated bookings outside the approved trip scope out.
- Keep an eligible blank Home contact long enough for Android to deliver the rest of the swipe when WebView declines the initial touch. Existing taps and controls retain their routing.
- Expire WhatsApp Web previews on Home at the source’s 24-hour deadline, even when offline ranking uses a longer window. Stale actions cannot open a replaced preview.
- Keep one fast return swipe when a Focus preview lands before the new tab finishes loading, and apply it only if the current Home tab still matches.
- Focus shows whether it is checking saved sources, found no eligible items, or is paused. It does not start a new connector sync just because a Focus was created.
- Apps → Official widgets shows installed Android widget providers and uses Android’s bind/configure flow only after you tap Add. Placements are scoped to Home or the selected Focus; ordinary Home does not embed them yet.
- Share Focus tab order and selection between Home and Notes. Empty Focus backgrounds and compact tab strips accept swipes; the Notes composer and scrolling strips keep their own gestures.
- Honor explicit Includes when collecting items for a broad Focus without matching unrelated items by the broad title.
- Native notification previews can show a bounded excerpt of the earlier messages included by the posting app. They label it as partial and do not change reply delivery or WhatsApp Web history.
- Agent can preview one app’s active-native notification freshness and reply-ready ranking, with Apply and Undo. Home and Agent use the same exact notification evidence. This is opt-in and does not add an unread inbox or a send capability.
- Dock the notification reply field above the keyboard and give the message preview its own scroll area. WhatsApp Web drafts still open the chat list to send; the latest captured message is not a thread transcript.
- Keep live read and reply evidence intact when the web reader is visible. Home no longer restores cached live message cards before it can check the source again. This does not delete any source history.
- Home ranks fresh, actionable messages instead of treating an unread count or a busy group as a priority. Confirmed replies and changes to a chat’s read state remove the corresponding suggestion without deleting already indexed history from Inbox or Search.
- Message importance is an editable skill, informed by intentional actions and explicit preferences. Recent direct messages can still surface offline. Agent can tune Home freshness by source without changing what is stored.
- Home is the only default tab on a fresh installation. Existing Focuses are kept. Home and Focus use the same scoped Journal editor, and nearby Focus pages now track horizontal swipes and settle in both directions.

### Agent, Mind, and Sources
- The synthetic browser isolation and reader checks now use a separate cold browser directory per linked source. Named WebView profiles aren’t used for these checks after a fresh-profile isolation test failed on the S9. No accounts, sessions or source connections are modified.
- Added a local check that learns and repairs a read-only mapping inside a synthetic signed-in browser profile. It requires the exact current session and does not save a reader or open any real account.
- Signed-in reader authoring for existing accounts is still disabled.
- Lumo can propose a reader from a linked static public website without a paid model or a new app build. The preview shows how many records passed validation before Apply; Undo restores the previous reader. This does not use signed-in sessions or support WhatsApp Web.
- Chat can propose a local, reviewable evidence rule for Reply on a connected web messaging source. An applied rule is used on the next foreground or background scan without rebuilding the app. It narrows the existing reader; it does not author a new connector, discover browser structure, or send messages.
- Submit once from the launcher or conversation to see local search results alongside the Agent reply. Typing stays a draft and no Search/Ask toggle is needed.
- Mind shows recent runs for the shared opt-in native notification workflow. It records local timing and aggregate outcomes, not message text or raw source identifiers.
- Show recent Past Chats closest to the bottom composer and restore supported app suggestion cards without running them.
- Separate ride website sign-in, app handoffs, and web fare links. Ask for a missing destination instead of treating a vehicle category as a place.
- Mind shows the active content of a skill: matching rules, classifier questions, schedules, prompts, and actions. Episodes describe completed memory changes and skill runs. Built-in, Agent-edited, and learned skills no longer look like one empty disk folder.
- Agent can preview a source’s button order and visibility with Apply and Undo. That changes presentation only, not permissions or execution; required login and unlink remain available.
- Sources distinguishes an accessible public page from a login barrier and offers manual sign-in when the reader verifies an account affordance. Online account access is never inferred merely because a page loaded.
- Fixed a crash shared by the website reader and recipe runner when a page-finished callback hit a detached WebView. WhatsApp chat-list parsing and generic webpage reading are separate from authenticated order parsing.
- Documented the event-plus-reconciliation model and the distinction between simple filters, decision models, and reasoning.
- Agent opens full-screen after submit. Model setup is organized around Small, Reasoning, and Classifier, with transcription and live voice separated.

### Actions and navigation
- Maps and supported Uber links prefill the selected destination. Plans and ride previews don’t start navigation or book rides. Notification actions distinguish exact-item opens from generic app launches.
- Added a direct Home Settings shortcut and a consistently visible Add Focus button. Notes now has a swipe handle and a Back to Home button that don’t compete with Lumo’s Home shade.
- OpenUI supports local interactive controls without an extra model turn for each tap. The launcher recognizes supported intent words before submission.
- Replaced the flying dot with a subtle amber light at the edge of Needs you. The light is absent on a quiet Home; it never promotes an item or starts another model call.

### Not yet supported
- The generic Amazon website reader is not an authenticated Your Orders parser. Amazon order and return suggestions are currently based on other available evidence, such as email or notifications.
- Android still controls the true top-edge gesture and can temporarily reveal its native status bar.
