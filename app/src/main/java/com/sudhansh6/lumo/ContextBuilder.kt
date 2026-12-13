package com.sudhansh6.lumo

import android.content.Context
import android.location.Geocoder
import android.telephony.TelephonyManager
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.serialization.Serializable
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

@Serializable
data class ContextNote(val type: String, val createdAt: String, val text: String)

data class ContextNotification(
    val pkg: String, val app: String, val title: String, val text: String,
    val bigText: String, val subText: String, val category: String, val postTime: Long, val key: String
)

data class ContextCounts(
    val notifications: Int,
    val calendar: Int,
    val notes: Int,
    val journal: Int,
    val connectors: Int,
    val recentScreens: Int
) {
    fun summary() = "notifications=$notifications calendar=$calendar notes=$notes journal=$journal connectors=$connectors recent_screens=$recentScreens"
}

data class ContextSnapshot(val prompt: String, val fingerprint: String, val counts: ContextCounts)

/** Local-only consumers never reinterpret LOCAL_ONLY as an egress permission. */
internal suspend fun guardedLocalText(context: Context, text: String): String? {
    val bounded = text.take(4_000).takeIf { it.isNotBlank() } ?: return null
    // The semantic deadline can fail closed before returning spans. Apply deterministic local
    // secret filtering as well before a derived title/place can be written to the read model.
    val spans = PrivacyPatterns.find(bounded) ?: return null
    val clean = PrivacyPatterns.redact(bounded, spans)
    val assessment = SemanticPrivacyGuard.forRequest(context).inspect(clean)
    return if (assessment.verdict == PrivacyVerdict.DROP) null else assessment.egress?.value ?: clean
}



/** In-memory review only. The text is never stored, shared or logged. */
internal class CloudHomeReview internal constructor(
    val selected: Set<CloudSource>,
    val included: Map<CloudSource, Int>,
    val prompt: GuardedText?,
    val canConfirm: Boolean
) {
    val includedSources: Set<CloudSource> get() = included.keys
}

object ContextBuilder {

    /** Semantic labels exist only after a validated question; never infer them from prose. */
    fun meaning(item: Item, decision: Decision?): String? {
        if (item.facts.any { it in setOf("muted", "system", "quiet", "summary") }) return null
        val choices = decision?.takeIf { it.revision == SkillEngine.revision(item) }?.answers?.values.orEmpty()
            .filter { it.confidence >= .8 }.mapNotNull { it.choice }
        return choices.firstOrNull { it in setOf("flight", "trip", "stay", "car", "reservation", "restaurant", "food", "shipment", "bill", "missed_call") }
            ?: choices.firstOrNull { it in setOf("important_mail", "person", "message") }
    }

    private val routeCodes = Regex("\\b([A-Z]{3})\\s*(?:→|->|—|–)\\s*([A-Z]{3})\\b")
    private val datedInstant = Regex("20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?:Z|[+-][0-9]{2}:[0-9]{2})")
    private fun structured(item: Item): Item {
        val text = "${item.title}\n${item.text}"
        val route = routeCodes.find(text)
        val start = datedInstant.find(text)?.value?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        return item.copy(start = item.start ?: start, origin = route?.groupValues?.get(1) ?: item.origin, place = route?.groupValues?.get(2) ?: item.place,
            facts = item.facts + if (route != null && (item.source == "calendar" || start != null)) setOf("trip") else emptySet())
    }

