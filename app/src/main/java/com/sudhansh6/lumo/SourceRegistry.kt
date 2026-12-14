package com.sudhansh6.lumo

/**
 * Settings → Sources as data: one row per source Lumo can read, built only from the live registries
 * (sites.json profiles, Web sources, Email accounts, imported Spaces). No hard-coded or legacy rows: a source
 * appears because a registry has it. Pure and JVM-tested; ConnectorScreens only renders these rows.
 */
enum class SourceStatus { NOT_LINKED, LINKED, SYNCING, WAITING, ERROR }

@kotlinx.serialization.Serializable
enum class SourceAction(val label: String) {
    LINK_QR("Link with QR"),
    SIGN_IN("Log in"),
    OPEN_WEBSITE("Open website"),
    GOOGLE_ACCOUNT("Use this phone's Google account"),
    ALLOW_GOOGLE("Allow Google access"),
    ADD_EMAIL("Add email account"),
    NEW_PASSWORD("Enter new app password"),
    ADD_WEBSITE("Add website"),
    IMPORT("Import export"),
    CONNECT_NOTION("Connect"),
    NOTION_TOKEN("Paste new token"),
    NOTION_SPACES("Choose spaces"),
    SYNC_NOW("Sync now"),
    REVIEW_READER("Review reader"),
    FOLDERS("Folders"),
    UNLINK("Unlink"),
    ISOLATED_SIGN_IN("Test website sign-in"),
    CLEAR_ISOLATED("Remove test sign-in"),
}

/** What a row is about: a Web source, an Email account, a site or email kind not added yet, or an import kind. */
sealed interface SourceTarget {
    data class Web(val id: String) : SourceTarget
    data class Email(val id: String, val address: String, val google: Boolean) : SourceTarget
    data class Site(val url: String) : SourceTarget
    data object NewEmail : SourceTarget
    data object NewWebsite : SourceTarget
    data class Import(val kind: String) : SourceTarget
    data object Notion : SourceTarget
}

/** Notion sync as Sources sees it (NotionStore's state; counts and causes only). */
data class NotionRowInput(val linked: Boolean, val running: Boolean, val state: NotionSyncState, val workOnly: Boolean = false)

data class SourceRow(
    val key: String,
    val title: String,
    val detail: String,
    val status: SourceStatus,
    /** The short state word shown first: Linked, Not linked, Waiting for login, Syncing…, Error, Imported… */
    val statusLabel: String,
    /** Error or not-linked cause in plain words; empty when there's nothing to explain. */
    val reason: String,
    val count: Int?,
    val noun: String,
    val lastSync: Long,
    val primary: SourceAction,
    val secondary: List<SourceAction>,
    val target: SourceTarget,
    /** Connected rows are listed first; the rest are ways to add a source. */
    val connected: Boolean,
    /** Linked as a device of the user's main phone (QR): unlinking also needs the main phone. */
    val linkedDevice: Boolean = false,
    /** When the page reader crashed on this source (0 = it didn't). */
    val crashedAt: Long = 0L,
    /** A manual login opportunity to show directly in the collapsed row, not an automation. */
    val signInPrompt: SourceAction? = null,
)

/** Imported Spaces, counted by ConnectorScreens from NoteStore. */
data class ImportStat(val pages: Int, val lastAt: Long)

internal object SourceRegistry {
    const val IMPORT_CHAT = "chatgpt-export"
    const val IMPORT_FILES = "files-export"
    /** A sync still "syncing" after this has died (process killed, worker stopped): show it as an error. */
    const val STALE_SYNC_MS = 5 * 60_000L // A real read takes about a minute

