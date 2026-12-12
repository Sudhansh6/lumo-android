package com.sudhansh6.lumo

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

@Serializable
data class WebViewport(val width: Int = 0, val height: Int = 0)

@Serializable
data class WebExtractHints(
    val mode: String = "article",
    val listLabel: String = "",
    val maxRows: Int = 100,
    /** Lists: open the rows' links whose path contains this (same site only) and read each page's text. */
    val follow: String = "",
    val followMax: Int = 0,
    /** Set by the runner, not sites.json: read the rendered rows, then scroll the list's own container one page. */
    val scroll: Boolean = false,
)

/**
 * The off-screen reader's surface, in physical pixels. Never larger than this phone's screen (and never over
 * [MAX_EDGE_PX] a side): a 1280×2400 CSS viewport at density 3 made a 3840×7200 surface that Chromium's
 * compositor CHECK-crashed on (SIGTRAP, :connector_web, 19 Nov). Long lists are read by scrolling, not by height.
 */
internal object ReaderViewport {
    const val MAX_EDGE_PX = 3200

    // Android 10's system WebView can use a null View handler for an unattached reader.
    fun needsWindow(sdk: Int, requested: Boolean): Boolean = requested || sdk == android.os.Build.VERSION_CODES.Q

    fun size(screenWidth: Int, screenHeight: Int, density: Float, css: WebViewport?): Pair<Int, Int> {
        val maxW = screenWidth.coerceIn(1, MAX_EDGE_PX)
        val maxH = screenHeight.coerceIn(1, MAX_EDGE_PX)
        val wanted = css?.takeIf { it.width > 0 && it.height > 0 } ?: return maxW to maxH
        val d = density.takeIf { it > 0f } ?: 1f
        return (wanted.width * d).toInt().coerceIn(1, maxW) to (wanted.height * d).toInt().coerceIn(1, maxH)
    }
}

/** A dead page renderer (onRenderProcessGone) or reader process: retry once after a pause, then report it. */
internal object ReaderCrash {
    const val RETRIES = 1
    const val BACKOFF_MS = 5_000L

    /** The wait before retry number [crashesSoFar] (1-based), or null: give up and record [WebFailure.CRASHED]. */
    fun retryDelay(crashesSoFar: Int): Long? = if (crashesSoFar in 1..RETRIES) BACKOFF_MS * crashesSoFar else null
}

/** Scroll-and-read for virtualized lists: rows by title, in first-seen order, until nothing new or [MAX_PASSES]. */
internal object ListScroll {
    const val MAX_PASSES = 8

    fun merge(into: LinkedHashMap<String, WebRow>, rows: List<WebRow>): Int {
        var added = 0
        rows.filter { it.title.isNotBlank() }.forEach { row ->
            val before = into.putIfAbsent(row.title, row)
            if (before == null) added++ else into[row.title] = before.withConsistentEvidence(row)
        }
        return added
    }

    /** The union of older viewports is search history, not proof that every chat is still active. Put
     * the final (top-of-list) frame first; only it can confirm membership, unless earlier sightings conflict. */
    fun confirmVisible(history: Collection<WebRow>, current: List<WebRow>, max: Int): List<WebRow> {
        val byTitle = history.groupBy { it.title.lowercase() }
        val visible = current.groupBy { it.title.lowercase() }.mapValues { (key, rows) ->
            (rows + byTitle[key].orEmpty()).reduce(WebRow::withConsistentEvidence)
        }
        val missing = history.filterNot { it.title.lowercase() in visible }.map { row ->
            if (row.listScope == ChatListScope.ACTIVE) row.copy(listScope = ChatListScope.UNKNOWN) else row
        }
        return (visible.values + missing).take(max)
    }

    /** pass counts scroll-mode reads; the first only scrolls past what the normal read saw. */
    fun done(pass: Int, added: Int, more: Boolean, total: Int, max: Int): Boolean =
        !more || total >= max || pass >= MAX_PASSES || (pass > 1 && added == 0)
}

/**
 * What one site truly needs, as data (`site.json` in a skill folder, assets/skills/<id>/). The connector code is the same for every
 * site; a profile only changes its user agent, viewport, sign-in wording, keep-alive, schedule and extraction mode.
 */
