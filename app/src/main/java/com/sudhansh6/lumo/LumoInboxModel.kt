package com.sudhansh6.lumo

import android.app.Notification
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Lumo Inbox (docs/design/NOTIFICATION_CENTER.md): the pure, unit-tested half. Everything here is a
 * function of the active notifications, the user's taught rules and the clock; no Context. The
 * Android half (contacts, listener actions, storage) is NotificationCenterState.
 */

/** A notification sender Lumo resolved to one contact, so their SMS, WhatsApp and mail merge into one row. */
internal data class InboxPerson(val id: String, val name: String, val phone: String? = null)

/** Inbox sections, top to bottom. A summary phrase points at one of them. */
internal enum class InboxSection { NEEDS, MOTION, CODES, DIGEST, HELD }

/** Where one notification goes. [HIDDEN] is only "Never show <app>"; History still has it. */
internal enum class InboxKind { NEEDS, MOTION, CODE, DIGEST, HELD, HIDDEN }

/** Live kinds detected deterministically (category, extras, K's typed-card templates); [PLAIN] otherwise. */
internal enum class MotionKind { RIDE, FOOD, PACKAGE, FLIGHT, TIMER, MEDIA, PROGRESS, NAVIGATION, CALL, PLAIN }

/** One row of Needs you: a person across apps, or one actionable item (a reminder, a security alert). */
internal data class NeedsRow(
    val id: String,
    val name: String,
    val person: Boolean,
    /** Newest first. */
    val items: List<LumoNotificationItem>,
    val missedCalls: Int = 0,
    val phone: String? = null,
    val pinned: Boolean = false,
    /** Android itself says this needs you (a contact, a messaging post, a call, an app's reminder); only these are counted. */
    val confident: Boolean = true
) {
    val latest: LumoNotificationItem get() = items.first()
    val keys: List<String> get() = items.map { it.key }
    /** Monochrome app badges, one per app the person reached you on. */
    val badges: List<String> get() = items.map { it.iconPackageName }.distinct()
    /** Bind the draft to the visible message. Never substitute another row's Android reply action. */
    val replyTo: LumoNotificationItem? get() = latest.takeIf { InboxReply.eligible(it) }
    /** The latest notification's own actions, minus the ones Lumo draws itself (Reply, Call back). */
    val actions: List<String> get() = latest.actions.filterNot { it.equals("Reply", ignoreCase = true) || it.equals("Call back", ignoreCase = true) }
    val message: String get() {
        val text = InboxModel.messageOf(latest)
        return if (missedCalls > 0 && InboxModel.isMissedCall(latest)) "Missed call" + (if (missedCalls > 1) " \u00b7 ${missedCalls}\u00d7" else "") else text
    }
}

/** A step of a thing in motion: "Out for delivery 11:40". */
internal data class TimelineStep(val label: String, val atMillis: Long)

/** One evolving card per thing: its latest state, facts found in the text, a progress line, the next step. */
internal data class MotionCard(
    val id: String,
    val kind: MotionKind,
    val item: LumoNotificationItem,
    val keys: List<String>,
    val title: String,
    val status: String,
    /** Only what the notification says ("3 min away", a plate, "Gate 32"); never invented. */
    val facts: List<String>,
    /** 0..1, or null when the notification gives none (then no line is drawn). */
    val progress: Float?,
    val next: String?,
    val timeline: List<TimelineStep>,
    val typed: TypedCard? = null
) {
    /** The app declared it live (media, call, timer, progress, navigation, an ongoing ride/food post); text-matched kinds aren't. */
    val confident: Boolean get() = InboxModel.declaredLive(kind, item)
}

/** [confident]: the number sits next to a cue ("OTP", "code is"), not just any 4–8 digits in a security post. */
internal data class CodeItem(val key: String, val app: String, val iconPackage: String, val code: String, val postTime: Long, val test: Boolean, val confident: Boolean = true)

/** All of one app's digest (or held) notifications, newest first: ONE line, expandable in place. */
internal data class DigestLine(val packageName: String, val app: String, val iconPackage: String, val items: List<LumoNotificationItem>) {
    val latest: LumoNotificationItem get() = items.first()
    val keys: List<String> get() = items.map { it.key }
}

