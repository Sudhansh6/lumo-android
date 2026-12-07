# Web connector (Settings → Sources)

## The reader process (:connector_web)
- **Surface.** The off-screen reader is never larger than this phone's screen (`ReaderViewport`, at most 3200 px a side), with a wide viewport and overview mode. A 1280×2400 CSS viewport at density 3 (3840×7200 px) CHECK-crashed Chromium's compositor (SIGTRAP, 19 Nov). Long virtualized lists are read by scrolling: each pass reads the rendered rows, then moves only the list's own scroll container (`generic.js` `scroll` hint, `ListScroll`, up to 8 passes, until nothing new).
- **Crashes.** Every WebView in :connector_web handles `onRenderProcessGone` (returns true, destroys that WebView). The runner retries the same site once after 5 s, then records "The page reader crashed; Lumo tries again at the next sync." If the whole process dies (a native crash), the worker notices that :connector_web is gone, retries the unfinished sites once, and records the same cause with `WebSource.crashedAt`. Sources shows **Reader crashed** with the time.
- **Connectivity.** Reads follow the default network, never a pinned Wi-Fi `Network`. Unvalidated, captive or partial connectivity shows **Waiting for internet** (even if Android also reports `VALIDATED`). Waiting sources and mid-read transport failures return WorkManager retry (its network constraint alone admits captive and partial networks) without advancing the source's refresh interval or last-success timestamp. Saved items and sessions stay intact. TLS, HTTP/authentication, page and reader errors remain errors; no proxy, DNS or service-worker settings are changed.
- **5 Dec diagnosis (read-only).** The default Wi-Fi was validated **and partial**, with captive-portal history. No UID restriction or configured global proxy/PAC/Private DNS was found; reader PID 12828 tracked the default network. Detailed reader errors had rolled out of logcat, so interception, stale routing and service-worker failure remain unproven. Confirmed code defects: reset/closed/refused errors blamed the site without checking connectivity, and the worker returned success without a connectivity retry. Device recovery remains unverified.
- **One session.** Sign-in/QR (`ConnectorLoginActivity`), the runner service and the init provider all run in :connector_web with the single `connector_web` data-directory suffix, so cookies and IndexedDB (where WhatsApp Web keeps its link) are shared. Nothing clears that profile wholesale; only an explicit Unlink forgets that one site's cookies and storage.

