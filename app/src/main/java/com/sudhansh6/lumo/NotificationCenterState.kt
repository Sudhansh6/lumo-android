package com.sudhansh6.lumo

import android.Manifest
import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/** How much a notification deserves attention (H's Home floor and app cues rank with it). */
internal enum class NotificationSignal { LIVE, SECURITY, PEOPLE, MONEY, TRAVEL, NORMAL, SYSTEM;
    val isPriority: Boolean get() = this == SECURITY || this == PEOPLE || this == MONEY || this == TRAVEL
}

/**
 * Pure, unit-tested ranking from Android's own signals first (ongoing flag, category, channel
 * importance, attached people), then the existing security rule or a confident on-device kind.
 * The user's own muting (MIN/LOW importance) outranks inferred business kinds.
 */
internal object NotificationSignals {
    private val liveCategories = setOf(
        Notification.CATEGORY_CALL, Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_TRANSPORT,
        Notification.CATEGORY_STOPWATCH, Notification.CATEGORY_ALARM
    )
    private val peopleCategories = setOf(Notification.CATEGORY_MESSAGE, Notification.CATEGORY_CALL, "missed_call")
    private val systemCategories = setOf(
        Notification.CATEGORY_SYSTEM, Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS,
        Notification.CATEGORY_PROGRESS, Notification.CATEGORY_RECOMMENDATION, Notification.CATEGORY_PROMO
    )
    fun of(item: LumoNotificationItem): NotificationSignal {
        if (item.isWebPreview) return NotificationSignal.NORMAL
        val muted = item.importance in 1..2 // IMPORTANCE_MIN, IMPORTANCE_LOW
        return when {
            item.ongoing && item.category in liveCategories -> NotificationSignal.LIVE
            item.ongoing -> NotificationSignal.SYSTEM
            // A mail sender Person is not a known contact, and mail text does not confer priority.
            NotificationOrigin.isMail(item) -> if (muted || item.category in systemCategories) NotificationSignal.SYSTEM else NotificationSignal.NORMAL
            NotificationContent.isOtpOrSecurityCode(item.title, item.text) -> NotificationSignal.SECURITY
            muted -> NotificationSignal.SYSTEM
            item.hasPeople || item.category in peopleCategories -> NotificationSignal.PEOPLE
            item.category in systemCategories || (item.systemApp && item.category == null) -> NotificationSignal.SYSTEM
            else -> NotificationSignal.NORMAL
        }
    }
}

internal object NotificationGrouping {
    /** "now", "5m ago", "3h ago", "Yesterday", then a short date. */
    fun relativeTime(postTime: Long, now: Long, zone: ZoneId): String {
        val minutes = (now - postTime).coerceAtLeast(0L) / 60_000L
        if (minutes < 1) return "now"
        if (minutes < 60) return "${minutes}m ago"
        val posted = Instant.ofEpochMilli(postTime).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (posted == today) return "${minutes / 60}h ago"
        if (posted == today.minusDays(1)) return "Yesterday"
        return java.time.format.DateTimeFormatter.ofPattern("MMM d").format(posted)
    }
}

/** The one transient line above the input: what just happened, with Undo while it can still be undone. */
internal data class InboxNotice(val text: String, val undo: (() -> Unit)? = null, val id: Long = System.nanoTime())

/**
 * Lumo Inbox state (docs/design/NOTIFICATION_CENTER.md). Reads active notifications through
 * LumoNotificationListener off the main thread, resolves senders to contacts, and rebuilds the pure
 * [InboxModel] whenever the bus says notifications changed. Every change is optimistic so rows move
 * immediately: Done waits 4 s (the Undo window) before the system cancel, because a cancelled
 * notification can't be brought back.
 */