    fun notification(n: LumoNotificationItem): Item = Item(n.key, if (n.isWebPreview) "web" else "notification", n.packageName,
        n.conversation ?: n.sender.orEmpty(), n.title, n.text, n.postTime, facts = buildSet {
            if (isTimer(n)) add("timer")
            if (isSystemStatus(n)) add("system")
            if (n.category in setOf("promo", "recommendation")) add("quiet")
            if (Regex("(?i)^(?:[0-9]+ (?:new |unread )?(?:messages?|notifications?|emails?))(?: from .*)?$").matches(n.title.trim()) ||
                n.title.isBlank() && n.text.isBlank()) add("summary")
            if (n.category in setOf("event", "reminder") && n.packageName in setOf("com.samsung.android.calendar", "com.google.android.calendar", "com.android.calendar")) add("calendar_notice")
            if (NotificationOrigin.isMail(n)) add("mail")
            if (n.secret || n.isWebPreview && (!WebMessages.verifiedIncoming(n) || n.ongoing || n.debugTest || NotificationContent.isOtpOrSecurityCode(n.title, n.text))) add("muted")
            if (n.ongoing) add("ongoing")
            if (n.media) add("media")
            if (n.category == "navigation") add("navigation")
            if (n.category == "call") add("call")
            if (n.ongoing && Rides.isRideApp(n.packageName)) add("meaning:ride")
            if (n.ongoing && n.packageName in setOf(TypedCardRules.ZOMATO, TypedCardRules.SWIGGY)) add("meaning:food")
            if (n.category != "email" && !NotificationOrigin.isMail(n) && (n.sender != null || n.category == "msg" || n.packageName in messagingApps)) { add("person"); add("message") }
            if (n.canReply || n.isWebPreview && WebMessages.verifiedIncoming(n)) add("reply")
            if (n.canOpen) add("open")
            if (InboxModel.isMissedCall(n)) add("missed_call")
            if (n.category == "reminder" && "calendar_notice" !in this) add("reminder")
            if (NotificationContent.isOtpOrSecurityCode(n.title, n.text)) add("code")
        }).let { if ("person" in it.facts && it.from.isBlank()) it.copy(from = n.title) else it }.let(::structured)
    /** Count-up status chronometers measure elapsed time, not an alarm. Calls have their own path. */
    fun isTimer(n: LumoNotificationItem) = n.category != "call" && (n.category == "stopwatch" || n.category == "alarm" || n.chronometer && n.countDown)
    fun isSystemStatus(n: LumoNotificationItem) = n.ongoing && !isTimer(n) && !n.media && n.category !in setOf("call", "navigation") &&
        !Rides.isRideApp(n.packageName) && n.packageName !in setOf(TypedCardRules.ZOMATO, TypedCardRules.SWIGGY) &&
        (n.systemApp || n.category in setOf("status", "sys", "service", "progress") || n.packageName == "com.sudhansh6.lumo" ||
            n.importance in 1..2) // A min/low-importance ongoing post (a battery meter) is status, as the Inbox already holds it.
    private val messagingApps = setOf("com.whatsapp", "com.whatsapp.w4b", "com.instagram.android", "com.Slack", "com.slack",
        "com.google.android.apps.messaging", "com.samsung.android.messaging")
    fun calendar(e: CalendarContext) = structured(Item("event:${e.id}:${e.startMillis}", "calendar", "Calendar", title = e.title,
        text = e.description, at = e.startMillis, end = e.endMillis, place = e.location, facts = if (e.allDay) setOf("reminder", "all-day") else setOf("reminder"), start = e.startMillis))
    fun mail(account: String, m: EmailMessage) = structured(Item(EmailRules.indexId(account, m), "mail", "Mail", m.from,
        m.subject, m.text, m.date))
    fun note(n: ContextNote): Item? = runCatching { Instant.parse(n.createdAt).toEpochMilli() }.getOrNull()?.let {
        Item("note:$it:${n.text.hashCode()}", "note", "Notes", title = HomeFloor.pageTitle(n.text), text = n.text, at = it)
    }
    fun arrival(country: String, city: String, at: Long) = Item("arrival:$at", "device", "Lumo", title = "Welcome to $city", at = at,
        place = city, facts = setOf("arrival", "arrived:$country"))


