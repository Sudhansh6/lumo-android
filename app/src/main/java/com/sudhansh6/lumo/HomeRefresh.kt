package com.sudhansh6.lumo

import android.content.Context
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.channels.ReceiveChannel

import kotlinx.serialization.json.*
import java.time.ZonedDateTime

/** Only event and time triggers. Cheap decisions run per changed Item; reasoning runs slowly or on escalation. */
internal object HomeRefresh {
    fun affectsFloor(topic: String) = (topic != "time.tick" && LauncherWake.from(topic) != null) ||
        topic in setOf("view.updated", "ride.changed", "mind.changed", "app.opened", NativeNoticeIngress.DISPLAY_CHANGED)

    /** Read immediately, then once per queued burst. A new event never cancels an active provider read. */
    suspend fun collectInvalidations(events: ReceiveChannel<Unit>, read: suspend () -> Unit) {
        read()
        for (event in events) {
            events.tryReceive()
            read()
        }
    }

    /** The next visible change, not the next tick of a relative-time label. */
    fun nextBoundary(now: ZonedDateTime, daySensitive: Boolean, boundaries: Sequence<Long?>): Long? {
        val midnight = if (daySensitive) now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli() else null
        val ms = now.toInstant().toEpochMilli()
        return (boundaries + midnight).filterNotNull().filter { it > ms }.minOrNull()
    }
    fun runNow(context: Context) { BrainScheduler.runNow(context.applicationContext) }

    /** "14:02" (today) or "19 Nov, 14:02": when Gemini last answered or failed. */
    fun time(atMillis: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val at = Instant.ofEpochMilli(atMillis).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val pattern = if (at.toLocalDate() == today) "HH:mm" else "d MMM, HH:mm"
        return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(at)
    }

    /** Settings → Gemini → Status: "Working · 14:02 · HTTP 200", "Rate-limited until 14:05 · HTTP 429", … */
    fun statusLine(result: GeminiStatus.Result?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        result ?: return "No requests yet"
        val code = result.status?.let { " · HTTP $it" }.orEmpty()
        val head = when {
            result.ok -> "Working · ${time(result.atMillis, now, zone)}"
            result.failure == GeminiFailure.RATE_LIMITED && result.retryAtMillis != null && result.retryAtMillis > now ->
                "Rate-limited until ${time(result.retryAtMillis, now, zone)}"
            result.failure == GeminiFailure.KEY_INVALID -> "Key invalid · ${time(result.atMillis, now, zone)}"
            result.failure == GeminiFailure.ACCESS_DENIED -> "Access denied · ${time(result.atMillis, now, zone)}"
            result.failure == GeminiFailure.MODEL_UNAVAILABLE -> "Model unavailable (${GeminiStatus.short(result.model)}) · ${time(result.atMillis, now, zone)}"
            else -> "${result.line.removePrefix("Gemini: ").replaceFirstChar { it.uppercase() }} · ${time(result.atMillis, now, zone)}"
        }
        return head + code
    }

    /** Item revisions the privacy guard kept on the phone: the same text gets the same verdict, so it isn't re-sent each event. */
    private val keptLocal = object : LinkedHashMap<String, Unit>() { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 500 }
    private val stableDenials = setOf(PrivacyReason.SECRET, PrivacyReason.TOO_LONG)
    private val messageBudget = HomeMessageDecisionBudget()

    private data class DecisionChange(val changed: Boolean = false, val escalated: Boolean = false)