internal class NotificationCenterState(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = appContext.getSharedPreferences("lumo_inbox", Context.MODE_PRIVATE)
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private var refreshJob: Job? = null
    private var publishJob: Job? = null
    private var modes: Map<String, UiNotificationMode>? = null // Don't announce an empty inbox before its controls load.
    var readSource by mutableStateOf<PhoneInboxSource?>(null)
        private set
    private var active by mutableStateOf<List<LumoNotificationItem>>(emptyList())
    private val hidden = mutableSetOf<String>()
    private var history: Map<String, List<TimelineStep>> = emptyMap()
    private var contactsByKey: Map<String, InboxPerson?> = emptyMap()
    private val contactCache = HashMap<String, InboxPerson?>()
    private var pendingDone: Pair<List<LumoNotificationItem>, Job>? = null

    var frame by mutableStateOf(InboxFrame())
        private set
    var rules by mutableStateOf(InboxRules())
        private set
    var learning by mutableStateOf(InboxLearning())
        private set
    /** An expanded Digest/Held app line ([HELD_GROUP] for the Held footer's list). */
    var expanded by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<InboxNotice?>(null)
        private set
    /** The section a summary phrase just pointed at; it glows briefly. */
    var highlight by mutableStateOf<InboxSection?>(null)
        private set

    /** The list's scroll, shared with the shell clock so the clock scrolls away with the first row. */
    val list = LazyListState()

    /** NC's clock band item (clock + gap) and the list's top padding, in px; LumoInbox writes them on layout. */
    var clockBandPx = 0f
    var clockTopPx = 0f

    /** Pixels the clock moves up with the list, continuously until it is above the screen (InboxMetrics.clockScroll). */
    val clockScroll: Float?
        get() {
            val layout = list.layoutInfo
            if (layout.totalItemsCount == 0) return 0f
            val spacer = layout.visibleItemsInfo.firstOrNull()?.takeIf { it.key == "clock" }
            return InboxMetrics.clockScroll(spacer?.offset, clockBandPx, clockTopPx)
        }

    init {
        learning = readLearning()
        scope.launch {
            rules = withContext(Dispatchers.IO) { InboxPreferences.read(appContext) }
            val store = UiConfigStore.shared(appContext.filesDir)
            store.load()
            store.state.map { it.config }.distinctUntilChanged().collect { config ->
                modes = config.notificationRules
                refresh()
            }
        }
        scope.launch {
            LumoBus.events.collect { event ->
                if (event.type.startsWith("notification.") || event.type == WEB_SOURCES_EVENT || event.type == "context.web" || event.type == "view.updated") refresh()
            }
        }
    }

    fun refresh() {
        if (modes == null) return // The initial config emission starts the first complete read.
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(120) // a burst of posts (a group, a progress update) rebuilds once
            val (source, items, people) = withContext(Dispatchers.IO) {
                val (source, items) = LumoNotificationListener.inboxSnapshot(appContext)
                Triple(source, items, items.associate { it.key to contactFor(it) })
            }
            // Settings → Notifications edits the same file and posts notification.prefs.changed.
            rules = withContext(Dispatchers.IO) { InboxPreferences.read(appContext) }
            active = items
            contactsByKey = people
            readSource = source
            hidden.retainAll(items.map { it.key }.toSet())
            publish()
        }
    }

    /** Rebuilds the inbox off the main thread; also run on the minute tick so a code hides after 10 min. */
    fun publish() {
        val items = active.filterNot { it.key in hidden }
        val people = contactsByKey
        val taught = rules
        val modeByApp = modes ?: return
        val source = readSource ?: return // A minute tick / local action cannot finish the first read.
        publishJob?.cancel()
        publishJob = scope.launch {
            val (skills, attention, decisions) = withContext(Dispatchers.IO) {
                Triple(UiConfigStore.all(appContext, UiConfigStore.shared(appContext.filesDir).load().config), AttentionLog.read(appContext),
                    MemoryStore.skillState(appContext).decisions)
            }
            val (next, timelines) = withContext(Dispatchers.Default) {
                val timelines = InboxModel.advance(history, active)
                InboxModel.build(items, System.currentTimeMillis(), taught, { people[it.key] }, timelines, modeByApp, skills, attention, decisions) to timelines
            }
            history = timelines
            frame = InboxFrame(source, next)
            val lines = next.digest + next.held
            if (expanded != null && expanded != HELD_GROUP && lines.none { it.packageName == expanded }) expanded = null
        }
    }

    // ---- shade lifecycle ----

    fun onClosed() {
        expanded = null
        highlight = null
    }

    fun toggle(packageName: String) {
        expanded = if (expanded == packageName) null else packageName
    }

    fun showHeld(show: Boolean) { expanded = if (show) HELD_GROUP else null }

    fun point(section: InboxSection) {
        highlight = section
        if (section == InboxSection.HELD) expanded = HELD_GROUP
        scope.launch { delay(1_400); if (highlight == section) highlight = null }
    }

    // ---- acting in place ----

    private val shown = hashSetOf<String>()
    fun shown(keys: List<String>) {
        val skills = UiConfigStore.currentSkills().associateBy { it.id }
        val records = active.filter { it.key in keys }.flatMap { item ->
            frame.inbox.skillKeys[item.key].orEmpty().mapNotNull { key ->
                if (!shown.add(NotificationTap.revision(item) + key)) null else {
                    val skill = skills[key.substringBefore(':')] ?: return@mapNotNull null
                    key to minOf(item.postTime + skill.show.maxAge * 1000, skill.until ?: Long.MAX_VALUE)
                }
            }
        }
        scope.launch(Dispatchers.IO) { records.forEach { (key, expiry) -> AttentionLog.record(appContext, listOf(key), "shown", expiresAt = expiry) } }
    }

    private fun attention(keys: List<String>, event: String) {
        val stats = keys.flatMap { frame.inbox.skillKeys[it].orEmpty() }
        scope.launch(Dispatchers.IO) { AttentionLog.record(appContext, stats, event) }
    }

    fun open(item: LumoNotificationItem) {
        if (NotificationTap.open(appContext, item)) {
            attention(listOf(item.key), "opened")
            learn { it.opened(item.packageName) }
        }
    }

    /**
     * Swipe right / Done: hidden now, cancelled after the 4 s Undo window. [learn] counts the clear
     * toward learned quieting (app updates only; a person cleared is read, not unwanted).
     */
    fun done(keys: List<String>, label: String, learn: Boolean = true) {
        if (keys.isEmpty()) return
        commitDone()
        attention(keys, "dismissed")
        hidden += keys
        publish()
        val cleared = active.filter { it.key in keys }
        cleared.forEach { prefs.edit().putString(KEY_LABEL + it.packageName, it.app).apply() }
        val packages = if (learn) cleared.map { it.packageName }.distinct() else emptyList()
        val job = scope.launch {
            delay(UNDO_MS)
            commitDone()
        }
        pendingDone = cleared to job
        packages.forEach { pkg -> learn { it.cleared(pkg) } }
        notice = InboxNotice("Done \u00b7 $label", undo = {
            job.cancel()
            pendingDone = null
            hidden -= keys.toSet()
            packages.forEach { pkg -> learn { it.copy(cleared = it.cleared + (pkg to ((it.cleared[pkg] ?: 1) - 1).coerceAtLeast(0))) } }
            notice = null
            publish()
        })
    }

    private fun commitDone() {
        val (shown, job) = pendingDone ?: return
        pendingDone = null
        job.cancel()
        scope.launch {
            withContext(Dispatchers.IO) { shown.forEach { LumoNotificationListener.dismissExact(appContext, it) } }
            hidden -= shown.map { it.key }.toSet()
            refresh()
        }
    }

    fun snooze(keys: List<String>, choice: InboxModel.SnoozeChoice) {
        if (keys.isEmpty()) return
        hidden += keys
        publish()
        val duration = choice.untilMillis - System.currentTimeMillis()
        scope.launch {
            val ok = withContext(Dispatchers.IO) { keys.map { if (WebMessages.owns(it)) WebMessages.snooze(appContext, it, duration) else LumoNotificationListener.snooze(it, duration) }.all { it } }
            notice = InboxNotice(if (ok) "Snoozed until ${choice.label.removePrefix("1 hour").ifBlank { InboxModel.time(choice.untilMillis, zone) }}" else "Couldn't snooze; Android refused it")
            if (!ok) { hidden -= keys.toSet(); publish() }
        }
    }

    fun openProvider(item: LumoNotificationItem) {
        scope.launch {
            val opened = withContext(Dispatchers.IO) { LumoNotificationListener.openProvider(appContext, item) }
            if (!opened) notice = InboxNotice("The source could not be opened.")
        }
    }

    fun action(item: LumoNotificationItem, label: String) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { LumoNotificationListener.action(item, label) }
            if (ok) attention(listOf(item.key), "acted")
            notice = InboxNotice(if (ok) "$label \u00b7 ${item.app}" else "$label didn't run; open ${item.app}")
        }
    }

    fun startReply(row: NeedsRow) { row.replyTo?.let { attention(listOf(it.key), "acted"); NotificationTap.open(appContext, it, edit = true) } }

    fun openCode(code: CodeItem) {
        active.singleOrNull { it.key == code.key && it.postTime == code.postTime && InboxModel.code(it) == code.code }?.let(::open)
    }

    fun callBack(row: NeedsRow) {
        if (!LumoPhoneEntry.open(appContext, row.phone)) notice = InboxNotice("Couldn't open Lumo Phone.")
    }

    /** Copy puts the code on the clipboard only; it never leaves the phone (PrivacyPatterns drops codes from egress). */
    fun copy(text: String, what: String) {
        notice = InboxNotice(if (copySensitive(text, what)) "$what copied" else "Couldn't copy to clipboard.")
    }

    private fun copySensitive(text: String, what: String): Boolean = runCatching {
        val clipboard = appContext.getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText(what, text).apply {
            description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        })
        true
    }.getOrDefault(false)

    /** The app's name for a learned-quieting offer, even after its notifications are gone. */
    fun label(pkg: String): String = prefs.getString(KEY_LABEL + pkg, null) ?: runCatching {
        appContext.packageManager.getApplicationLabel(appContext.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun clearNotice(shown: InboxNotice) {
        if (notice?.id == shown.id) notice = null
    }

    // ---- teach (local, in Mind's system/preferences.md; undone in Settings → Notifications) ----

    fun teach(rule: TeachRule) {
        val next = rules.with(rule)
        save(next)
        notice = InboxNotice(when (rule.action) {
            TeachAction.ALWAYS_PERSON, TeachAction.ALWAYS_APP -> "Always showing ${rule.label}"
            TeachAction.QUIET_APP -> "${rule.label} goes to Held now"
            TeachAction.NEVER_APP -> "${rule.label} hidden here; still in History"
        }, undo = { save(next.without(rule)); notice = null })
    }

    fun forget(rule: TeachRule) = save(rules.without(rule))

    fun answerQuieting(pkg: String, label: String, quiet: Boolean) {
        learn { it.answered(pkg) }
        if (quiet) teach(TeachRule(TeachAction.QUIET_APP, pkg, label))
    }

    private fun save(next: InboxRules) {
        rules = next
        InboxPreferences.remember(next)
        publish()
        scope.launch(Dispatchers.IO) { InboxPreferences.write(appContext, next) }
    }

    private fun learn(change: (InboxLearning) -> InboxLearning) {
        learning = change(learning)
        val value = learning
        val json = JSONObject().put("cleared", JSONObject(value.cleared as Map<*, *>)).put("offered", org.json.JSONArray(value.offered.toList()))
        prefs.edit().putString(KEY_LEARNING, json.toString()).apply()
    }

    private fun readLearning(): InboxLearning = runCatching {
        val json = JSONObject(prefs.getString(KEY_LEARNING, null) ?: return InboxLearning())
        val cleared = json.optJSONObject("cleared")?.let { o -> o.keys().asSequence().associateWith { o.optInt(it) } }.orEmpty()
        val offered = json.optJSONArray("offered")?.let { a -> (0 until a.length()).map(a::optString).toSet() }.orEmpty()
        InboxLearning(cleared, offered)
    }.getOrDefault(InboxLearning())

    fun close() = scope.cancel()

    /**
     * The contact behind a sender, or null when unsure (then the row stays per app). Evidence in order:
     * an attached tel:/mailto:/contact URI, then a phone-number title, then an exact unique display-name match.
     */
    private fun contactFor(item: LumoNotificationItem): InboxPerson? {
        if (WebMessages.owns(item.key) || item.conversation != null) return null
        if (NotificationOrigin.isMail(item) && item.personUris.any { it.startsWith("mailto:") && NotificationOrigin.automatedSender(it) }) return null
        val personal = item.sender != null || item.hasPeople || item.category in personalCategories || InboxModel.isMissedCall(item)
        if (!personal) return null
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val name = InboxModel.senderOf(item)
        val evidence = item.personUris + name
        val cacheKey = evidence.joinToString("\u0000")
        synchronized(contactCache) { if (contactCache.containsKey(cacheKey)) return contactCache[cacheKey] }
        val found = runCatching {
            item.personUris.firstNotNullOfOrNull { uri ->
                when {
                    uri.startsWith("tel:") -> byPhone(uri.removePrefix("tel:"))
                    uri.startsWith("mailto:") -> byEmail(uri.removePrefix("mailto:"))
                    uri.startsWith("content://com.android.contacts/") -> byContactUri(Uri.parse(uri))
                    else -> null
                }
            } ?: (if (name.count(Char::isDigit) >= 7 && name.all { it.isDigit() || it in "+ -()" }) byPhone(name) else byName(name))
        }.getOrNull()
        synchronized(contactCache) { contactCache[cacheKey] = found }
        return found
    }

    private fun byPhone(number: String): InboxPerson? {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return appContext.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else InboxPerson(c.getLong(0).toString(), c.getString(1) ?: return null, number)
        }
    }

    private fun byEmail(email: String): InboxPerson? {
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI, Uri.encode(email))
        return appContext.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Email.CONTACT_ID, ContactsContract.CommonDataKinds.Email.DISPLAY_NAME), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else withPhone(c.getLong(0), c.getString(1) ?: return null)
        }
    }

    private fun byContactUri(uri: Uri): InboxPerson? =
        appContext.contentResolver.query(uri, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else withPhone(c.getLong(0), c.getString(1) ?: return null)
        }

    /** Only an exact, unique display-name match: two "Rahul"s stay separate rows. */
    private fun byName(name: String): InboxPerson? {
        if (name.isBlank() || name.length > 80) return null
        return appContext.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
            "${ContactsContract.Contacts.DISPLAY_NAME} = ? COLLATE NOCASE", arrayOf(name.trim()), null
        )?.use { c -> if (c.count != 1 || !c.moveToFirst()) null else withPhone(c.getLong(0), c.getString(1) ?: return null) }
    }

    private fun withPhone(id: Long, name: String): InboxPerson {
        val phone = runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?", arrayOf(id.toString()), null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        return InboxPerson(id.toString(), name, phone)
    }

    private fun launchApp(packageName: String) {
        val intent = appContext.packageManager.getLaunchIntentForPackage(packageName) ?: return
        runCatching { appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { LumoLog.record(LogEvent.NOTIFICATION_OPEN_FAILED, failure = it) }
    }

    companion object {
        /** Not a package name, so it never collides with an app line. */
        const val HELD_GROUP = " held"
        const val UNDO_MS = 4_000L
        private const val KEY_LEARNING = "learning"
        private const val KEY_LABEL = "label."
        private val personalCategories = setOf(Notification.CATEGORY_MESSAGE, Notification.CATEGORY_EMAIL, Notification.CATEGORY_CALL, "missed_call")
    }
}