    fun items(context: Context, events: List<CalendarContext>, notices: List<LumoNotificationItem>, now: ZonedDateTime,
              test: Boolean = TestData.shown(context),
              canClassify: (LumoNotificationItem) -> Boolean = { true }): List<Item> {
        val at = now.toInstant().toEpochMilli()
        val config = UiConfigStore.shared(context.filesDir).state.value.config
        val rules = InboxPreferences.read(context)
        val items = buildList {
            notices.filter { !it.secret && it.packageName != context.packageName && it.postTime > MindFiles.forgottenAt(context.filesDir, MindSource.NOTIFICATION) }
                .filter { (config.notificationRules[it.packageName] ?: UiNotificationMode.NORMAL) != UiNotificationMode.MUTE && it.packageName !in rules.neverApps }
                .mapTo(this) { HomeNoticeEvidence.item(it, canClassify(it)) }
            events.mapTo(this, ::calendar)
            if (!test) {
                addAll(AuthoredConnectors.homeItems(context, config))
                EmailAccounts.all(context).filter { account ->
                    AskEvidenceScope.mail(account) != null && account.folders.any { it.name.equals("INBOX", true) }
                }.forEach { account ->
                    EmailAccounts.messages(context, account.id).asSequence().filter { it.folder.equals("INBOX", true) }
                        .filterNot(FocusEvidence::blockedMail).map { ContextBuilder.mail(account.id, it) }
                        .filter { at - it.at in 0..7 * 86400000L || it.start?.let { start -> start - at in 0..14 * 86400000L } == true }
                        .take(100).forEach { add(it) }
                }
                ContextStore.notes(context, now.toInstant()).mapNotNullTo(this, ::note)
                deviceArrival(context, at)?.let(::add)
                val outing = events.any { it.location.isNotBlank() && it.startMillis - at in 0..3600000 }
                if (outing && HookRuntime.outingBattery?.needsCharge == true) add(Item("battery", "device", "Lumo", at = at,
                    facts = setOf("battery_low", "outing")))
            }
            add(Item("clock", "device", "Lumo", at = at, facts = setOf("routine")))
            add(Item("apps-for-now", "device", "Lumo", at = at, facts = setOf("apps-for-now")))
        }
        return normalize(items, at)
    }

    /** Content duplicates may collapse only within the same source identity; web reply routes never merge. */
    fun contentKey(item: Item): List<String> = listOf(item.source, if (item.source == "web") item.id else item.app, item.from, item.title, item.text)

    fun normalize(items: List<Item>, at: Long): List<Item> {
        val eventTitles = items.filter { it.source == "calendar" }.mapTo(hashSetOf()) { it.title.trim().lowercase() }
        return items.filterNot { "calendar_notice" in it.facts && it.title.trim().lowercase() in eventTitles }
            .sortedBy { if (it.source == "calendar") kotlin.math.abs(it.at - at) else -it.at }
            .distinctBy { if (it.source == "calendar") listOf("calendar", it.title.trim().lowercase(), it.place) else contentKey(it) }

    }

    /** A timezone is not a city. Use a geocoded cached location, otherwise honestly show the country. */
    private fun deviceArrival(context: Context, now: Long): Item? {
        val prefs = context.getSharedPreferences("skill_device", Context.MODE_PRIVATE)
        val country = context.getSystemService(TelephonyManager::class.java)?.networkCountryIso.orEmpty().uppercase(Locale.ROOT)
        val zone = ZoneId.systemDefault().id
        val previous = prefs.getString("zone", null)
        if (previous == null || previous != zone || prefs.getString("country", "") != country) {
            val editor = prefs.edit().putString("zone", zone).putString("country", country)
            if (previous != null) {
                val city = RideCompare.pickup(context, cachedOnly = true)?.let { point ->
                    runCatching { Geocoder(context).getFromLocation(point.lat, point.lng, 1)?.firstOrNull()?.locality }.getOrNull()
                } ?: country.takeIf(String::isNotBlank)?.let { Locale("", it).displayCountry } ?: zone.substringAfterLast('/').replace('_', ' ')
                editor.putLong("arrival", now).putString("city", city).putString("arrivalCountry", country)
                LumoBus.publish("device.arrived")
            }
            editor.apply()
        }
        val arrived = prefs.getLong("arrival", 0)
        return if (arrived > 0 && now - arrived < 43200000) ContextBuilder.arrival(prefs.getString("arrivalCountry", "").orEmpty(),
            prefs.getString("city", "").orEmpty(), arrived) else null
    }


    const val DEFAULT_MAX_CHARS = 60_000

    fun selectNotifications(items: List<ContextNotification>, now: Instant): List<ContextNotification> {
        val since = now.minus(72, ChronoUnit.HOURS).toEpochMilli()
        return items.asSequence()
            .filter { it.postTime in since..now.toEpochMilli() }
            .distinct()
            .sortedByDescending { it.postTime }
            .take(150)
            .map { it.copy(title = it.title.take(400), text = it.text.take(400), bigText = it.bigText.take(400), subText = it.subText.take(400)) }
            .toList()
    }