internal data class Inbox(
    val needs: List<NeedsRow> = emptyList(),
    val motion: List<MotionCard> = emptyList(),
    val codes: List<CodeItem> = emptyList(),
    val digest: List<DigestLine> = emptyList(),
    val held: List<DigestLine> = emptyList(),
    val skillKeys: Map<String, List<String>> = emptyMap()
) {
    val heldCount: Int get() = held.filterNot { it.packageName == " system" }.sumOf { it.items.size }
    val digestCount: Int get() = digest.sumOf { it.items.size }
    val caughtUp: Boolean get() = needs.isEmpty() && motion.isEmpty() && codes.isEmpty() && digest.isEmpty()
    val isEmpty: Boolean get() = caughtUp && held.isEmpty()
}

/** What a row's pill does. [App] runs the notification's own action by its label. */
internal sealed interface RowAction {
    val label: String
    data object Reply : RowAction { override val label = "Reply" }
    data object CallBack : RowAction { override val label = "Call back" }
    data object Done : RowAction { override val label = "Done" }
    data object Snooze : RowAction { override val label = "Snooze…" }
    data class App(override val label: String) : RowAction
    data class OpenProvider(val app: String) : RowAction { override val label = "Open $app" }
}

/** At most one pill on the row plus "⋯" for [more]: a row's actions never wrap onto a second line. */
internal data class RowActions(val primary: RowAction?, val more: List<RowAction>)

/** A bold, tappable phrase of the summary sentence and the plain words after it. */
internal data class InboxPhrase(val bold: String, val tail: String = "", val target: InboxSection? = null)

/** What the user taught Lumo (long-press → Teach), kept in Mind's `system/preferences.md`. */
internal enum class TeachAction(val line: String) {
    ALWAYS_PERSON("Always show person"), ALWAYS_APP("Always show app"), QUIET_APP("Quiet app"), NEVER_APP("Never show app")
}

internal data class TeachRule(val action: TeachAction, val key: String, val label: String)

internal data class InboxRules(val rules: List<TeachRule> = emptyList()) {
    private fun keys(action: TeachAction) = rules.filter { it.action == action }.mapTo(HashSet()) { it.key }
    val alwaysPeople: Set<String> get() = keys(TeachAction.ALWAYS_PERSON)
    val alwaysApps: Set<String> get() = keys(TeachAction.ALWAYS_APP)
    val quietApps: Set<String> get() = keys(TeachAction.QUIET_APP)
    val neverApps: Set<String> get() = keys(TeachAction.NEVER_APP)

    /** An app has one standing rule at a time: teaching Quiet replaces Always/Never for that app. */
    fun with(rule: TeachRule): InboxRules {
        val appRule = rule.action != TeachAction.ALWAYS_PERSON
        val kept = rules.filterNot { it.key == rule.key && (it.action == rule.action || (appRule && it.action != TeachAction.ALWAYS_PERSON)) }
        return InboxRules(kept + rule)
    }

    fun without(rule: TeachRule): InboxRules = InboxRules(rules.filterNot { it.action == rule.action && it.key == rule.key })

    fun toMarkdown(): String = buildString {
        append("# Notification preferences\n\n")
        append("Lumo Inbox follows these. Remove a line here or in Settings \u2192 Notifications to undo it.\n")
        if (rules.isNotEmpty()) append('\n')
        rules.forEach { append("- ${it.action.line}: ${it.label.replace('\n', ' ').trim()} (${it.key})\n") }
    }

    companion object {
        private val line = Regex("""^- (Always show person|Always show app|Quiet app|Never show app): (.*) \(([^()\n]+)\)\s*$""")

        fun parse(markdown: String?): InboxRules = InboxRules(markdown.orEmpty().lineSequence().mapNotNull { raw ->
            val m = line.matchEntire(raw.trim()) ?: return@mapNotNull null
            val action = TeachAction.entries.first { it.line == m.groupValues[1] }
            TeachRule(action, m.groupValues[3].trim(), m.groupValues[2].trim())
        }.distinctBy { it.action to it.key }.toList())
    }
}