@Serializable
data class WebSiteProfile(
    val host: String,
    val name: String = "",
    val url: String = "",
    val suggest: Boolean = false,
    val userAgent: String = "default",
    val viewport: WebViewport? = null,
    val renderVisible: Boolean = false,
    val signIn: String = "password",
    val keepAliveSeconds: Int = 0,
    val refreshMinutes: Int = 120,
    val network: String = "unmetered",
    val openInLumo: Boolean = false,
    val watchRenderedList: Boolean = false,
    val extract: WebExtractHints = WebExtractHints(),
    val kind: String = "pages",
    val itemNoun: String = "items",
    val iconPackage: String = "",
    /** Shown above the page while the user signs in or links (e.g. where to find the QR scanner). */
    val signInHint: String = "",
    /** The retired per-app connector id this site replaces (its data and session migrate). */
    val replaces: String = "",
    /** Static resources for the optional, signed-out compatibility check. Never a login grant. */
    val publicBrowserCheckHosts: Set<String> = emptySet(),
    val isolatedLogin: Boolean = false,
) {
    val listMode get() = extract.mode == "list"
    val watchesList get() = watchRenderedList && listMode && extract.listLabel.isNotBlank()
    val messages get() = kind == "messages"
    /** A ride service: read only on demand for one trip's fares (RideQuotes), never on the periodic sync. */
    val quotes get() = kind == "quotes"
    val qr get() = signIn == "qr"
    val anyNetwork get() = network == "any"
    val desktop get() = userAgent == "desktop"
}

@Serializable

internal object WebSites {
    val DEFAULT = WebSiteProfile(host = "")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @Volatile private var cache: List<WebSiteProfile>? = null

    /** One skill folder's `site.json`; null when it isn't a valid site. */
    fun parse(text: String): WebSiteProfile? = runCatching { json.decodeFromString(WebSiteProfile.serializer(), text) }
        .getOrNull()?.takeIf { it.host.isNotBlank() }?.let { it.copy(host = it.host.lowercase()) }

    private fun read(context: Context?) = SkillFiles.read(context, "site.json").mapNotNull { parse(it.second) }

    /** The profile whose host is the URL's host or a parent of it; [DEFAULT] for every other site. */
    fun match(profiles: List<WebSiteProfile>, url: String): WebSiteProfile {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return DEFAULT
        return profiles.firstOrNull { host == it.host || host.endsWith("." + it.host) } ?: DEFAULT
    }

    fun all(context: Context): List<WebSiteProfile> = cache ?: runCatching { read(context) }.getOrDefault(emptyList()).also { cache = it }

    fun forUrl(context: Context, url: String) = match(all(context), url)

    /**
     * The profiles without a Context: LumoApplication warms [all] in every process before any component runs. JVM unit
     * tests have no assets, so they read the bundled file. An empty read is never cached, and every check fails closed.
     */
    fun loaded(): List<WebSiteProfile> = cache ?: read(null).also { if (it.isNotEmpty()) cache = it }

    /** A desktop Chrome user agent with this WebView's own Chrome version (sites that refuse mobile browsers). */
    fun desktopUserAgent(defaultUserAgent: String): String {
        val version = Regex("Chrome/([0-9.]+)").find(defaultUserAgent)?.groupValues?.getOrNull(1) ?: "120.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version Safari/537.36"
    }

    /** generic.js reads its hints from this one variable (var: the script is re-run every poll); data, never code. */
    fun hintsScript(profile: WebSiteProfile, mode: String = profile.extract.mode, scroll: Boolean = false): String =
        "var LUMO_HINTS = ${json.encodeToString(profile.extract.copy(mode = mode, scroll = scroll))};\n" +
            if (profile.qr) "LUMO_HINTS.signIn = 'qr';\n" else ""
}

internal object WebSourceStatus {
    /** "1 chat", "23 chats", "0 items". */
    fun count(n: Int, noun: String): String = if (n == 1) "1 ${noun.removeSuffix("s")}" else "$n $noun"
}

/** One row of a list the page shows (a conversation, a feed entry), as generic.js read it. */
internal data class WebRow(
    val title: String, val preview: String, val time: String, val badge: Int, val href: String = "",
    val previewDirection: PreviewDirection = PreviewDirection.UNKNOWN,
    val previewSender: String = "",
    val listScope: ChatListScope = ChatListScope.UNKNOWN,
) {
    /** Preserve the first historical preview. Conflicting sightings cannot establish positive evidence. */
    fun withConsistentEvidence(other: WebRow): WebRow {
        val scope = if (listScope == other.listScope) listScope else ChatListScope.UNKNOWN
        val conflict = previewDirection == PreviewDirection.INCOMING && (other.previewDirection != previewDirection ||
            other.previewSender != previewSender || other.preview != preview || other.time != time || (other.badge > 0) != (badge > 0))
        return if (conflict) copy(previewDirection = PreviewDirection.UNKNOWN, previewSender = "", listScope = scope)
            else copy(listScope = scope)
    }
}