    fun rows(
        profiles: List<WebSiteProfile>,
        sources: List<WebSource>,
        accounts: List<EmailAccount>,
        imports: Map<String, ImportStat>,
        now: Long,
        notion: NotionRowInput? = null,
        isolatedSources: Set<String> = emptySet(),
        testSignIn: Boolean = false,
        reviewableSources: Set<String> = emptySet(),
    ): List<SourceRow> {
        val connected = sources.map { web(it, WebSites.match(profiles, it.url), now, it.id in isolatedSources, testSignIn,
            reviewReader = it.id in reviewableSources) } + accounts.map { email(it, now) }
        val suggested = profiles.filter { p -> p.suggest && sources.none { WebSites.match(listOf(p), it.url) == p } }.map(::site)
        val addEmail = buildList {
            add(SourceRow("new:google", "Gmail", "Choose a Google account on this phone. Read-only; no Gmail password.",
                SourceStatus.NOT_LINKED, "Not linked", "", null, "messages", 0L, SourceAction.GOOGLE_ACCOUNT, emptyList(), SourceTarget.NewEmail, false))
            add(SourceRow("new:imap", "Other email (IMAP)", "Outlook, Yahoo, iCloud or any IMAP server, read-only, with an app password.",
                SourceStatus.NOT_LINKED, "Not linked", "", null, "messages", 0L, SourceAction.ADD_EMAIL, emptyList(), SourceTarget.NewEmail, false))
        }
        val website = SourceRow("new:web", "Website", "Any https page; sign in on the site's own page if it needs an account. Lumo never types or stores passwords.",
            SourceStatus.NOT_LINKED, "Not added", "", null, "sections", 0L, SourceAction.ADD_WEBSITE, emptyList(), SourceTarget.NewWebsite, false)
        val importRows = listOf(
            import(IMPORT_CHAT, "ChatGPT export", "ChatGPT › Settings › Data controls › Export data, then import the zip. One page per conversation, in a ChatGPT space.", imports[IMPORT_CHAT]),
            import(IMPORT_FILES, "Notion or file export", "Notion's Markdown & CSV export, or Markdown, CSV and zip files. Pages keep their hierarchy.", imports[IMPORT_FILES]),
        )
        val notionRow = notion?.let { notion(it, now) }
        return connected + listOfNotNull(notionRow?.takeIf { it.connected }) + suggested + addEmail + website +
            listOfNotNull(notionRow?.takeIf { !it.connected }) + importRows
    }

    /** Notion's row: not linked, syncing, the real error, or linked with what still waits (unsent changes, conflicts). */
    fun notion(input: NotionRowInput, now: Long): SourceRow {
        if (input.workOnly) return SourceRow("notion", "Notion", "Read-only for a page you choose. No workspace sync.", SourceStatus.LINKED,
            "Read-only", "", null, "pages", 0L, SourceAction.NOTION_TOKEN, listOf(SourceAction.UNLINK), SourceTarget.Notion, true)
        val state = input.state
        val detail = "Two-way sync for the spaces you choose" + (state.workspace?.let { " in $it" } ?: "") + ". Notes never go to an AI provider from here."
        if (!input.linked) return SourceRow("notion", "Notion", "Two-way sync with your Notion pages, with an internal integration token. Notes never go to an AI provider from here.",
            SourceStatus.NOT_LINKED, "Not linked", "", null, "pages", 0L, SourceAction.CONNECT_NOTION, emptyList(), SourceTarget.Notion, false)
        val stale = input.running && state.lastAttempt > 0 && now - state.lastAttempt > STALE_SYNC_MS
        val waiting = buildList {
            if (state.pending > 0) add(if (state.pending == 1) "1 change waits to sync." else "${state.pending} changes wait to sync.")
            if (state.conflicts > 0) add(if (state.conflicts == 1) "1 conflict kept both versions: delete the copy you don't want." else "${state.conflicts} conflicts kept both versions: delete the copies you don't want.")
        }.joinToString(" ")
        val (status, label, reason) = when {
            stale -> Triple(SourceStatus.ERROR, "Error", "The last sync stopped before it finished.")
            input.running -> Triple(SourceStatus.SYNCING, "Syncing…", waiting)
            state.lastError != null -> Triple(SourceStatus.ERROR, "Error", listOf(state.lastError, waiting).filter(String::isNotEmpty).joinToString(" "))
            else -> Triple(SourceStatus.LINKED, "Linked", waiting)
        }
        val tokenProblem = state.lastError?.contains("token") == true
        val actions = buildList {
            if (tokenProblem) add(SourceAction.NOTION_SPACES)
            else if (state.spaceRoots.isNotEmpty()) add(SourceAction.SYNC_NOW)
            if (!tokenProblem) add(SourceAction.NOTION_TOKEN)
            add(SourceAction.UNLINK)
        }
        return SourceRow("notion", "Notion", detail, status, label,
            if (state.spaceRoots.isEmpty() && reason.isBlank()) "Choose which pages to sync as spaces." else reason,
            state.spaceRoots.size, "spaces", state.lastSuccess,
            if (tokenProblem) SourceAction.NOTION_TOKEN else SourceAction.NOTION_SPACES, actions, SourceTarget.Notion, true)
    }