/** Learned quieting: suggest, don't act. Counts clears without an open, per app; offers once. */
internal data class InboxLearning(val cleared: Map<String, Int> = emptyMap(), val offered: Set<String> = emptySet()) {
    fun cleared(pkg: String) = copy(cleared = cleared + (pkg to (cleared[pkg] ?: 0) + 1))
    fun opened(pkg: String) = copy(cleared = cleared - pkg)
    /** Asked once, whichever way the user answered. */
    fun answered(pkg: String) = copy(cleared = cleared - pkg, offered = offered + pkg)

    fun suggestion(rules: InboxRules): Pair<String, Int>? = cleared.entries
        .filter { (pkg, n) -> n >= THRESHOLD && pkg !in offered && pkg !in rules.quietApps && pkg !in rules.alwaysApps && pkg !in rules.neverApps }
        .maxByOrNull { it.value }?.let { it.key to it.value }

    companion object { const val THRESHOLD = 5 }
}

internal object InboxModel {
    const val CODE_TTL_MS = 10L * 60_000L

    private val foodApps = setOf("in.swiggy.android", "com.application.zomato", "com.ubercab.eats", "com.grofers.customer", "com.zeptoconsumerapp", "com.done.faasos")
    private val minutesAway = Regex("""(?i)\b(\d{1,2})\s*(?:min|mins|minutes)\b""")
    private val plate = Regex("""\b([A-Z]{2}\s?\d{1,2}\s?[A-Z]{1,3}\s?\d{3,4})\b""")
    private val missedCount = Regex("""(?i)\b(\d+)\s+missed (?:voice |video )?calls\b""")
    private val codeAfterCue = Regex("""(?i)(?:code|otp|pin|passcode|password)\D{0,24}?\b(\d{4,8})\b""")
    private val codeBeforeCue = Regex("""(?i)\b(\d{4,8})\b\D{0,24}?(?:is your|is the|code|otp)""")
    private val anyCode = Regex("""\b\d{4,8}\b""")
    /** Kinds only the app's own structure (category, extras) produces. */
    private val structuralLive = setOf(MotionKind.MEDIA, MotionKind.CALL, MotionKind.NAVIGATION, MotionKind.TIMER, MotionKind.PROGRESS, MotionKind.PLAIN)

    /** Mail and newsletters carry a sender Person and transactional words; neither makes them personal or typed. */
    private val mailApps = setOf("com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.yahoo.mobile.client.android.mail", "ch.protonmail.android")
    private fun isMail(item: LumoNotificationItem) = item.packageName in mailApps || item.category == Notification.CATEGORY_EMAIL
    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    // ---- classification ----

    fun isMissedCall(item: LumoNotificationItem): Boolean =
        item.category == "missed_call" || (item.category == Notification.CATEGORY_CALL && !item.ongoing)

    /** A human wrote this: a messaging notification or an attached person. Email counts only for a known contact. */
    fun isPersonal(item: LumoNotificationItem, contact: InboxPerson?): Boolean =
        if (isMail(item)) contact != null
        else item.category == Notification.CATEGORY_MESSAGE || item.sender != null || item.hasPeople

    /** See [MotionCard.confident]. A ride or food app counts only while its post is ongoing (the app says it's live). */
    fun declaredLive(kind: MotionKind, item: LumoNotificationItem): Boolean = kind in structuralLive ||
        (item.ongoing && ((kind == MotionKind.RIDE && Rides.isRideApp(item.packageName)) || (kind == MotionKind.FOOD && item.packageName in foodApps)))

    /** The one-time code in a security notification, or null. A known contact's message is never a code. */
    fun code(item: LumoNotificationItem, contact: InboxPerson? = null): String? {
        if (contact != null && isPersonal(item, contact)) return null
        if (!NotificationContent.isOtpOrSecurityCode(item.title, item.text)) return null
        val text = "${item.title}\n${item.text}"
        return codeAfterCue.find(text)?.groupValues?.get(1) ?: codeBeforeCue.find(text)?.groupValues?.get(1) ?: anyCode.find(text)?.value
    }