    fun build(
        now: Instant,
        notifications: List<ContextNotification>,
        calendarEvents: List<String>,
        notes: List<ContextNote>,
        viewJson: String,
        maxChars: Int = DEFAULT_MAX_CHARS,
        webItems: List<WebContextItem> = emptyList(),
        journal: List<ContextNote> = emptyList(),
        recentScreens: List<String> = emptyList()
    ): String {
        val zoneNow = LumoTime.format(now)
        val selected = selectNotifications(notifications, now)
        val noteContent = notes.joinToString("\n") { "- ${it.createdAt} [${it.type}]: ${it.text}" }
        val journalContent = journal.joinToString("\n") { "- ${it.createdAt}: ${it.text}" }
        val calendarContent = calendarEvents.joinToString("\n") { "- $it" }
        // Website items are page sections now: keep the newest few and short, so they never crowd out the day.
        val webContent = webItems.sortedByDescending { it.ts }.take(30).joinToString("\n") { "- ${Instant.ofEpochMilli(it.ts)} [web] ${it.from}: ${it.preview.take(300)}" }
        val screensContent = recentScreens.distinct().take(12).joinToString("\n") { "- $it" }
        val prefix = "Now: $zoneNow\n\nCALENDAR (next 14 days):\n$calendarContent\n\nCONNECTED CONTEXT (recent connector items):\n$webContent\n\nNOTES (last 7 days; transcripts where available):\n$noteContent\n\nJOURNAL (last 7 days):\n$journalContent\n\nRECENTLY OPENED LUMO SCREENS (last 7 days):\n$screensContent\n\nCURRENT VIEW.JSON:\n$viewJson\n\nNOTIFICATIONS (last 72 hours, newest first):\n"
        val notificationLines = selected.map { n ->
            "- ${Instant.ofEpochMilli(n.postTime)} ${n.app} (${n.pkg}) title=${n.title} text=${n.text} bigText=${n.bigText} subText=${n.subText} category=${n.category} key=${n.key}"
        }
        var keep = notificationLines.size
        fun render(): String = prefix + notificationLines.take(keep).joinToString("\n") + "\n"
        var result = render()
        while (result.length > maxChars && keep > 0) {
            keep--
            result = render()
        }
        if (result.length > maxChars) result = result.take(maxChars)
        return result
    }

    fun snapshot(context: Context, now: Instant = LumoTime.now().toInstant()): ContextSnapshot {
        val files = context.filesDir
        val policy = UiConfigStore.shared(files).state.value.config.homeSignalPolicy
        val at = now.toEpochMilli()
        val notifications = LumoNotificationListener.inboxFeed(context)
            .filter { policy.visible(notification(it), at) }
            .map { ContextNotification(it.packageName, it.app, it.title, it.text, "", "", it.category.orEmpty(), it.postTime, it.key) }
        val selectedNotifications = selectNotifications(notifications, now)
        val allNotes = ContextStore.notes(context, now)
        val journal = ContextStore.journalNotes(context, now)
        val notes = allNotes.filterNot { it.type == "journal" }
        val calendarRows = ContextStore.upcomingCalendar(context, now)
        val calendar = calendarRows.map { event ->
            "${Instant.ofEpochMilli(event.startMillis)}–${Instant.ofEpochMilli(event.endMillis)} ${event.title}${event.location.takeIf(String::isNotBlank)?.let { " @ $it" }.orEmpty()}"
        }
        val webItems = ContextStore.webItems(context).filterNot { it.thread.startsWith("r:") }.filter { policy.visibleAt(Item("preview", "web", at = it.ts), at, it.source) }
        val recentScreens = OrchestratorStore.events(files, 100).asSequence()
            .filter { it.optString("type") == "screen.changed" && it.optLong("at") in now.minus(7, ChronoUnit.DAYS).toEpochMilli()..now.toEpochMilli() }
            .mapNotNull { row ->
                val payload = row.optJSONObject("payload") ?: return@mapNotNull null
                payload.optString("screen").takeIf(String::isNotBlank)?.let(::friendlyScreen)
                    ?: payload.optString("package").takeIf(String::isNotBlank)?.let { friendlyPackage(context, it) }
            }
            .distinct().take(12).toList()
        val viewFile = File(files, "view.json")
        val view = if (viewFile.isFile) runCatching { viewFile.readText() }.getOrDefault("{}") else runCatching { context.assets.open("view.json").bufferedReader().use { it.readText() } }.getOrDefault("{}")
        val prompt = build(now, notifications, calendar, notes, view, webItems = webItems, journal = journal, recentScreens = recentScreens)
        val counts = ContextCounts(selectedNotifications.size, calendarRows.size, notes.size, journal.size, webItems.size, recentScreens.size)
        return ContextSnapshot(prompt, fingerprint(calendarRows, selectedNotifications, notes + journal, webItems), counts)
    }