    /** A page title as a source name: its brand, not the tagline ("Amazon.com. Spend less. Smile more." is "Amazon"). */
    internal fun siteTitle(raw: String): String {
        val first = raw.trim().split(Regex("""\s+[|·–—-]\s+|:\s+|(?<=[a-z0-9])\.\s+""")).first().trim()
        return first.replace(Regex("""\.(com|org|net|co|io|in)$""", RegexOption.IGNORE_CASE), "").take(40).trim()
    }

    fun web(source: WebSource, profile: WebSiteProfile, now: Long, isolated: Boolean = false, testSignIn: Boolean = false,
            reviewReader: Boolean = false): SourceRow {
        val qr = profile.qr
        // Known sites (a sites.json profile) are used signed in; any other page is just followed.
        val needsAccount = profile.host.isNotBlank()
        val reading = source.refreshInProgress(now, STALE_SYNC_MS)
        val publicOnly = !reading && source.state == WebSourceState.SYNCED && source.signInAvailable
        val link = if (qr) SourceAction.LINK_QR else SourceAction.SIGN_IN
        val stale = source.state == WebSourceState.SYNCING && now - source.lastTriedAt > STALE_SYNC_MS
        val crashed = source.state == WebSourceState.FAILED && source.error == WebFailure.CRASHED && source.crashedAt > 0
        val (status, label, reason) = when {
            stale -> Triple(SourceStatus.ERROR, "Error", "The last sync stopped before it finished.")
            reading || source.state == WebSourceState.SYNCING -> Triple(SourceStatus.SYNCING, "Syncing…", "")
            source.state == WebSourceState.WAITING_FOR_NETWORK -> Triple(SourceStatus.WAITING, "Waiting for internet", WebFailure.WAITING_FOR_INTERNET)
            crashed -> Triple(SourceStatus.ERROR, "Reader crashed", WebFailure.CRASHED)
            source.state == WebSourceState.NEEDS_SIGN_IN -> Triple(SourceStatus.NOT_LINKED, "Waiting for login",
                source.error.ifBlank { if (qr) "${profile.name.ifBlank { "The site" }} shows its QR code: scan it with your main phone." else "The site is signed out. Log in and Lumo reads it next sync." })
            source.state == WebSourceState.FAILED -> Triple(SourceStatus.ERROR, "Error", source.error.ifBlank { "The page didn't load." })
            source.state == WebSourceState.NEW && needsAccount -> Triple(SourceStatus.NOT_LINKED, "Waiting for login", if (qr) "Scan the QR code with your main phone." else "Sign in on the site's own page.")
            source.state == WebSourceState.NEW -> Triple(SourceStatus.LINKED, "Added", "Not synced yet.")
            publicOnly -> Triple(SourceStatus.LINKED, "Public page only",
                "Lumo read the public page. Sign in on the website to make account pages available.")
            else -> Triple(SourceStatus.LINKED, if (needsAccount) "Linked" else "Following",
                if (WebSourceCadence.slowed(source)) "The Mind spaces out automatic checks for this quiet website. Sync now checks right away."
                else "")
        }
        val primary = when (status) {
            SourceStatus.NOT_LINKED -> link
            else -> if (publicOnly) link else SourceAction.SYNC_NOW
        }
        val secondary = buildList {
            if (publicOnly) add(SourceAction.SYNC_NOW)
            else if (status == SourceStatus.ERROR) add(link)
            else if (!needsAccount && status != SourceStatus.NOT_LINKED) add(SourceAction.OPEN_WEBSITE)
            if (testSignIn && profile.isolatedLogin && profile.url == source.url && status != SourceStatus.WAITING) add(SourceAction.ISOLATED_SIGN_IN)
            if (isolated) add(SourceAction.CLEAR_ISOLATED)
            if (reviewReader && !publicOnly && status !in setOf(SourceStatus.WAITING, SourceStatus.SYNCING, SourceStatus.NOT_LINKED))
                add(SourceAction.REVIEW_READER)
            add(SourceAction.UNLINK)
        }
        val title = profile.name.ifBlank { siteTitle(source.title).ifBlank { host(source.url) } }
        return SourceRow("web:${source.id}", title, source.url.removePrefix("https://").removeSuffix("/"), status, label, reason,
            source.items, profile.itemNoun, source.lastSyncAt, primary, secondary, SourceTarget.Web(source.id), true, linkedDevice = qr,
            crashedAt = if (crashed) source.crashedAt else 0L,
            signInPrompt = link.takeIf { status == SourceStatus.NOT_LINKED || publicOnly })
    }