/** Pure: list rows → items. One item per row title (a chat, a thread); ts from the row's own time text. */
internal object WebLists {
    fun items(sourceId: String, rows: List<WebRow>, pageUrl: String, now: Long, zone: ZoneId, monthFirst: Boolean,
              messageReaderRevision: String = ""): List<WebContextItem> =
        rows.filter { it.title.isNotBlank() }.groupBy { it.title.lowercase() }.values
            .map { sightings ->
                val row = sightings.reduce(WebRow::withConsistentEvidence)
                val shownAt = parseTime(row.time, now, zone, monthFirst)
                val messageList = WebMessages.listUrl(pageUrl)
                // A date-only “Today” indicates a day, not the instant this extraction happened.
                val messageAt = if (!messageList) null else if (row.time.trim().equals("today", true))
                    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
                else shownAt
                WebContextItem(
                    // A row with only a title (a conversation list) is still findable by that title.
                    sourceId, thread(row.title), row.title.take(180), row.preview.ifBlank { row.title }.take(800),
                    shownAt ?: 0L, row.badge.coerceAtLeast(0), pageUrl,
                    previewDirection = row.previewDirection.takeIf { row.preview.isNotBlank() && WebMessages.messagesUrl(pageUrl) }
                        ?: PreviewDirection.UNKNOWN,
                    previewSender = row.previewSender,
                    listScope = row.listScope.takeIf { messageList } ?: ChatListScope.UNKNOWN,
                    sourceMessageAt = messageAt,
                    messageReaderRevision = messageReaderRevision,
                )
            }

    fun thread(title: String) = "c:" + WebHash.short(title.lowercase())

    /** The rows whose links to follow: same site, path containing [WebExtractHints.follow], newest first. */
    fun followable(rows: List<WebRow>, hints: WebExtractHints, sourceUrl: String): List<WebRow> =
        if (hints.follow.isBlank() || hints.followMax <= 0) emptyList()
        else rows.filter { row ->
            row.title.isNotBlank() && WebUrls.normalize(row.href)?.let { WebUrls.sameSite(sourceUrl, it) && java.net.URI(it).path.orEmpty().contains(hints.follow) } == true
        }.distinctBy { it.href }.take(hints.followMax.coerceAtMost(20))

    /** A followed page's text as items: chunk 0 replaces the row's item (same thread), more chunks follow. */
    fun followItems(sourceId: String, row: WebRow, text: String, now: Long): List<WebContextItem> {
        val url = WebUrls.normalize(row.href) ?: return emptyList()
        val clean = text.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim().take(MAX_FOLLOW_TEXT)
        if (clean.isEmpty()) return emptyList()
        return clean.chunked(FOLLOW_CHUNK).mapIndexed { i, chunk ->
            WebContextItem(sourceId, if (i == 0) thread(row.title) else thread(row.title) + "#" + i, row.title.take(180), chunk, 0L, 0, url)
        }
    }

    private const val FOLLOW_CHUNK = 1900
    private const val MAX_FOLLOW_TEXT = FOLLOW_CHUNK * 6

    private val clock = Regex("^(\\d{1,2})[:.](\\d{2})\\s*([AaPp])?\\.?\\s*[Mm]?\\.?$")
    private val date = Regex("^(\\d{1,4})[/.-](\\d{1,2})[/.-](\\d{1,4})$")
    private val weekdays = DayOfWeek.entries.associateBy { it.name.lowercase() }