    internal suspend fun inspectHome(candidates: List<Triple<CloudSource, String, String?>>, guard: SemanticPrivacyGuard): List<PrivacyAssessment> =
        candidates.map { (source, text, sender) -> guard.inspect(text, sender, setOf(source)) }

    /** The review and the real Home request use the identical source selection and wire data. */
    internal suspend fun reviewCloudHome(context: Context, selected: Set<CloudSource>, now: Instant = LumoTime.now().toInstant()): CloudHomeReview {
        var candidateCount = 0
        var allowed = 0
        val denied = mutableMapOf<PrivacyReason, Int>()
        var finalReason: PrivacyReason? = null
        try {
            val guard = SemanticPrivacyGuard.forRequest(context)
            suspend fun approve(text: String, sources: Set<CloudSource>, sender: String? = null) = guard.inspect(text, sender, sources).cloudAllow()
            val homeSources = selected - CloudSource.notHome
            if (homeSources.isEmpty()) {
                val askReady = selected.any { it == CloudSource.ASK || it == CloudSource.FOCUS } &&
                    guard.inspect("A question about tomorrow’s schedule", sources = selected.intersect(setOf(CloudSource.ASK, CloudSource.FOCUS))).cloudAllow() != null
                return CloudHomeReview(selected.toSet(), emptyMap(), null, askReady)
            }
            val data = StringBuilder("Now: ${LumoTime.format(now)}\n")
            val policy = UiConfigStore.shared(context.filesDir).load().config.homeSignalPolicy
            val at = now.toEpochMilli()
            val candidates = buildList {
                if (CloudSource.CALENDAR in selected) ContextStore.upcomingCalendar(context, now).take(6).forEach {
                    add(Triple(CloudSource.CALENDAR, "${Instant.ofEpochMilli(it.startMillis)} · ${it.title} · ${it.location}", null))
                }
                if (CloudSource.NOTIFICATIONS in selected) LumoNotificationListener.feedItems()
                    .filterNot { it.debugTest || it.ongoing }.filter { policy.visible(notification(it), at) }.take(6).forEach {
                    add(Triple(CloudSource.NOTIFICATIONS, "${it.app}: ${it.title} — ${it.text}", it.sender))
                }
                if (CloudSource.WEB_MESSAGES in selected) ContextStore.webItems(context)
                    .filterNot { it.thread.startsWith("r:") }
                    .filter { policy.visibleAt(Item("preview", "web", at = it.ts), at, it.source) }.take(6).forEach {
                    add(Triple(CloudSource.WEB_MESSAGES, "${it.from}: ${it.preview.take(600)}", it.from))
                }
                if (CloudSource.MAIL in selected) EmailAccounts.all(context).flatMap { account ->
                    EmailAccounts.messages(context, account.id).filter { policy.visible(mail(account.id, it), at) }
                }.sortedByDescending { it.date }.take(6).forEach {
                        val sender = it.from.substringBefore('<').trim().trim('"').takeIf { name -> name.isNotEmpty() && '@' !in name }
                        add(Triple(CloudSource.MAIL, "${it.from}: ${it.subject} — ${it.text.take(600)}", sender))
                    }
                if (CloudSource.NOTES in selected) ContextStore.notes(context, now).takeLast(6).forEach {
                    add(Triple(CloudSource.NOTES, it.text, null))
                }
            }
            candidateCount = candidates.size
            val assessments = inspectHome(candidates, guard)
            val included = mutableMapOf<CloudSource, Int>()
            for ((index, candidate) in candidates.withIndex()) {
                val source = candidate.first
                val assessment = assessments[index]
                val approved = assessment.cloudAllow()
                if (approved == null) {
                    denied[assessment.reason] = denied.getOrDefault(assessment.reason, 0) + 1
                    continue
                }
                val line = "${source.label}: ${JSONObject.quote(approved.value)}\n"
                if (data.length + line.length > SemanticPrivacyGuard.MAX_CHARS) {
                    denied[PrivacyReason.PROMPT_LIMIT] = denied.getOrDefault(PrivacyReason.PROMPT_LIMIT, 0) + 1
                    continue
                }
                allowed++
                data.append(line)
                included[source] = included.getOrDefault(source, 0) + 1
            }
            // Custom Home instructions are user data, not bundled instructions.
            val steeringSource = CloudSource.HOME_STEERING
            if (included.isNotEmpty() && steeringSource in selected) {
                HomeSteering.read(context).takeUnless { it == HomeSteering.DEFAULT }?.let { approve(it, setOf(steeringSource)) }?.let { steering ->
                    val line = "Steering: ${JSONObject.quote(steering.value)}\n"
                    if (data.length + line.length <= SemanticPrivacyGuard.MAX_CHARS) {
                        data.append(line)
                        included[steeringSource] = 1
                    }
                }
            }
            val finalAssessment = if (included.isEmpty()) null else guard.inspect(data.toString(), sources = included.keys)
            finalReason = finalAssessment?.reason
            val prompt = finalAssessment?.cloudAllow()
            return CloudHomeReview(selected.toSet(), if (prompt == null) emptyMap() else included.toMap(), prompt, prompt != null)
        } finally {
            LumoLog.record(LogEvent.HOME_PRIVACY_REVIEW, count = candidateCount, allowed = allowed, privacyReasons = denied, state = finalReason)
        }
    }