    /** The code sits next to its cue ("OTP 482913", "482913 is your code"), not merely somewhere in a security post. */
    private fun cued(item: LumoNotificationItem): Boolean {
        val text = "${item.title}\n${item.text}"
        return codeAfterCue.containsMatchIn(text) || codeBeforeCue.containsMatchIn(text)
    }

    fun motionKind(item: LumoNotificationItem): MotionKind? {
        val c = item.category
        return when {
            item.media -> MotionKind.MEDIA
            // An airline's fare promo is not your flight; a store's deal is not your package.
            c == Notification.CATEGORY_PROMO || c == Notification.CATEGORY_RECOMMENDATION -> null
            c == Notification.CATEGORY_CALL && item.ongoing -> MotionKind.CALL
            c == Notification.CATEGORY_NAVIGATION -> MotionKind.NAVIGATION
            ContextBuilder.isTimer(item) -> MotionKind.TIMER
            item.category == Notification.CATEGORY_MESSAGE || item.sender != null || isMail(item) -> null
            item.ongoing && Rides.isRideApp(item.packageName) -> MotionKind.RIDE
            item.ongoing && item.packageName in foodApps -> MotionKind.FOOD
            item.progressMax > 0 || item.indeterminate -> MotionKind.PROGRESS
            item.ongoing && NotificationSignals.of(item) == NotificationSignal.LIVE -> MotionKind.PLAIN
            else -> null
        }
    }

    /** Presentation policy only; SkillEngine + Ranker own what needs the user on both surfaces. */
    fun kind(item: LumoNotificationItem, now: Long, rules: InboxRules, contact: InboxPerson? = null,
             webMode: UiNotificationMode = UiNotificationMode.NORMAL, skills: List<Skill> = UiConfigStore.currentSkills(),
             attention: Map<String, Attention> = emptyMap(), decisions: Map<String, Decision> = emptyMap()): InboxKind {
        if (item.secret || item.packageName in rules.neverApps || webMode == UiNotificationMode.MUTE ||
            item.isWebPreview && (!WebMessages.verifiedIncoming(item) || item.ongoing || item.debugTest ||
                now - item.postTime > 86400000 || NotificationContent.isOtpOrSecurityCode(item.title, item.text))) return InboxKind.HIDDEN
        if (item.packageName in rules.quietApps || webMode == UiNotificationMode.QUIET || item.importance in 1..2) return InboxKind.HELD
        val normalized = normalized(item, contact)
        val hit = Ranker.rank(SkillEngine.evaluate(listOf(normalized), skills, now, decisions = decisions), attention, now).firstOrNull()
        return when {
            hit == null -> InboxKind.HELD
            "code" in normalized.facts && code(item, contact) != null -> InboxKind.CODE
            item.ongoing && motionKind(item) != null && webMode != UiNotificationMode.DIGEST -> InboxKind.MOTION
            hit.skill.show.section == "needs" && webMode != UiNotificationMode.DIGEST -> InboxKind.NEEDS
            hit.skill.show.section == "now" -> InboxKind.MOTION
            else -> InboxKind.DIGEST
        }
    }

    private fun normalized(item: LumoNotificationItem, contact: InboxPerson?): Item = ContextBuilder.notification(item).let {
        it.copy(facts = if (contact != null) it.facts - "code" + setOf("contact", "person", "message") else it.facts)
    }

    // ---- building ----

