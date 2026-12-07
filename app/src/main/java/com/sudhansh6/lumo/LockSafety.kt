package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * One active notification as the lock surface receives it. Only [app] (the package label) may ever be shown.
 * [guardAllowed] is SemanticPrivacyGuard's verdict on title + text (true only for ALLOW); it defaults to false
 * so anything not inspected fails closed.
 */
data class LockNotice(
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val ongoing: Boolean = false,
    val guardAllowed: Boolean = false,
    val businessKind: NotificationMeaningKind? = null
)

/**
 * One calendar instance. [title] and [location] must already be SemanticPrivacyGuard ALLOW output (empty
 * otherwise); they are shown only through [LockSafety.safeTitle] / [LockSafety.safePlace].
 */
data class LockEvent(val id: Long, val title: String, val startMillis: Long, val endMillis: Long, val location: String = "")

enum class LockKind { SECURITY, EVENT, TRAVEL, DELIVERY, MONEY, HEALTH, MESSAGE, OTHER, PRIVATE, HIDDEN }

/** [status] always comes from LockSafety's own fixed vocabulary, never from the notification. */
data class LockVerdict(val kind: LockKind, val inferred: Boolean = false, val status: String = "")

data class LockLine(val key: String, val kind: LockKind, val text: String, val trailing: String = "", val inferred: Boolean = false)
data class LockFact(val label: String, val value: String)
data class LockLive(
    val key: String,
    val title: String,
    val heroLabel: String,
    val hero: String,
    val facts: List<LockFact>,
    val place: String?,
    val soon: Boolean,
    val titleMasked: Boolean
)
/** P3 header sentence: [bold] is the one bold count. */
data class LockHeader(val before: String, val bold: String = "", val after: String = "") {
    val text: String get() = before + bold + after
}
data class LockModel(val header: LockHeader, val live: LockLive?, val lines: List<LockLine>, val titlesAllowed: Boolean = false) {
    companion object { val EMPTY = LockModel(LockHeader("Nothing new."), null, emptyList()) }
}

/**
 * Decides what may appear while the phone is locked. It stacks on SemanticPrivacyGuard (docs/SECURITY_AUDIT.md,
 * Privacy guard v2): only guard-ALLOW items are classified and shown; any other verdict collapses to a count
 * with no label ("1 security check waiting", "N notifications"). For ALLOW items, tier 1 is deterministic
 * (package lists + fixed patterns) and unmatched notifications go to [LocalClassifier]. It fails closed: the only
 * notification-derived string that can reach the screen is the app label of a non-sensitive, guard-ALLOW app,
 * plus counts, times and fixed phrases from this file. Titles, bodies, senders, amounts and codes never pass.
 */
object LockSafety {
    const val MAX_LINES = 3
    private const val LIVE_AHEAD_MIN = 180L
    private const val SOON_MIN = 30L
    private const val ALL_DAY_MS = 20 * 60 * 60 * 1000L
    private const val MAX_TITLE = 40
    private const val MAX_PLACE = 32
    private const val MAX_APP = 24