## The Sources screen
One list built only from the registries (`SourceRegistry.kt`; no hard-coded or legacy rows): **Connected** (Web sources, Email accounts, imports already made), then **Add a source** (suggested sites from `sites.json`, Gmail with this phone's Google account, other email over IMAP, a website, ChatGPT export, Notion or file export). Each row shows its live state (Linked / Following / Not linked / Syncing… / Waiting for internet / Error / Imported), the item count, the last sync, the cause in plain words when something is wrong (`WebSource.error`, `EmailAccount.error`: e.g. "No internet connection.", "The server refused the app password: …", "The Gmail API isn't turned on in the Google Cloud project"), and one primary action (Link with QR, Sign in, Use this phone's Google account, Allow Google access, Add email account, Enter new app password, Add website, Import export, Sync now), with Folders / Unlink as plain actions. A sync still marked running after 15 minutes shows as an error ("stopped before it finished"), never "Syncing…" forever. The screen re-reads every 4 seconds while visible and on bus events.

Lumo uses the Android system WebView for generic HTTPS sites, Android providers for supported on-device data, and a read-only IMAP client for accounts explicitly added to Sources. There are no third-party companion APKs or per-site scraping scripts. Some sites, including ChatGPT, cannot be added to scheduled Web capture.

## How it works

- **Add.** In **Settings → Sources**, enter an address. Alternatively, share a link from any app and choose **Follow in Lumo**. Only `https://` URLs are accepted. The fragment and any user name or password in the URL are removed; query strings are kept because many pages need them. Each URL is one source with a stable ID (`w-` plus a hash).
- **Sign in.** **Open website**, **Sign in**, and **Link with QR** open the source in Lumo's isolated WebView profile (`:connector_web`). **Open website** is available for generic sites even when their public page synced successfully. You use the site's own sign-in page; the bar shows the host you are actually on, including after redirects. Lumo never types, clicks, or stores passwords; the site's cookies stay in that profile. Google account pages refuse embedded WebViews, so they are not loaded. **Done** re-reads the URL you added, not whichever page you last visited.
- **Read.** A short-lived foreground service loads each source in an off-screen WebView with a phone-sized viewport. `assets/connectors/generic.js` returns only readiness, a sign-in signal (a visible password field on a short page), and the rendered HTML. `WebReadable` (pure Kotlin) uses a Readability-style score to find the main content and extracts:
  - the title and publish date (meta tags, JSON-LD, or `<time>`);
  - sections split at headings, with paragraphs, list items, and table rows as text lines;
  - the content's links.
  Navigation, headers and footers outside the article, cookie banners, scripts, and forms' controls are dropped.
- **Same site only.** If the page redirects to a different site (usually a sign-in provider), the source is marked **Needs sign-in** and nothing is stored.
- **Diff and index.** Each sync replaces the source's items with the latest extraction (one item for the page, one per later section, one per link; at most 200). `WebDiff` keeps each unchanged item's first-seen time and reports added, changed, and removed items. Items are stored encrypted per source in `files/context/web/<id>.jsonl`. They are indexed in `SearchIndex` as source `web`, with the page URL as the path; opening a result uses `ACTION_VIEW`. Removed items are deleted from the index. A `context.web` event is published only when something is new or changed, with metadata only.
- **Who sees it.** Search and Ask's local search can return `web` rows. Home can use eligible web signals locally; that does not make them eligible for its cloud composer. Signing in does not grant a cloud provider access to the site.
- **Schedule.** Two WorkManager checks every 15 minutes, both with battery not low: one on unmetered (Wi‑Fi) network for every due source, one on any network for sources whose profile says `network: any` (WhatsApp) and Email accounts. A source is due after its profile's `refreshMinutes` (default 120; WhatsApp 15). Up to 5 per run, oldest first; sources waiting for sign-in are skipped until you sign in. **Sync now**, adding a source and finishing sign-in run at once on any network. Unlocking the phone runs only what is due.
- **Remove.** Remove asks for confirmation, then deletes the source, its stored items, its search rows, and its cookies and storage in the connector profile. **Sign out of all websites** clears the whole connector profile but keeps saved items.

## Site profiles (data, not code)

Per-site needs live in each site's skill folder, `app/src/main/assets/skills/<id>/site.json` (`WebSites.kt`; fields in `skills/README.md`); the connector code is the same for every site. Fields: user agent (`desktop` derives a desktop Chrome UA from this WebView's version), reader viewport, `renderVisible` (host the reader in a 1×1 transparent, untouchable overlay so the page counts as visible and keeps rendering; needs Display over other apps), sign-in style (`qr` and its hint), `keepAliveSeconds`, `refreshMinutes`, `network`, `openInLumo`, extraction `mode` (`article` or `list`, with an ARIA list-label hint) and `kind` (`messages` feed the Inbox).

For the proposed bounded parser-repair integration, and why it is separate from renderer recovery, see [Lumo recipe recovery](RECIPE_RECOVERY.md).

## Live events and other integrations