    /** User-approved display preferences never manufacture an action or hide required access. */
    fun present(row: SourceRow, preference: SourcePresentation?): SourceRow {
        if (preference == null || !row.connected || row.status == SourceStatus.NOT_LINKED) return row
        val protected = setOfNotNull(row.signInPrompt, row.primary.takeIf { row.status == SourceStatus.ERROR })
        val (primary, secondary) = preference.project(row.primary, row.secondary, protected)
        return row.copy(primary = primary, secondary = secondary)
    }

    fun email(account: EmailAccount, now: Long): SourceRow {
        val stale = account.state == EmailState.SYNCING && now - account.lastTriedAt > STALE_SYNC_MS
        val fix = if (account.google) SourceAction.ALLOW_GOOGLE else SourceAction.NEW_PASSWORD
        val (status, label, reason) = when {
            stale -> Triple(SourceStatus.ERROR, "Error", "The last sync stopped before it finished.")
            account.state == EmailState.SYNCING -> Triple(SourceStatus.SYNCING, "Syncing…", "")
            account.state == EmailState.NEEDS_PASSWORD -> Triple(SourceStatus.ERROR, "Waiting for login",
                account.error.ifBlank { if (account.google) "Google access needs to be allowed again." else "The server refused the app password." })
            account.state == EmailState.FAILED -> Triple(SourceStatus.ERROR, "Error", account.error.ifBlank { "Couldn't reach the mail server." })
            account.state == EmailState.NEW -> Triple(SourceStatus.LINKED, "Linked", "Not synced yet.")
            else -> Triple(SourceStatus.LINKED, "Linked", "")
        }
        val primary = if (account.state == EmailState.NEEDS_PASSWORD) fix else SourceAction.SYNC_NOW
        val kind = if (account.google) "Gmail (this phone's Google account)" else "IMAP · ${account.host}"
        val folders = account.folders.joinToString(", ") { it.title.ifBlank { it.name } }
        return SourceRow("email:${account.id}", account.email, "$kind · $folders", status, label, reason,
            account.messages, "messages", account.lastSyncAt, primary, listOf(SourceAction.FOLDERS, SourceAction.UNLINK),
            SourceTarget.Email(account.id, account.email, account.google), true)
    }

    private fun site(profile: WebSiteProfile): SourceRow {
        val qr = profile.qr
        val detail = if (qr) "Link Lumo as a device: scan a QR code with your main phone. New messages appear in your Inbox and Search."
        else profile.signInHint.ifBlank { "Sign in on ${profile.name}'s own page; Lumo then reads it on a schedule." }
        return SourceRow("site:${profile.host}", profile.name, detail, SourceStatus.NOT_LINKED, "Not linked", "", null, profile.itemNoun, 0L,
            if (qr) SourceAction.LINK_QR else SourceAction.SIGN_IN, emptyList(), SourceTarget.Site(profile.url), false)
    }

    private fun import(kind: String, title: String, detail: String, stat: ImportStat?): SourceRow {
        val done = stat != null && stat.pages > 0
        return SourceRow("import:$kind", title, detail, if (done) SourceStatus.LINKED else SourceStatus.NOT_LINKED,
            if (done) "Imported" else "Not imported", "", stat?.pages?.takeIf { done }, "pages", stat?.lastAt ?: 0L,
            SourceAction.IMPORT, emptyList(), SourceTarget.Import(kind), done)
    }

    /** The facts line: "42 chats · last sync 19/11 20:31" (time formatted by the caller); empty when there are none. */
    fun facts(row: SourceRow, time: (Long) -> String): String = buildList {
        row.count?.let { add(WebSourceStatus.count(it, row.noun)) }
        if (row.lastSync > 0) add((if (row.target is SourceTarget.Import) "last import " else "last sync ") + time(row.lastSync))
        if (row.crashedAt > 0) add("crashed " + time(row.crashedAt))
    }.joinToString(" · ")