    private val authApps = setOf(
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.duosecurity.duomobile",
        "com.okta.android.auth", "com.authy.authy"
    )
    private val moneyApps = setOf(
        "com.phonepe.app", "net.one97.paytm", "com.google.android.apps.nbu.paisa.user", "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile", "com.sbi.lotusintouch", "com.axis.mobile", "com.msf.kbank.mobile",
        "com.fampay.in", "com.dreamplug.androidapp", "com.mobikwik_new", "com.venmo", "com.squareup.cash",
        "com.paypal.android.p2pmobile", "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile",
        "com.americanexpress.android.acctsvcs.us", "com.konylabs.capitalone", "com.citi.citimobile",
        "com.robinhood.android", "com.zerodha.kite3", "com.coinbase.android"
    )
    private val healthApps = setOf(
        "com.sec.android.app.shealth", "com.google.android.apps.fitness", "com.fitbit.FitbitMobile",
        "org.iggymedia.periodtracker", "com.clue.android", "epic.mychart.android", "com.practo.fabric",
        "com.aranoah.healthkart.plus", "com.getsomeheadspace.android", "com.calm.android", "com.myfitnesspal.android"
    )
    /** Apps whose name alone says too much (dating, VPN, password managers): counted without a label. */
    private val privateApps = setOf(
        "com.tinder", "com.bumble.app", "co.hinge.app", "com.grindrapp.android", "com.okcupid.okcupid",
        "com.surfshark.vpnclient.android", "com.nordvpn.android", "com.expressvpn.vpn",
        "com.x8bit.bitwarden", "com.onepassword.android", "com.agilebits.onepassword", "com.lastpass.lpandroid"
    )
    /** Conversations: only a security prompt overrides "<app> · N new"; the topic of a chat is never shown. */
    private val chatApps = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.Slack", "com.google.android.gm",
        "com.microsoft.office.outlook", "com.instagram.android", "com.facebook.orca", "com.discord",
        "com.microsoft.teams", "com.linkedin.android", "com.snapchat.android", "com.google.android.apps.dynamite"
    )
    /** SMS also carries bank, delivery and code messages, so content rules run first. */
    private val smsApps = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms")
    private val systemApps = setOf("android", "com.android.systemui", "com.sudhansh6.lumo")

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
    private val security = rx(
        "\\b(otp|one[- ]?time (pass(word|code)?|code|pin)|verification code|security code|passcode|2fa|two[- ]factor|" +
            "auth(entication)? code|login code|sign[- ]?in (code|attempt|request)|new (sign[- ]?in|login|device)|signed in|" +
            "log(ged)? ?in (from|on|attempt)|was this you|is this you|confirm (it'?s|its) you|security (alert|check)|" +
            "suspicious|verify (your|it'?s|its)|password (reset|change)|unusual activity|is your (\\w+ )?code)\\b|\\bG-\\d{6}\\b"
    )
    private val money = rx(
        "₹|\\brs\\.? ?\\d|\\binr\\b|\\busd\\b|[\$€£] ?\\d|\\b(debited|credited|a/c|acct|account (no|number|ending)|balance|upi|" +
            "transaction|txn|payment|paid|refund|bill (due|of|is)|due (date|on)|statement|emi|card ending|credit card|debit card|loan|salary)\\b"
    )
    private val health = rx(
        "\\b(doctor|dr|clinic|hospital|prescription|pharmacy|medicine|medication|pills?|dose|therapy|therapist|counsell?ing|" +
            "lab (report|result)s?|test results?|diagnos\\w*|symptoms?|blood|glucose|insulin|period|ovulation|fertile|" +
            "pregnan\\w*|vaccin\\w*|appointment)\\b"
    )
    private val personal = rx("\\b(interview|lawyer|attorney|court|divorce|hearing|offer letter|resign\\w*|layoff|fired)\\b")
    private val longDigits = Regex("\\d{4,}")
    private val contact = rx("@|https?://|www\\.|\\.com\\b")
    private val videoCall = rx("meet\\.google|zoom\\.us|teams\\.microsoft|webex|https?://")

    private val deliveryStatus = listOf(
        rx("out for delivery") to "Out for delivery",
        rx("\\b(will be|to be|being) delivered\\b|on (its|the) way") to "On the way",
        rx("\\bdelivered\\b") to "Delivered",
        rx("arriving today") to "Arriving today",
        rx("arriving tomorrow") to "Arriving tomorrow",
        rx("\\b(shipped|dispatched)\\b") to "Shipped",
        rx("\\bdelay(ed)?\\b") to "Delayed"
    )
    private val travelStatus = listOf(
        rx("\\bcancell?ed\\b") to "Cancelled",
        rx("\\bdelay(ed)?\\b") to "Delayed",
        rx("gate (change|changed)") to "Gate change",
        rx("\\bboarding\\b") to "Boarding",
        rx("check-?in (is )?(now )?open") to "Check-in open"
    )

    /** Only an accepted local semantic label may promote an approved notice to a delivery or trip action. */
    fun classify(notice: LockNotice): LockVerdict {
        val pkg = notice.pkg
        val text = "${notice.title} ${notice.text}"
        return when {
            notice.ongoing || pkg in systemApps -> LockVerdict(LockKind.HIDDEN)
            pkg in authApps || security.containsMatchIn(text) -> LockVerdict(LockKind.SECURITY)
            !notice.guardAllowed -> LockVerdict(LockKind.PRIVATE)
            pkg in moneyApps -> LockVerdict(LockKind.MONEY)
            pkg in healthApps -> LockVerdict(LockKind.HEALTH)
            pkg in privateApps -> LockVerdict(LockKind.PRIVATE)
            pkg in chatApps -> LockVerdict(LockKind.MESSAGE)
            money.containsMatchIn(text) -> LockVerdict(LockKind.MONEY)
            health.containsMatchIn(text) -> LockVerdict(LockKind.HEALTH)
            personal.containsMatchIn(text) -> LockVerdict(LockKind.PRIVATE)
            pkg in smsApps -> LockVerdict(LockKind.MESSAGE)
            notice.businessKind == NotificationMeaningKind.SHIPMENT ->
                LockVerdict(LockKind.DELIVERY, inferred = true, status = status(text, deliveryStatus, "Delivery update"))
            notice.businessKind == NotificationMeaningKind.TRAVEL ->
                LockVerdict(LockKind.TRAVEL, inferred = true, status = status(text, travelStatus, "Trip update"))
            else -> LockVerdict(LockKind.PRIVATE)
        }
    }

    private fun status(text: String, table: List<Pair<Regex, String>>, fallback: String): String =
        table.firstOrNull { it.first.containsMatchIn(text) }?.second ?: fallback

    /** An event title, only when the user allowed titles and it is generic (no health/money/security/personal words, codes, contacts). */
    fun safeTitle(title: String, allowed: Boolean): String? {
        val value = title.trim().replace(Regex("\\s+"), " ")
        if (!allowed || value.isEmpty() || value.length > MAX_TITLE) return null
        if (sensitive(value) || longDigits.containsMatchIn(value) || contact.containsMatchIn(value)) return null
        return value
    }

    /** The place to be: "Video call" for links, else the first address segment without numbers. */
    fun safePlace(location: String, allowed: Boolean): String? {
        val value = location.trim()
        if (!allowed || value.isEmpty()) return null
        if (videoCall.containsMatchIn(value)) return "Video call"
        val first = value.substringBefore(',').trim()
        if (first.isEmpty() || first.length > MAX_PLACE || first.any(Char::isDigit) || sensitive(first) || contact.containsMatchIn(first)) return null
        return first
    }

    private fun sensitive(value: String) =
        security.containsMatchIn(value) || money.containsMatchIn(value) || health.containsMatchIn(value) || personal.containsMatchIn(value)

    private fun appLabel(app: String): String? = app.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() && it.length <= MAX_APP }

    fun compose(
        notices: List<LockNotice>,
        events: List<LockEvent>,
        nowMillis: Long,
        zone: ZoneId,
        allowTitles: Boolean,
        is24h: Boolean,
        hiddenLive: Set<String> = emptySet(),
        locale: Locale = Locale.getDefault()
    ): LockModel {
        val clock = DateTimeFormatter.ofPattern(if (is24h) "H:mm" else "h:mm a", locale)
        val hero = DateTimeFormatter.ofPattern(if (is24h) "H:mm" else "h:mm", locale)
        fun time(ms: Long) = clock.format(Instant.ofEpochMilli(ms).atZone(zone))
        val endOfDay = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val timed = events.filter { it.endMillis > nowMillis && it.endMillis - it.startMillis < ALL_DAY_MS }.sortedBy { it.startMillis }
        val liveEvent = timed.firstOrNull { it.startMillis <= nowMillis + LIVE_AHEAD_MIN * 60_000 && liveKey(it) !in hiddenLive }
        val live = liveEvent?.let { event ->
            val title = safeTitle(event.title, allowTitles)
            val started = event.startMillis <= nowMillis
            val minutes = ChronoUnit.MINUTES.between(Instant.ofEpochMilli(nowMillis), Instant.ofEpochMilli(if (started) event.endMillis else event.startMillis))
            LockLive(
                key = liveKey(event),
                title = title ?: "Event",
                heroLabel = if (started) "Ends" else "Starts",
                hero = hero.format(Instant.ofEpochMilli(if (started) event.endMillis else event.startMillis).atZone(zone)),
                facts = if (started) listOf(LockFact("Left", duration(minutes)), LockFact("Started", time(event.startMillis)))
                else listOf(LockFact("In", duration(minutes)), LockFact("Ends", time(event.endMillis))),
                place = safePlace(event.location, allowTitles),
                soon = started || minutes <= SOON_MIN,
                titleMasked = title == null
            )
        }

        val eventLines = timed.filter { it !== liveEvent && it.startMillis in nowMillis until endOfDay }.map { event ->
            val minutes = ChronoUnit.MINUTES.between(Instant.ofEpochMilli(nowMillis), Instant.ofEpochMilli(event.startMillis))
            Ranked(1, event.startMillis, LockLine("event:${event.id}:${event.startMillis}", LockKind.EVENT, safeTitle(event.title, allowTitles) ?: "Event", "${time(event.startMillis)} · ${relative(minutes)}"))
        }

        val judged = notices.map { it to classify(it) }.filter { it.second.kind != LockKind.HIDDEN }
        val noticeLines = mutableListOf<Ranked>()
        fun counted(kind: LockKind, rank: Int, one: String, many: String) {
            val group = judged.filter { it.second.kind == kind }
            if (group.isEmpty()) return
            val latest = group.maxOf { it.first.postTime }
            val text = if (group.size == 1) "1 $one" else "${group.size} $many"
            noticeLines += Ranked(rank, -latest, LockLine(kind.name.lowercase(), kind, text, time(latest), group.all { it.second.inferred }))
        }
        counted(LockKind.SECURITY, 0, "security check waiting", "security checks waiting")
        counted(LockKind.MONEY, 4, "payment update", "payment updates")
        counted(LockKind.HEALTH, 5, "health update", "health updates")
        val unlabeled = judged.filter { it.second.kind == LockKind.PRIVATE || appLabel(it.first.app) == null && it.second.kind in perApp }
        if (unlabeled.isNotEmpty()) {
            val latest = unlabeled.maxOf { it.first.postTime }
            noticeLines += Ranked(8, -latest, LockLine("private", LockKind.PRIVATE, if (unlabeled.size == 1) "1 notification" else "${unlabeled.size} notifications", time(latest)))
        }
        judged.filter { it.second.kind in perApp && appLabel(it.first.app) != null }
            .groupBy { it.second.kind to it.first.pkg }
            .forEach { (group, items) ->
                val (kind, pkg) = group
                val newest = items.maxBy { it.first.postTime }
                val label = appLabel(newest.first.app)!!
                val change = if (kind == LockKind.MESSAGE || kind == LockKind.OTHER) "${items.size} new" else newest.second.status
                val rank = when (kind) { LockKind.TRAVEL -> 2; LockKind.DELIVERY -> 3; LockKind.MESSAGE -> 6; else -> 7 }
                noticeLines += Ranked(rank, -newest.first.postTime, LockLine("$kind:$pkg", kind, "$label · $change", time(newest.first.postTime), items.all { it.second.inferred }))
            }

        val lines = (eventLines + noticeLines).sortedWith(compareBy<Ranked> { it.rank }.thenBy { it.order }).take(MAX_LINES).map { it.line }
        val things = (if (live != null) 1 else 0) + eventLines.size + judged.count { it.second.kind in attention }
        val fresh = judged.count { it.second.kind !in attention }
        val header = when {
            things > 0 -> LockHeader("You have ", plural(things, "thing", "things"), " today.")
            fresh > 0 -> LockHeader("", plural(fresh, "new notification", "new notifications"), ".")
            else -> LockHeader("Nothing new.")
        }
        return LockModel(header, live, lines, allowTitles)
    }

    private val perApp = setOf(LockKind.TRAVEL, LockKind.DELIVERY, LockKind.MESSAGE, LockKind.OTHER)
    private val attention = setOf(LockKind.SECURITY, LockKind.TRAVEL, LockKind.DELIVERY, LockKind.MONEY, LockKind.HEALTH)

    private data class Ranked(val rank: Int, val order: Long, val line: LockLine)

    fun liveKey(event: LockEvent) = "event:${event.id}:${event.startMillis}"

    private fun plural(count: Int, one: String, many: String) = if (count == 1) "1 $one" else "$count $many"

    private fun relative(minutes: Long) = duration(minutes).let { if (it == "now") it else "in $it" }

    private fun duration(minutes: Long): String {
        val m = minutes.coerceAtLeast(0)
        return when {
            m < 1 -> "now"
            m < 60 -> "$m min"
            m % 60 == 0L -> "${m / 60} h"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}