    fun needsRefresh(context: Context, now: Instant = LumoTime.now().toInstant()): Boolean {
        val view = File(context.filesDir, "view.json")
        if (!view.isFile || view.length() == 0L) return true
        if (now.toEpochMilli() - view.lastModified() > 24 * 60 * 60 * 1000L) return true
        val saved = File(context.filesDir, "view/context.fingerprint").takeIf(File::isFile)?.let { runCatching { it.readText().trim() }.getOrDefault("") }.orEmpty()
        return saved.isNotBlank() && saved != snapshot(context, now).fingerprint
    }

    fun fromFiles(context: Context, now: Instant = LumoTime.now().toInstant()): String = snapshot(context, now).prompt

    private fun fingerprint(calendar: List<CalendarContext>, notifications: List<ContextNotification>, notes: List<ContextNote>, webItems: List<WebContextItem>): String {
        val calendarKey = calendar.sortedWith(compareBy<CalendarContext> { it.startMillis }.thenBy { it.id })
            .joinToString("|") { "${it.id}:${it.startMillis}:${it.endMillis}" }
        val travelKey = notifications
            .map { "${it.pkg}:${it.category.lowercase()}:${it.postTime}" }.sorted().joinToString("|")
        val webTravelKey = webItems
            .map { "${it.source}:${it.thread}:${it.ts}" }.sorted().joinToString("|")
        val days = notes.mapNotNull { note -> runCatching { OffsetDateTime.parse(note.createdAt).toLocalDate() }.getOrNull() }
            .distinct().sorted().joinToString("|")
        val source = "calendar=$calendarKey\ntravel=$travelKey\nweb_travel=$webTravelKey\nnote_days=$days"
        return MessageDigest.getInstance("SHA-256").digest(source.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun friendlyPackage(context: Context, packageName: String): String = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString().take(64)
    }.getOrDefault("App")

    private fun friendlyScreen(raw: String): String = when {
        raw.contains("main", ignoreCase = true) || raw.contains("home", ignoreCase = true) -> "Home"
        raw.contains("agent", ignoreCase = true) || raw.contains("activity", ignoreCase = true) -> "Activity"
        raw.contains("note", ignoreCase = true) -> "Notes"
        raw.contains("search", ignoreCase = true) -> "Search"
        raw.contains("setting", ignoreCase = true) -> "Settings"
        else -> "Lumo"
    }
}