    /**
     * The whole inbox. [contacts] resolves a sender to a contact (null when unsure: then the row stays
     * per app). [history] holds earlier states of updated notifications ([advance]) for the timelines.
     */
    fun build(
        items: List<LumoNotificationItem>,
        now: Long,
        rules: InboxRules = InboxRules(),
        contacts: (LumoNotificationItem) -> InboxPerson? = { null },
        history: Map<String, List<TimelineStep>> = emptyMap(),
        /** UiConfig.notificationRules: each item takes its own app's (or site host's) mode, never another's. */
        modes: Map<String, UiNotificationMode> = emptyMap(),
        skills: List<Skill> = UiConfigStore.currentSkills(), attention: Map<String, Attention> = emptyMap(),
        decisions: Map<String, Decision> = emptyMap()
    ): Inbox {
        val unique = items.sortedByDescending { it.postTime }.distinctBy { ContextBuilder.contentKey(ContextBuilder.notification(it)) }
        val normalized = unique.map { normalized(it, contacts(it)) }
        val hits = Ranker.rank(SkillEngine.evaluate(normalized, skills, now, decisions = decisions), attention, now, Int.MAX_VALUE)
        val selected = hits.flatMap { it.items }.mapTo(hashSetOf()) { it.id }
        val order = hits.flatMap { it.items }.mapIndexed { index, item -> item.id to index }.toMap()
        val byKind = unique.sortedBy { order[it.key] ?: Int.MAX_VALUE }.groupBy { item ->
            val kind = kind(item, now, rules, contacts(item), modes[item.packageName] ?: UiNotificationMode.NORMAL, skills, attention, decisions)
            if (kind in setOf(InboxKind.NEEDS, InboxKind.MOTION, InboxKind.DIGEST) && item.key !in selected) InboxKind.HELD else kind
        }
        val held = byKind[InboxKind.HELD].orEmpty()
        val system = held.filter(ContextBuilder::isSystemStatus)
        return Inbox(
            needs = needs(byKind[InboxKind.NEEDS].orEmpty(), rules, contacts),
            motion = motion(byKind[InboxKind.MOTION].orEmpty(), history),
            codes = byKind[InboxKind.CODE].orEmpty().map { CodeItem(it.key, it.app, it.iconPackageName, code(it, contacts(it))!!, it.postTime, it.debugTest, confident = cued(it)) },
            digest = lines(byKind[InboxKind.DIGEST].orEmpty()),
            held = lines(held - system.toSet()) + if (system.isEmpty()) emptyList() else listOf(DigestLine(" system", "System", system.first().iconPackageName, system)),
            skillKeys = hits.flatMap { hit -> hit.items.map { it.id to hit.attentionKey } }.groupBy({ it.first }, { it.second })
        )
    }

    private fun needs(items: List<LumoNotificationItem>, rules: InboxRules, contacts: (LumoNotificationItem) -> InboxPerson?): List<NeedsRow> =
        items.groupBy { identity(it, contacts(it)) }.map { (id, group) ->
            val sorted = group.sortedByDescending { it.postTime }
            val first = sorted.first()
            val contact = sorted.firstNotNullOfOrNull(contacts)
            val personal = sorted.any { isPersonal(it, contact) || isMissedCall(it) }
            val name = contact?.name ?: if (personal) senderOf(first) else first.title.ifBlank { first.app }
            val calls = sorted.filter(::isMissedCall).sumOf { item -> missedCount.find("${item.title} ${item.text}")?.groupValues?.get(1)?.toIntOrNull() ?: 1 }
            val pinned = name.norm() in rules.alwaysPeople
            NeedsRow(
                id, name, personal, sorted, missedCalls = calls,
                phone = contact?.phone ?: sorted.firstNotNullOfOrNull { phoneOf(it) },
                pinned = pinned,
                // The user's own Always-show rule is confident too.
                confident = true // Every row was selected by the shared skills + ranker.
            )
        }

    /** Same contact → one row; otherwise the same sender in the same app; a non-person item is its own row. */
    private fun identity(item: LumoNotificationItem, contact: InboxPerson?): String = when {
        // A web preview has a source and a local thread, not a verified address-book identity.
        WebMessages.owns(item.key) -> "i:${item.key}"
        contact != null -> "p:${contact.id}"
        item.conversation != null -> "g:${item.packageName}:${item.conversation.norm()}"
        isPersonal(item, null) || isMissedCall(item) -> "a:${item.packageName}:${senderOf(item).norm()}"
        else -> "i:${item.key}"
    }

    fun senderOf(item: LumoNotificationItem): String {
        item.conversation?.let { return it }
        item.sender?.let { return it }
        if (isMissedCall(item)) item.personUris.firstOrNull { it.startsWith("tel:") }?.let { return it.removePrefix("tel:") }
        return item.title.takeUnless { it.isBlank() || it.equals("Link", true) } ?: item.app
    }