    private suspend fun decideItems(context: Context, now: ZonedDateTime, config: UiConfig): DecisionChange {
        val consent = SettingsStore.cloudConsent(context)
        if (!consent.enabled || TestData.shown(context)) return DecisionChange()
        val provider = AiRouter.decisions(SettingsStore.read(context))?.takeIf { it.kind in consent.providers } ?: return DecisionChange()
        val skills = if (CloudSource.HOME_STEERING in consent.sources) UiConfigStore.all(context, config) else UiConfigStore.builtins(context)
        val events = ContextStore.calendar(context, now.toInstant().minusSeconds(86400), now.toInstant().plusSeconds(14 * 86400), testData = false)
        val attention = AttentionLog.read(context)
        val rules = InboxPreferences.read(context)
        val notices = LumoNotificationListener.inboxFeed(context).filter {
            HomeNoticeEvidence.eligible(it, config.notificationRules, rules, attention)
        }
        val items = ContextBuilder.items(context, events, notices, now, test = false)
        val previous = MemoryStore.skillState(context).decisions
        val decisions = previous.toMutableMap()
        val guard = SemanticPrivacyGuard.forRequest(context)
        // Counts only (no content): why items stayed on the phone in this pass.
        val denied = mutableMapOf<PrivacyReason, Int>()
        var asked = 0
        var escalated = false
        fun screen(assessment: PrivacyAssessment, key: String): GuardedText? = assessment.cloudAllow().also {
            if (it != null) return@also
            denied[assessment.reason] = (denied[assessment.reason] ?: 0) + 1
            if (assessment.reason in stableDenials) keptLocal[key] = Unit
        }
        val at = now.toInstant().toEpochMilli()
        // Message decisions are bounded, newest first; other established skills keep their existing policy.
        for (item in items.sortedByDescending { it.at }) {
            val message = "home_message" in item.facts
            if (config.homeSignalPolicy.localDecision(item)) continue
            if ("authored_record" in item.facts) continue // Local rules/index can read the record; no automatic egress.
            if (!config.homeSignalPolicy.visible(item, at)) continue
            if (item.facts.any { it in setOf("system", "summary", "muted", "quiet") }) continue
            if (skills.none { skill -> skill.ask.isNotEmpty() && SkillEngine.isEligible(item, skill, at, now.zone) }) continue
            val source = when (item.source) { "mail" -> CloudSource.MAIL; "calendar" -> CloudSource.CALENDAR
                "note" -> CloudSource.NOTES; "notification" -> CloudSource.NOTIFICATIONS; "web" -> CloudSource.WEB_MESSAGES; else -> CloudSource.COARSE_PLACE }
            if (source !in consent.sources) continue
            val decision = SkillEngine.decide(item, skills, at, previous[item.id], now.zone) { questions ->
                val key = item.id + "@" + SkillEngine.revision(item)
                if (key in keptLocal || message && !messageBudget.available(at)) return@decide null
                asked++
                val state = screen(guard.inspect(SkillEngine.json.encodeToString(Item.serializer(), item.copy(id = "item")), sources = setOf(source)), key)
                if (state == null) null else {
                    val aliases = questions.keys.mapIndexed { index, key -> "q$index" to key }.toMap()
                    val wire = JsonObject(aliases.mapValues { (_, key) -> SkillEngine.json.encodeToJsonElement(Question.serializer(), questions.getValue(key)) })
                    val screened = screen(guard.inspect(wire.toString(), sources = setOf(source)), key)
                    if (screened == null || context.phoneLocked() ||
                        UiConfigStore.shared(context.filesDir).state.value.config.homeSignalPolicy.localDecision(item) ||
                        message && !messageBudget.take(at)) null else {
                        val reply = provider.decide(state, Json.parseToJsonElement(screened.value).jsonObject,
                            setOf(source) + if (CloudSource.HOME_STEERING in consent.sources) setOf(CloudSource.HOME_STEERING) else emptySet())
                        if (message && reply == null) messageBudget.backOff(at)
                        reply?.let(Decision::parse)?.mapNotNull { (alias, answer) ->
                            aliases[alias]?.let { it to answer }
                        }?.toMap()
                    }
                }
            }
            // A deferred message should not evict a valid cached item or create a persisted empty entry.
            if (message && decision.answers.isEmpty()) continue
            decisions[item.id] = decision
            escalated = escalated || decision.escalations.isNotEmpty()
        }
        if (asked > 0) LumoLog.record(LogEvent.HOME_PRIVACY_REVIEW, count = asked, allowed = asked - denied.values.sum(), privacyReasons = denied)
        if (previous != decisions) {
            MemoryStore.updateSkillState(context) { it.copy(decisions = decisions.entries.toList().takeLast(500).associate { it.toPair() }) }
            LumoBus.publish("view.updated", "source" to "decisions")
        }
        return DecisionChange(previous != decisions, escalated)
    }

    suspend fun reconcile(context: Context, config: UiConfig, reasons: Set<LauncherWake>, reasoningPlan: MindReasoning.Plan): Boolean {
        val now = ZonedDateTime.now()
        val decisions = decideItems(context, now, config)
        val consent = SettingsStore.cloudConsent(context)
        if (MindFiles.learningPaused(context.filesDir) || TestData.shown(context)) return true // Don't train wake policy when paused or on demo data.
        if (!consent.enabled) return decisions.changed
        val memory = MemoryStore.skillState(context)
        val elapsed = System.currentTimeMillis() - memory.agentAt
        val morning = now.hour == 7 && elapsed >= 4 * 3600000
        val slow = elapsed >= 6 * 3600000 && ContextBuilder.needsRefresh(context)
        val scheduled = UiConfigStore.all(context, config).any { skill -> skill.enabled && skill.run?.let { run ->
            RoutineTime.parse(run.schedule)!!.windows(now).any { System.currentTimeMillis() in it && memory.agentAt < it.first }
        } == true }
        if (elapsed < 15 * 60000 || !(decisions.escalated || LauncherWake.ARRIVAL in reasons || morning || slow || scheduled)) return decisions.changed
        // The attempt is the run: one that finds nothing approvable must not restart on every later source event.
        MemoryStore.updateSkillState(context) { it.copy(agentAt = System.currentTimeMillis()) }
        BrainRunner.run(context, priority = GeminiPriority.SIGNIFICANT, origin = UsageOrigin.HOME, reasoningPlan = reasoningPlan)
        return true // The existing slow plan was warranted, regardless of its provider's outcome.
    }
}


/** Process-local network budget, not a ranking rule. A provider failure stops the rest of a burst. */
internal class HomeMessageDecisionBudget {
    private val calls = ArrayDeque<Long>()
    private var retryAt = 0L

    @Synchronized fun available(now: Long): Boolean {
        while (calls.firstOrNull()?.let { now - it >= WINDOW } == true) calls.removeFirst()
        return now >= retryAt && calls.size < LIMIT
    }

    @Synchronized fun take(now: Long): Boolean {
        if (!available(now)) return false
        calls.addLast(now)
        return true
    }

    @Synchronized fun backOff(now: Long) { retryAt = maxOf(retryAt, now + WINDOW) }

    private companion object {
        const val LIMIT = 6
        const val WINDOW = 15 * 60_000L
    }
}