    /** The status sentence under the title: what needs the user first, then what's running, then the count. */
    fun headline(connected: List<SourceRow>): String {
        val live = connected.filter { it.target !is SourceTarget.Import }
        val errors = live.filter { it.status == SourceStatus.ERROR || it.status == SourceStatus.NOT_LINKED }
        val syncing = live.filter { it.status == SourceStatus.SYNCING }
        val waiting = live.any { it.status == SourceStatus.WAITING }
        return when {
            live.isEmpty() -> "Nothing linked yet."
            errors.size == 1 -> "${errors[0].title} needs you."
            errors.isNotEmpty() -> "${errors.size} sources need you."
            syncing.size == 1 -> "Syncing ${syncing[0].title}."
            syncing.isNotEmpty() -> "Syncing ${syncing.size} sources."
            waiting -> "Waiting for internet."
            else -> if (live.size == 1) "1 source linked." else "${live.size} sources linked."
        }
    }

    private fun host(url: String) = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().removePrefix("www.")
}

/** Plain-words causes for a Web source that didn't sync (no page content). Pure. */
internal object WebFailure {
    const val WAITING_FOR_INTERNET = "This network hasn't confirmed full internet access. Lumo will retry automatically."

    /** The page reader (renderer or the :connector_web process) crashed, after one retry. */
    const val CRASHED = "The page reader crashed; Lumo tries again at the next sync."

    /** Foreground sign-in errors never display WebView diagnostics or page content. */
    fun signInLoad(code: Int): String = when (code) {
        android.webkit.WebViewClient.ERROR_HOST_LOOKUP -> "The site’s address couldn’t be found."
        android.webkit.WebViewClient.ERROR_TIMEOUT -> "The site took too long to answer."
        android.webkit.WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "The site’s secure connection failed."
        android.webkit.WebViewClient.ERROR_CONNECT, android.webkit.WebViewClient.ERROR_IO -> "Couldn’t connect to the site. Check your connection."
        else -> "The page couldn’t load."
    }

    fun signInHttp(status: Int): String = when (status) {
        401, 403 -> "The site refused access."
        404 -> "The page no longer exists."
        429 -> "The site is limiting requests. Try again shortly."
        in 500..599 -> "The site is having problems."
        else -> "The page couldn’t load."
    }

    fun load(code: Int, description: String): String {
        val d = description.removePrefix("net::").trim()
        return when {
            d.contains("INTERNET_DISCONNECTED") || d.contains("NETWORK_CHANGED") || d.contains("ADDRESS_UNREACHABLE") -> "No internet connection."
            d.contains("NAME_NOT_RESOLVED") -> "The site's address couldn't be found (no internet, or the address is wrong)."
            d.contains("TIMED_OUT") -> "The site took too long to answer."
            d.contains("CONNECTION_REFUSED") || d.contains("CONNECTION_RESET") || d.contains("CONNECTION_CLOSED") -> "Couldn't connect to the site. Try again on another network."
            d.contains("CERT") || d.contains("SSL") -> "The site's secure connection failed (certificate problem)."
            else -> signInLoad(code)
        }
    }

    fun timeout(limitMs: Long, httpStatus: Int) = http(httpStatus) ?: "The page didn't finish loading within ${limitMs / 1000} seconds."

    fun empty(gotPage: Boolean, httpStatus: Int) = http(httpStatus)
        ?: if (gotPage) "The page loaded, but Lumo found nothing to read on it." else "Lumo's page reader got no answer from the page."

    /** The worker got no result for this source. */
    fun noResult(startError: String?, timedOut: Boolean) = when {
        startError != null -> "Android didn't let Lumo's page reader start ($startError)."
        timedOut -> "The sync ran out of time before this page."
        else -> "Lumo's page reader stopped before this page."
    }

    private fun http(status: Int) = when {
        status == 0 || status < 400 -> null
        status == 401 || status == 403 -> "The site refused access. Sign in again."
        status == 404 -> "The page doesn't exist any more."
        status == 429 -> "The site is limiting requests. Lumo will try again later."
        status >= 500 -> "The site is having problems. Lumo will try again later."
        else -> "The site answered HTTP $status."
    }
}