    /** The message line of a row: for a group chat "Sender: text", otherwise the text. */
    fun messageOf(item: LumoNotificationItem): String {
        val text = item.text.ifBlank { item.title }.lineSequence().firstOrNull().orEmpty().trim().take(180)
        return if (item.conversation != null && item.sender != null && !text.startsWith(item.sender)) "${item.sender}: $text" else text
    }

    private fun phoneOf(item: LumoNotificationItem): String? =
        item.personUris.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:")
            ?: senderOf(item).takeIf { name -> name.count(Char::isDigit) >= 7 && name.all { it.isDigit() || it in "+ -()" } }

    private fun lines(items: List<LumoNotificationItem>): List<DigestLine> = items.groupBy { it.packageName }
        .map { (pkg, group) ->
            val sorted = group.sortedByDescending { it.postTime }
            DigestLine(pkg, sorted.first().app, sorted.first().iconPackageName, sorted)
        }
        .sortedByDescending { it.latest.postTime }

    // ---- in motion: one thing, one card ----

    /** Which notifications are the same thing: one ride or one order per app, a package per item, the rest per notification. */
    private fun thingId(item: LumoNotificationItem, kind: MotionKind): String = when (kind) {
        MotionKind.RIDE, MotionKind.FOOD -> "${kind.name}:${item.packageName}"
        else -> "${kind.name}:${item.key}"
    }

    /** The timeline label of an item's current state, or null for kinds without a timeline. */
    fun stepLabel(item: LumoNotificationItem, kind: MotionKind? = motionKind(item)): String? = when (kind) {
        MotionKind.RIDE, MotionKind.FOOD -> item.title.ifBlank { item.text }.trim().take(32).takeIf(String::isNotBlank)
        else -> null
    }

    /** Remembers each notification's earlier states (apps update a notification in place, so the system keeps only the latest). */
    fun advance(history: Map<String, List<TimelineStep>>, items: List<LumoNotificationItem>): Map<String, List<TimelineStep>> {
        val next = history.filterKeys { key -> items.any { it.key == key } }.toMutableMap()
        items.forEach { item ->
            val label = stepLabel(item) ?: return@forEach
            val steps = next[item.key].orEmpty()
            val last = steps.lastOrNull()
            next[item.key] = when {
                last == null || !sameStep(last.label, label) -> (steps + TimelineStep(label, item.postTime)).takeLast(6)
                // "4 min away" → "3 min away" is the same step, refreshed: keep its time, show the newest words.
                last.label != label -> steps.dropLast(1) + last.copy(label = label)
                else -> steps
            }
        }
        return next
    }

    private val digits = Regex("\\d+")
    private fun sameStep(a: String, b: String) = a.replace(digits, "#") == b.replace(digits, "#")

    private fun motion(items: List<LumoNotificationItem>, history: Map<String, List<TimelineStep>>): List<MotionCard> {
        val kinds = items.associateWith { motionKind(it)!! }
        return items.groupBy { item -> thingId(item, kinds.getValue(item)) }
            .map { (id, group) ->
                val sorted = group.sortedByDescending { it.postTime }
                val latest = sorted.first()
                val kind = kinds.getValue(latest)
                val steps = sorted.flatMap { item -> history[item.key] ?: listOfNotNull(stepLabel(item, kind)?.let { TimelineStep(it, item.postTime) }) }
                    .sortedBy { it.atMillis }
                    .fold(emptyList<TimelineStep>()) { acc, step -> if (acc.lastOrNull()?.let { sameStep(it.label, step.label) } == true) acc else acc + step }
                    .takeLast(4)
                motionCard(id, kind, latest, sorted.map { it.key }, if (steps.size > 1) steps else emptyList())
            }
            .sortedByDescending { it.item.postTime }
    }