    /** "14:05", "2:05 PM", "Yesterday", "Monday", "19/11/2026", "11/19/26", ISO. Null when it isn't a time. */
    fun parseTime(text: String, now: Long, zone: ZoneId, monthFirst: Boolean): Long? {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        fun noon(day: LocalDate) = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        clock.matchEntire(t)?.let { m ->
            var hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            val half = m.groupValues[3]
            if (half == "p" && hour < 12) hour += 12
            if (half == "a" && hour == 12) hour = 0
            if (hour > 23 || minute > 59) return null
            val at = ZonedDateTime.of(today, LocalTime.of(hour, minute), zone)
            // A clock time later than now (beyond a little skew) is from yesterday.
            return (if (at.toInstant().toEpochMilli() > now + 5 * 60_000) at.minusDays(1) else at).toInstant().toEpochMilli()
        }
        if (t == "today") return now
        if (t == "yesterday") return noon(today.minusDays(1))
        weekdays[t]?.let { return noon(today.with(TemporalAdjusters.previous(it))) }
        date.matchEntire(t)?.let { m ->
            val (a, b, c) = m.destructured
            val (y, mo, d) = when {
                a.length == 4 -> Triple(a.toInt(), b.toInt(), c.toInt())
                a.toInt() > 12 -> Triple(year(c), b.toInt(), a.toInt())
                b.toInt() > 12 -> Triple(year(c), a.toInt(), b.toInt())
                monthFirst -> Triple(year(c), a.toInt(), b.toInt())
                else -> Triple(year(c), b.toInt(), a.toInt())
            }
            return runCatching { noon(LocalDate.of(y, mo, d)) }.getOrNull()
        }
        return if (t.length >= 10 && t[4] == '-') WebReadable.parseDate(text.trim()) else null
    }

    private fun year(value: String) = value.toInt().let { if (it < 100) 2000 + it else it }
}

/**
 * People messages from a Web source whose profile kind is "messages" (WhatsApp Web), as Inbox feed items:
 * positively incoming previews from unread chats in the last day. B·2/G's understanding reads them like any message
 * notification. Its display-title hash identifies a local preview, not an address for sending.
 */
internal object WebMessages {
    const val KEY_PREFIX = "web:"
    private const val WINDOW_MS = 24L * 60 * 60 * 1000

    /** Local live-evidence deadline, independent of the retention window or skill's max_age. */
    fun expiresAt(postedAt: Long): Long? = postedAt.takeIf { it > 0 && it <= Long.MAX_VALUE - WINDOW_MS }
        ?.plus(WINDOW_MS)
    private const val PREFS = "web_messages"
    private const val KEY_HIDDEN = "hidden"
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Hide(val ts: Long, val until: Long)

    fun key(item: WebContextItem) = "$KEY_PREFIX${item.source}:${item.thread}"
    fun owns(key: String) = key.startsWith(KEY_PREFIX)
    private val previewKey = Regex("""web:(w-[0-9a-f]{24}):c:[0-9a-f]{24}""")
    fun sourceId(key: String) = previewKey.matchEntire(key)?.groupValues?.get(1)