- **Open browser pages.** A profile can opt a known, named list into `watchRenderedList`. The active Lumo WebView uses a generic `MutationObserver` to flag changes; it reads the flag at most once every 2.5 seconds and reuses the list reader only when dirty. No socket interception, JavaScript-to-Android bridge, clicking, or public endpoint. Only the selected HTTPS page can emit rows. Watching stops on pause; scheduled sync is the fallback. Unchanged snapshots do not publish new items. WhatsApp Web is the first profile; an arbitrary added URL does not opt in automatically.
- **Official integrations.** Prefer a documented provider webhook or WebSocket paired with a catch-up sync. Feed signed, deduplicated events into existing local source storage, rather than launching an LLM per event. Use MCP for explicit on-demand search or tool calls, not as an event source by default.
- **Managed options, not installed.** [Composio triggers](https://docs.composio.dev/docs/triggers) normalize provider pushes and polls and POST signed events to a reachable endpoint. Its [WhatsApp toolkit](https://docs.composio.dev/toolkits/whatsapp) is Business-only. [Pipedream Connect](https://pipedream.com/docs/connect/components/triggers) has hosted event sources; its [WhatsApp trigger](https://pipedream.com/apps/whatsapp-business/triggers/new-message-sent) requires Business as well. [Nango](https://nango.dev/platform/webhooks/) can self-host webhook routing and scheduled catch-up when an integration needs a backend. Don't route personal WhatsApp inbox data through these services.

## WhatsApp Web

One site in the generic connector (`web.whatsapp.com` profile). It uses the rendered chat list only, not chat automation, message history, or a send API.
- **Link.** Settings → Sources → WhatsApp → **Link with QR** opens "Link WhatsApp" in Lumo. On the main phone, open WhatsApp → Linked devices → Link a device, then scan the code on the S9. Wait for WhatsApp to finish linking before tapping **Done** in Lumo. The desktop layout fits the phone and supports pinch zoom. Page-load errors offer **Try again** without resetting the `:connector_web` session, which survives restarts and upgrades.
- **Read.** The runner opens the site with a desktop UA and a screen-bounded viewport, waits for the chat list, stays connected 40 s so pending messages arrive, then reads the list again. `generic.js` list mode reads rows from ARIA roles (or repeated sibling structure): title, preview, time, unread badge. One item per chat (`c:<hash of name>`), with the chat's own time. Chats that scroll out of the rendered list are kept (marked read), up to 200.
- **Inbox.** The open, linked WhatsApp Web page also watches its rendered chat list for new previews; this does not require tapping Done or Sync now and is not a message-history API. An unread chat from the last 24 h feeds the Inbox only when the latest preview has explicit incoming direction markup. Send-state icons, a self label, missing direction, or conflicting evidence suppress the preview rather than assuming unread means incoming. An independently marked group sender is not the reply destination. Dismiss hides one until a newer message; snooze hides it for the chosen time. **Reply** opens an editable, local Inbox draft for that preview. A matching preview may offer a local suggested reply. **Review** shows the chat label and exact message; **Copy and open WhatsApp Web** rechecks the linked source and current preview, copies the draft, and opens only the chat list. The user chooses the chat, pastes and sends in WhatsApp Web. A display-name hash is not a recipient ID. There is no web send transport or fallback to a native notification, and Lumo does not claim delivery.
- **Search/Ask.** Saved chats remain general `web` rows, including outbound, unknown-direction, and legacy previews; they are not notification-history results. Opening a general result opens WhatsApp Web in Lumo. Opening from Inbox instead revalidates the current incoming projection.
- **Status.** The Sources row shows Linked/Not linked, the chat count and the last sync. Returning from sign-in queues a separate fresh read, even if sign-in interrupted an older manual sync. Reads and their status writes run in order; a background read blocked by the visible sign-in is skipped, not treated as a failed link.
- **Why it failed before (19 Nov).** The old runner called `WebView.getHandler().removeCallbacks` in `onPageFinished`; an off-screen WebView has no window, so the handler is null and `:connector_web` crashed on every sync. The crash left the status `syncing`, and the old worker synced only `connected` connectors, so WhatsApp was never tried again. The runner now uses its own Handler, marks the try time before loading, and records a crash as Couldn't load.

## Gmail with this phone's Google account

**Use this phone's Google account** (Settings → Sources → Email) needs no password: the Google Identity Authorization API shows the account picker and grants `gmail.readonly`; background syncs get a fresh token silently for that account (`GoogleAccountAuth`). `GmailApiSync` reads the last 30 days of the chosen labels (INBOX by default; the folder picker lists labels), then only what Gmail's history reports as added since the stored history id (a history id Gmail no longer has reads the 30 days again). Messages go into the same store, index rows and Search/Ask/Inbox paths as IMAP (`EmailAccount.provider = "gmail"`; the Gmail id is the uid). Revoked or expired consent shows "Google access needs to be allowed again" with **Allow**. Needs the one-time Android OAuth client in `docs/setup/gmail-oauth.md`. IMAP (**Other email**) stays for every other provider.

## Notion spaces

In **Settings → Sources → Notion → Choose spaces**, use the single Notion space picker to select shared root pages. Only those roots become Notes spaces. Descendants stay nested at every depth; selecting an ancestor includes its descendants instead of creating redundant spaces. A shared child returned separately by Notion search is still one child, not another space. Connecting or opening the picker reads page metadata only. Two-way sync starts after you save the selection; deselecting or unlinking keeps the Notes copies.

Sync reconstructs the tree from `page.parent.page_id` and `child_page` blocks, including children omitted from flat search and pages inside toggles. Child-page blocks become inline previews in their parent; tapping opens the nested page. Removing a preview never archives the Notion page. Lumo-authored subpages and edits sync back through the same tree. Unsupported blocks remain read-only, and imported content stays local to the phone and its search index; this connector sends nothing to AI providers.

The next selected-space sync repairs older flattened imports even when search reports no new edits. It re-parents by Notion ID, merges duplicate IDs into the user-edited copy, preserves distinct writing and repeated lines, and redirects page links and local children before retiring redundant files. It never merges pages merely because their titles match. Import/edit markers survive structural repairs; an open editor or a raced save defers repair. Connections with no roots selected remain paused until the user chooses spaces.

Verification: focused JVM tests cover three levels, a shared child also returned flat by search, a child omitted from search, toggle-contained pages, re-parent migration, duplicate repair, editor races, two-way pushes, and inline preview parsing. Live Notion and device UI verification remain pending.

## ChatGPT

ChatGPT conversations are available only through a deliberate import. In ChatGPT, choose **Settings → Data controls → Export data**, then share the export zip (or its `conversations.json`) to Lumo. Lumo imports it locally into a ChatGPT Space, with one page per conversation. Hidden, system and tool messages are skipped. Re-importing updates the same pages. Lumo does not start or refresh ChatGPT in the background. Existing website entries are not refreshed; remove the entry from Sources to delete its previously indexed items.

## Events (CONN-5)

A notification with category email from any mail app syncs Email accounts within about 2 minutes (any network), so the full body and attachments arrive without opening the mail app; the notification itself only has a preview. WhatsApp Web chats and websites follow their schedules; screen-on runs whatever is due.

## Upgrade from the per-app connectors

`WebSources.migrateOnce` (once): the old single website setting becomes a source; if the WhatsApp connector was set up, its chats move to a new `web.whatsapp.com` source (same thread ids the list reader uses) and its linked session is kept (same WebView profile, never wiped). Gmail is untouched.

## Email accounts (IMAP)

One generic, read-only connector for any provider (`EmailSync.kt`): Settings → Sources → **Add email account**. Presets fill the server for Gmail, Outlook/Hotmail, Yahoo and iCloud; any other domain asks for the IMAP host and port (SSL). The user creates an app password at the provider (the screen says where). Lumo reads INBOX plus the folders chosen under **Folders** (loaded from the server), with `PEEK` so nothing is marked read: full plain-text bodies (HTML reduced to text, up to 8,000 characters), sender, recipients, subject, date, unread flag and attachment names. The first sync reads the last 30 days (up to 300 per folder), then only UIDs above the last seen, per folder; a changed UIDVALIDITY restarts that folder. Every 15 minutes on any network (with battery not low). Up to 1,000 messages per account, encrypted in `context/mail/<id>.jsonl`; the password is encrypted in `context/mail/<id>.key`. Indexed as source `email` for Search and Ask (tapping opens the phone's mail app); Focus does not use mail. A refused password shows "The app password was refused" and stops scheduled tries until a new one is saved. Remove deletes the account, its password, its messages and its search rows. The old Gmail connector's address and app password become an Email account once (`EmailAccounts.migrateOnce`); its old 50-message file is deleted and re-read. Outlook.com may refuse app passwords for IMAP (Microsoft is moving personal accounts to OAuth); the account then shows the refused state.

## Verification

JVM tests: `SourceRegistryTest.kt` covers the connectivity policy, waiting status, retained sync facts, and Focus/Ask state consumers. `app/src/test/java/com/sudhansh6/lumo/WebConnectorTest.kt`, using invented pages only, covers extraction, item IDs, the diff, index rows, the purge, encrypted storage, URL and same-site rules, the script result, and bounds.

On the phone, use a public test page:

```sh
adb shell am start -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "https://example.com/" -n com.sudhansh6.lumo/.WebFollowActivity
```

1. Wait for the sync, or open Settings → Sources and choose **Sync now**. The row should show "Example Domain", with items and the last sync time.
2. In Search, type `example domain`. A **Website** result should show "Example Domain"; tapping it opens the page.
3. Remove the source. The Search result should disappear.

WhatsApp (needs the user): Settings → Sources → WhatsApp → **Link with QR code**; the user scans with their main phone. Then the row shows "Linked · N chats · last sync …", Search finds a chat by name, and an unread chat appears in the Inbox. JVM: `WebSitesTest.kt`.

## References

- [Android WebView](https://developer.android.com/develop/ui/views/layout/webapps/webview)
- [Android: Long-running WorkManager workers](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running)
- [Google OAuth 2.0 policies](https://developers.google.com/identity/protocols/oauth2/policies): Google's sign-in is not embedded in an app WebView.