    private fun motionCard(id: String, kind: MotionKind, item: LumoNotificationItem, keys: List<String>, timeline: List<TimelineStep>): MotionCard {
        val text = "${item.title}\n${item.text}"
        val extrasProgress = if (item.progressMax > 0) (item.progress.toFloat() / item.progressMax).coerceIn(0f, 1f) else null
        val eta = minutesAway.find(text)?.let { "${it.groupValues[1]} min away" }
        return MotionCard(
            id, kind, item, keys,
            title = if (kind == MotionKind.RIDE || kind == MotionKind.FOOD) item.app else item.title.ifBlank { item.app },
            status = if (kind == MotionKind.RIDE || kind == MotionKind.FOOD) item.title.ifBlank { item.text } else item.text,
            facts = when (kind) {
                MotionKind.RIDE -> listOfNotNull(eta, plate.find(text)?.value)
                MotionKind.FOOD -> listOfNotNull(eta)
                MotionKind.PROGRESS -> listOfNotNull(extrasProgress?.let { "${(it * 100).toInt()}%" })
                else -> emptyList()
            },
            progress = extrasProgress, next = null, timeline = timeline
        )
    }

    // ---- the summary sentence (P3) ----

    fun sentence(inbox: Inbox): List<InboxPhrase> {
        // Empty gets one status from the confirmed source; held-only gets its actual expandable row.
        if (inbox.caughtUp) return emptyList()
        // Only confident items are counted or named; the rest are still listed below, just not summarised.
        val needs = inbox.needs.filter { it.confident }
        val motion = inbox.motion.filter { it.confident }
        val codes = inbox.codes.filter { it.confident }
        return buildList {
            when {
                needs.size == 1 && needs[0].person -> add(InboxPhrase(needs[0].name.take(24), if (needs[0].items.all(::isMissedCall)) " called" else " needs you", InboxSection.NEEDS))
                needs.size == 1 -> add(InboxPhrase("1 thing", " needs you", InboxSection.NEEDS))
                needs.isNotEmpty() -> add(InboxPhrase(count(needs.size, if (needs.all { it.person }) "person" else "thing", if (needs.all { it.person }) "people" else null), " need you", InboxSection.NEEDS))
            }
            when (motion.size) {
                0 -> {}
                1 -> add(motionPhrase(motion[0]))
                else -> add(InboxPhrase(count(motion.size, "thing"), " in motion", InboxSection.MOTION))
            }
            when (codes.size) {
                0 -> {}
                1 -> add(InboxPhrase("a code", " from ${codes[0].app}", InboxSection.CODES))
                else -> add(InboxPhrase(count(codes.size, "code"), "", InboxSection.CODES))
            }
            if (inbox.digest.isNotEmpty()) add(InboxPhrase(
                count(inbox.digestCount, "update"),
                if (inbox.digest.size == 1) " from ${inbox.digest[0].app}" else " from ${inbox.digest.size} apps",
                InboxSection.DIGEST
            ))
            if (inbox.heldCount > 0) add(
                if (inbox.digest.isEmpty()) InboxPhrase(count(inbox.heldCount, "update"), " held", InboxSection.HELD)
                else InboxPhrase("${inbox.heldCount} more", " held", InboxSection.HELD)
            )
            // Nothing confident to name: say how many, plainly, and point at the first section.
            if (isEmpty()) {
                val sizes = listOf(inbox.needs.size to InboxSection.NEEDS, inbox.motion.size to InboxSection.MOTION, inbox.codes.size to InboxSection.CODES)
                add(InboxPhrase(count(sizes.sumOf { it.first }, "notification"), "", sizes.first { it.first > 0 }.second))
            }
        }.take(4)
    }

    private fun motionPhrase(card: MotionCard): InboxPhrase {
        val eta = card.facts.firstOrNull { it.endsWith("min away") }
        val (bold, tail) = when (card.kind) {
            MotionKind.RIDE -> "your ride" to (eta?.let { " is $it" } ?: " is on the way")
            MotionKind.FOOD -> "your order" to (eta?.let { " is $it" } ?: " is on the way")
            MotionKind.PACKAGE -> "your package" to when ((card.typed as? TypedCard.Package)?.current) {
                0 -> " is confirmed"; 1 -> " has shipped"; 2 -> " is out for delivery"; 3 -> " was delivered"; else -> " is on the way"
            }
            MotionKind.FLIGHT -> "your flight" to ((card.typed as? TypedCard.Flight)?.let { f ->
                f.gate?.let { " is at gate $it" } ?: f.departs?.let { " departs $it" }
            } ?: " is today")
            MotionKind.TIMER -> "a timer" to " is running"
            MotionKind.MEDIA -> card.title.take(24) to " is playing"
            MotionKind.PROGRESS -> "a transfer" to
                (card.progress?.let { " is ${(it * 100).toInt()}% done" } ?: " is in progress")
            MotionKind.NAVIGATION -> "navigation" to " is on"
            MotionKind.CALL -> "a call" to " is on"
            MotionKind.PLAIN -> card.item.app.take(20) to " is live"
        }
        return InboxPhrase(bold, tail, InboxSection.MOTION)
    }