    /** The messages profile (sites.json kind "messages") whose exact host [url] is on, over https on 443 without user info. */
    fun messagesProfile(url: String): WebSiteProfile? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase() ?: return null
        return WebSites.loaded().firstOrNull { it.messages && it.host == host }
    }
    fun messagesUrl(url: String) = messagesProfile(url) != null
    fun isMessagesHost(host: String) = WebSites.loaded().any { it.messages && it.host == host.lowercase() }
    /** The site's own chat list: the profile's url, never a captured row URL. */
    fun listUrlFor(url: String): String? = messagesProfile(url)?.let { it.url.ifBlank { "https://${it.host}/" } }
    fun listUrl(url: String): Boolean {
        val list = listUrlFor(url)?.let { runCatching { URI(it) }.getOrNull() } ?: return false
        val uri = URI(url)
        fun path(u: URI) = u.rawPath.orEmpty().ifEmpty { "/" }
        return path(uri) == path(list) && uri.rawQuery == null && uri.rawFragment == null
    }
    fun authorized(source: WebSource): Boolean = messagesUrl(source.url) && source.lastSyncAt > 0 &&
        source.state == WebSourceState.SYNCED && source.id == WebSourceIds.forUrl(source.url)

    private val directionMarks = Regex("[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]")
    private fun cleanLabel(value: String) = value.replace(directionMarks, "").trim()
    private fun separator(char: Char) = char == ':' || char == '：' || char == '·'
    private fun hasSelfLabel(value: String) = value.takeWhile { !separator(it) }.trim().equals("you", ignoreCase = true)

    fun verifiedIncoming(item: LumoNotificationItem) = item.incomingWhatsAppPreview &&
        isMessagesHost(item.packageName) && sourceId(item.key) != null

    /** A colon in the body is not a group sender. Only split an independently marked, matching sender prefix. */
    private fun incomingPreview(item: WebContextItem): Triple<String, String?, String>? {
        if (item.listScope != ChatListScope.ACTIVE || item.previewDirection != PreviewDirection.INCOMING ||
            !listUrl(item.url)) return null
        val preview = cleanLabel(item.preview)
        val sender = cleanLabel(item.previewSender)
        if (preview.isBlank() || hasSelfLabel(preview) || hasSelfLabel(sender)) return null
        if (sender.isBlank()) return Triple(item.from, null, preview)
        if (!preview.startsWith(sender)) return null
        val suffix = preview.substring(sender.length).trimStart()
        if (suffix.firstOrNull()?.let(::separator) != true) return null
        val rawBody = suffix.drop(1).trimStart()
        // The list reader joins rendered lines with " · "; a separately rendered `Rae:` can leave both separators.
        val body = if (suffix.first() == '·') rawBody else rawBody.removePrefix("· ").trimStart()
        return body.takeIf { it.isNotBlank() && it != "·" }?.let { Triple(sender, item.from, it) }
    }

    fun feed(
        items: List<WebContextItem>, profile: WebSiteProfile, now: Long, hidden: Map<String, Hide>, iconPackage: String,
    ): List<LumoNotificationItem> {
        if (!profile.messages || !isMessagesHost(profile.host)) return emptyList()
        return items.asSequence()
            .filter { it.unread > 0 }
            .mapNotNull { item ->
                val at = item.sourceMessageAt?.takeIf { it <= now && expiresAt(it)?.let { end -> now < end } == true } ?: return@mapNotNull null
                if (hidden[key(item)]?.let { at <= it.ts && now < it.until } == true) return@mapNotNull null
                val (sender, conversation, text) = incomingPreview(item) ?: return@mapNotNull null
                LumoNotificationItem(
                    key = key(item), packageName = profile.host, app = profile.name.ifBlank { profile.host },
                    title = item.from, text = text, postTime = at, canReply = false, iconPackageName = iconPackage,
                    canOpen = true, category = Notification.CATEGORY_MESSAGE, hasPeople = true,
                    sender = sender, conversation = conversation, incomingWhatsAppPreview = true,
                )
            }.filter { item -> hidden.isEmpty() || hidden[hiddenRevision(item)]?.let { now >= it.until } != false }
            .sortedByDescending { it.postTime }.toList()
    }

    // A second message can have the same parsed list time. Hide the dismissed revision, not its replacement.
    internal fun hiddenRevision(item: LumoNotificationItem) = "${item.key}:${NotificationTap.revision(item)}"

    fun hide(hidden: Map<String, Hide>, key: String, itemTs: Long, until: Long): Map<String, Hide> = hidden + (key to Hide(itemTs, until))

    // ---- runtime (the listener's feed and actions route keys starting with "web:" here) ----

    /** Off the main thread. Only the general Web item cache is retained; projected notices can lose direction. */
    fun feedItems(context: Context): List<LumoNotificationItem> = runCatching {
        if (!webWatchUnlocked(context)) return emptyList()
        val now = System.currentTimeMillis()
        val hidden = readHidden(context)
        WebSources.all(context).filter(::authorized).flatMap { currentFeed(context, it, now, hidden) }
    }.getOrDefault(emptyList())

    private fun currentFeed(context: Context, source: WebSource, now: Long, hidden: Map<String, Hide>): List<LumoNotificationItem> {
        val profile = WebSites.forUrl(context, source.url)
        if (!profile.messages) return emptyList()
        val icon = profile.iconPackage.takeIf { installed(context, it) } ?: context.packageName
        val config = kotlinx.coroutines.runBlocking { UiConfigStore.shared(context.filesDir).load().config }
        val reader = MessageReaders.forSource(config, source.id, source.url)
        val previews = ContextStore.webItems(context, source.id).filter { it.source == source.id && MessageReaders.matches(it, reader) }
        return feed(previews, profile, now, hidden, icon)
    }

    private fun currentSource(context: Context, key: String): WebSource? =
        if (webWatchUnlocked(context)) sourceId(key)?.let { WebSources.get(context, it) }?.takeIf(::authorized) else null

    /** Resolve only from the authorized current unread feed, never from cached history or a chat URL. */
    fun currentItem(context: Context, key: String): LumoNotificationItem? {
        val source = currentSource(context, key) ?: return null
        return selectIncoming(source, key) { currentFeed(context, source, System.currentTimeMillis(), readHidden(context)) }
    }

    /** IO: recheck the grant, unread window and exact reviewed preview; a name match is never sufficient. */
    fun handoffSource(context: Context, reply: InboxReply): WebSource? {
        val source = currentSource(context, reply.item.key) ?: return null
        return reviewedList(reply, source) { currentFeed(context, source, System.currentTimeMillis(), readHidden(context)) }
    }

    private fun selectIncoming(source: WebSource, key: String, current: () -> List<LumoNotificationItem>): LumoNotificationItem? {
        if (!authorized(source) || sourceId(key) != source.id) return null
        return current().singleOrNull { it.key == key }?.takeIf(::verifiedIncoming)
    }

    /** Open only the chat list. Never a captured row URL, /send link, or guessed recipient. */
    fun reviewedList(reply: InboxReply, source: WebSource, current: () -> List<LumoNotificationItem>): WebSource? {
        if (!reply.reviewing || !InboxReply.shareable(reply.text) || !InboxReply.eligible(reply.item)) return null
        val selected = selectIncoming(source, reply.item.key, current) ?: return null
        return listUrlFor(source.url)?.let { source.copy(url = it) }?.takeIf { reply.matches(selected) }
    }

    fun openList(source: WebSource, key: String, expected: LumoNotificationItem?, current: () -> List<LumoNotificationItem>): WebSource? {
        val selected = selectIncoming(source, key, current) ?: return null
        if (expected != null && expected.copy(classification = null) != selected) return null
        return listUrlFor(source.url)?.let { source.copy(url = it) }
    }

    /** IO: an old key or rendered row must not open a preview that is now outbound or unknown. */
    fun open(context: Context, key: String, expected: LumoNotificationItem): Boolean = runCatching {
        val tap = launcherCueGate.begin(LauncherEvidenceId.Web(key, expected.postTime))
        try {
            val source = currentSource(context, key) ?: return false
            val list = openList(source, key, expected) {
                currentFeed(context, source, System.currentTimeMillis(), readHidden(context))
            } ?: return false
            launcherCueGate.finish(tap) {
                if (!webWatchUnlocked(context) || context.phoneLocked()) return@finish false
                WebSiteOpen.inLumo(context, list)
                true
            }
        } finally { launcherCueGate.finish(tap) }
    }.getOrDefault(false)

    fun dismiss(context: Context, key: String, expected: LumoNotificationItem? = null): Boolean = hideKey(context, key, Long.MAX_VALUE, expected)

    fun snooze(context: Context, key: String, durationMs: Long): Boolean = hideKey(context, key, System.currentTimeMillis() + durationMs.coerceAtLeast(60_000L))

    /** IO: don't let a stale notification key act on an outbound or ambiguous replacement. */
    @Synchronized private fun hideKey(context: Context, key: String, until: Long, expected: LumoNotificationItem? = null): Boolean = runCatching {
        val source = currentSource(context, key) ?: return false
        val now = System.currentTimeMillis()
        val hidden = readHidden(context)
        val selected = selectIncoming(source, key) { currentFeed(context, source, now, hidden) } ?: return false
        if ((expected != null && NotificationTap.revision(expected) != NotificationTap.revision(selected)) || !webWatchUnlocked(context)) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = hide(hidden, hiddenRevision(selected), selected.postTime, until).filterValues { now - it.ts <= WINDOW_MS && it.until > now }
        launcherCueGate.webChanged(source.id)
        prefs.edit().putString(KEY_HIDDEN, json.encodeToString(next)).apply()
        LumoBus.publish("notification.feed.changed")
        true
    }.getOrDefault(false)

    private fun readHidden(context: Context): Map<String, Hide> = runCatching {
        json.decodeFromString<Map<String, Hide>>(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HIDDEN, null) ?: "{}")
    }.getOrDefault(emptyMap())

    private fun installed(context: Context, pkg: String) = pkg.isNotBlank() && runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess
}

/** Opens a Web item: in Lumo's signed-in WebView when the site's profile says so, otherwise in the browser. */
internal object WebSiteOpen {
    fun open(context: Context, url: String, onOpened: () -> Unit = {}) {
        if (!url.startsWith("https://")) return
        val app = context.applicationContext
        Thread {
            val profile = WebSites.forUrl(app, url)
            val source = if (profile.openInLumo) WebSources.all(app).firstOrNull { WebSites.match(listOf(profile), it.url) == profile } else null
            if (app.phoneLocked()) return@Thread
            val opened = runCatching {
                if (source != null) inLumo(app, source)
                else app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (opened) onOpened()
        }.start()
    }

    fun inLumo(context: Context, source: WebSource) {
        context.startActivity(Intent(context, ConnectorLoginActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(ConnectorLoginActivity.EXTRA_ID, source.id)
            .putExtra(ConnectorLoginActivity.EXTRA_URL, source.url))
    }
}