    /**
     * Q37: which phrases share a line. A " · " goes only BETWEEN two phrases on the same line, so a line
     * never ends (or starts) with one: a phrase that doesn't fit with its separator starts the next line bare.
     * A phrase wider than the line still gets a line of its own. Returns phrase indexes per line.
     */
    fun sentenceLines(widths: List<Int>, separator: Int, maxWidth: Int): List<List<Int>> {
        val lines = mutableListOf<MutableList<Int>>()
        var x = 0
        widths.forEachIndexed { i, w ->
            val line = lines.lastOrNull()
            if (line != null && x + separator + w <= maxWidth) { line += i; x += separator + w }
            else { lines += mutableListOf(i); x = w }
        }
        return lines
    }

    // ---- row actions: one pill + "⋯" ----

    private val playPause = Regex("""(?i)^(play|pause)""")

    /** Call back for missed calls, else Reply, else the app's first action, else Done; the rest go behind "⋯". */
    fun actionsFor(row: NeedsRow): RowActions {
        if (NotificationTap.providerOnly(row.latest)) return RowActions(RowAction.OpenProvider(row.latest.app), emptyList())
        val app = row.actions.map { RowAction.App(it) }
        val primary = when {
            row.missedCalls > 0 && row.items.all(::isMissedCall) -> RowAction.CallBack
            row.replyTo != null -> RowAction.Reply
            else -> app.firstOrNull() ?: RowAction.Done
        }
        return RowActions(primary, (listOf(RowAction.Done) + app + RowAction.Snooze).filter { it != primary })
    }

    /** The app's main action (play/pause for media); its others, then Done/Snooze when the card can be cleared. */
    fun actionsFor(card: MotionCard): RowActions {
        if (NotificationTap.providerOnly(card.item)) return RowActions(RowAction.OpenProvider(card.item.app), emptyList())
        val app = card.item.actions.map { RowAction.App(it) }
        val primary = app.firstOrNull { card.kind == MotionKind.MEDIA && playPause.containsMatchIn(it.label) } ?: app.firstOrNull()
            ?: return RowActions(null, emptyList())
        val clear = if (card.item.ongoing) emptyList() else listOf(RowAction.Done, RowAction.Snooze)
        return RowActions(primary, app.filter { it != primary } + clear)
    }

    private fun count(n: Int, one: String, many: String? = null) = "$n ${if (n == 1) one else many ?: "${one}s"}"

    fun time(at: Long, zone: ZoneId): String = clock.format(Instant.ofEpochMilli(at).atZone(zone))

    // ---- snooze choices ----

    internal data class SnoozeChoice(val label: String, val untilMillis: Long)

    /** 1 h · Tonight 8 pm (before 8 pm only) · Tomorrow 9 am. "When I'm home" needs a known home place, which Lumo doesn't have yet. */
    fun snoozeChoices(now: Long, zone: ZoneId): List<SnoozeChoice> {
        val at = Instant.ofEpochMilli(now).atZone(zone)
        val tonight = at.toLocalDate().atTime(20, 0).atZone(zone)
        val tomorrow = at.toLocalDate().plusDays(1).atTime(9, 0).atZone(zone)
        return listOfNotNull(
            SnoozeChoice("1 hour", now + 60 * 60_000L),
            SnoozeChoice("Tonight 8 PM", tonight.toInstant().toEpochMilli()).takeIf { at.isBefore(tonight.minusMinutes(30)) },
            SnoozeChoice("Tomorrow 9 AM", tomorrow.toInstant().toEpochMilli())
        )
    }


}

/** Case- and space-insensitive key for names and conversation titles. */
internal fun String.norm(): String = trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
