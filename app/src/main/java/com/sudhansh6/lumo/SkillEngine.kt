package com.sudhansh6.lumo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.pow

/** The one local record. Intents, credentials and executable code never belong in config. Times are epoch millis. */
@Serializable
data class Item(val id: String, val source: String, val app: String = "", val from: String = "",
    val title: String = "", val text: String = "", val at: Long, val end: Long? = null,
    val place: String = "", val facts: Set<String> = emptySet(), val start: Long? = null, val origin: String = "",
    val scope: String? = null, val scopeTitle: String? = null)

@Serializable
data class SkillMatch(val source: String? = null, val app: String? = null, val from: String? = null,
    val title: String? = null, val text: String? = null, val facts: Set<String> = emptySet(),
    val not: List<SkillMatch> = emptyList(), val within: Long? = null)
@Serializable
data class SkillWhen(val routine: String? = null, val before: Long? = null, val after: Long = 0,
    val answers: Map<String, Threshold> = emptyMap(), val anchor: String? = null)
@Serializable
data class Question(val type: String, val instructions: String, val criteria: JsonElement? = null) {
    fun accepts(answer: Answer): Boolean = answer.confidence in 0.0..1.0 && when (type) {
        "noul" -> answer.noul?.let { it in 0.0..1.0 } == true && answer.choice == null && answer.score == null
        "choice" -> answer.choice in (criteria as JsonObject).keys && answer.noul == null && answer.score == null
        "score" -> answer.score?.let { it.isFinite() && it in 0.0..(criteria as JsonArray).lastIndex.toDouble() } == true && answer.noul == null && answer.choice == null
        else -> false
    }
}
@Serializable
data class Threshold(val gte: Double? = null, val lte: Double? = null, val eq: String? = null, val confidence: Double = 0.8)
@Serializable
data class Answer(val noul: Double? = null, val choice: String? = null, val score: Double? = null, val confidence: Double) {
    fun passes(test: Threshold): Boolean = confidence >= test.confidence &&
        (test.eq == null || choice == test.eq) && (test.gte == null || (noul ?: score ?: Double.NEGATIVE_INFINITY) >= test.gte) &&
        (test.lte == null || (noul ?: score ?: Double.POSITIVE_INFINITY) <= test.lte)
}
@Serializable
data class Decision(val revision: String, val answers: Map<String, Answer> = emptyMap(), val escalations: Set<String> = emptySet()) {
    companion object {
        /** Recorded Decisions API envelope; usage is deliberately not retained with local answers. */
        fun parse(raw: JsonObject): Map<String, Answer> = raw.getValue("answers").jsonObject.mapValues { (_, value) ->
            val row = value.jsonObject
            val noul = row["noul"]?.jsonPrimitive?.doubleOrNull
            val confidence = row["confidence"]?.jsonPrimitive?.doubleOrNull ?: noul?.let { maxOf(it, 1 - it) }
                ?: throw IllegalArgumentException("Missing decision confidence")
            require(confidence in 0.0..1.0 && (noul == null || noul in 0.0..1.0))
            Answer(noul, row["choice"]?.jsonPrimitive?.contentOrNull, row["score"]?.jsonPrimitive?.doubleOrNull, confidence)
        }
    }
}
@Serializable
data class SkillAction(val tool: String, val label: String = "", val target: String = "", val to: String = "", val text: String = "", val uri: String = "")
@Serializable
data class SkillShow(val section: String, val priority: Int = 50, @SerialName("max_age") val maxAge: Long = 86400,
    val actions: List<SkillAction> = emptyList(), val title: String = "", val detail: String? = null,
    @SerialName("same_local_day") val sameLocalDay: Boolean = false)
@Serializable
data class SkillRun(val prompt: String, val schedule: String)
@Serializable
data class Skill(val id: String, val label: String, val match: List<SkillMatch>, val show: SkillShow,
    @SerialName("when") val window: SkillWhen? = null, val group: String = "item", val into: String? = null,
    val until: Long? = null, val run: SkillRun? = null, val enabled: Boolean = true,
    val ask: Map<String, Question> = emptyMap(),
    /** Who made it and when, in plain words ("Learned by Lumo · Dec 5"); set once when the skill is first saved. */
    val origin: String = "")

data class SkillHit(val skill: Skill, val items: List<Item>) {
    val item get() = items.first()
    /** A preference generalizes only inside one saved source, Focus and skill. */
    val attentionKey get(): String {
        val person = item.from.trim().lowercase(java.util.Locale.ROOT)
        val scope = HomeSignalPolicy.identity(item) ?: item.app.ifBlank { item.source }
        val identity = listOf(item.source, scope, item.scope.orEmpty(), person.ifBlank { item.title.trim().lowercase(java.util.Locale.ROOT) })
            .joinToString("") { "${it.length}:$it" }
        return skill.id + ":feedback:" + WebHash.short(identity)
    }
    val dismissalKey get(): String = "home-dismissal:" + SkillEngine.revision(item)
    val key get() = skill.id + ":" + when (skill.group) { "sender" -> item.from.ifBlank { item.title }; "skill" -> skill.id; else -> item.id }
}

/** Fixed JSON, strict decoding, bounded regexes; only the fixed action table can interpret its output. */
/** Pure local matching. Clauses are OR; fields and facts inside a clause are AND. Durations are seconds. */
object SkillEngine {
    /** Stable one-line data catalog. Full definitions are supplied only for editing or escalation. */
    fun catalog(skills: List<Skill>) = skills.sortedBy { it.id }.joinToString("\n") {
        "${it.id}: ${JsonPrimitive(it.label)}; enabled=${it.enabled}; ${it.show.section}; ${it.show.actions.joinToString { action -> action.tool }}"
    }


    // Nulls are omitted: the decisions API rejects `"criteria": null` on noul questions (criteria are optional there).
    val json = Json { encodeDefaults = true; explicitNulls = false }
    val tools = setOf("open", "reply", "call", "ride", "status", "scan", "copy", "ask", "focus", "directions", "widget")
    fun decode(raw: String): Skill {
        require(raw.length <= 16000) { "Skill is too large." }
        return validate(json.decodeFromString<Skill>(raw))
    }
    fun validate(skill: Skill): Skill {
        require(Regex("[a-z][a-z0-9_-]{0,47}").matches(skill.id))
        require(skill.label.isNotBlank() && skill.label.length <= 100)
        require(skill.match.size in 1..16 && skill.group in setOf("item", "sender", "skill"))
        require(skill.show.section in setOf("now", "needs", "arriving", "todo", "coming", "updates", "none"))
        require(skill.show.priority in 0..100 && skill.show.maxAge in 1..31536000 && skill.show.title.length <= 160)
        require(skill.show.detail == null || skill.show.detail.length <= 160 &&
            skill.show.detail.replace(Regex("""\{(?:title|text|place)\}"""), "").none { it == '{' || it == '}' })
        require(skill.show.actions.size <= 9 && skill.show.actions.all { it.tool in tools && it.label.length <= 64 &&
            it.target.length <= 512 && it.to.length <= 240 && it.text.length <= 1000 && it.uri.length <= 1000 &&
            (it.tool != "widget" || WidgetHostPolicy.validReviewTarget(it.target) && it.to.isBlank() && it.text.isBlank()) &&
            (it.uri.isBlank() || it.tool == "open" && it.target.isNotBlank() && safeAppUri(it.uri)) })
        fun clause(c: SkillMatch, depth: Int) {
            require(depth <= 2 && c.not.size <= 8 && c.facts.size <= 24)
            require(c.source == null || c.source in setOf("notification", "mail", "calendar", "web", "note", "device", "focus"))
            require(c.within == null || c.within in 1..31536000)
            listOfNotNull(c.from, c.title, c.text).forEach { require(it.length <= 256); Regex(it, RegexOption.IGNORE_CASE) }
            c.not.forEach { clause(it, depth + 1) }
        }
        skill.match.forEach { clause(it, 0) }
        skill.window?.let {
            require(it.routine == null || RoutineTime.parse(it.routine) != null)
            require(it.before == null || it.before in 0..31536000)
            require(it.anchor == null || it.anchor in setOf("at", "start", "end") && it.before != null)
            require(it.after in 0..31536000 && (it.routine != null || it.before != null || it.answers.isNotEmpty()))
            require(it.answers.keys.all { key -> key in skill.ask })
            it.answers.values.forEach { test -> require(test.confidence in 0.0..1.0 && listOfNotNull(test.gte, test.lte).all(Double::isFinite)) }
        }
        skill.run?.let { require(it.prompt.length in 1..4000 && RoutineTime.parse(it.schedule) != null) }
        require(skill.ask.isEmpty() || skill.window?.answers?.isNotEmpty() == true)
        require(skill.ask.size <= 4 && skill.ask.keys.all { Regex("[a-z][a-z0-9_]{0,47}").matches(it) })
        skill.ask.values.forEach { question ->
            require(question.type in setOf("noul", "choice", "score") && question.instructions.length in 1..1000)
            require(when (question.type) { "choice" -> question.criteria is JsonObject && question.criteria.size in 2..20
                "score" -> question.criteria is JsonArray && question.criteria.size in 2..10; else -> question.criteria == null })
        }
        require(skill.into == null || skill.into.length in 1..100)
        return skill
    }


    fun matches(item: Item, c: SkillMatch, now: Long): Boolean {
        fun pattern(regex: String?, value: String) = regex == null || Regex(regex, RegexOption.IGNORE_CASE).containsMatchIn(value.take(8192))
        return (c.source == null || c.source == item.source) && (c.app == null || c.app == item.app) &&
            pattern(c.from, item.from) && pattern(c.title, item.title) && pattern(c.text, item.text) &&
            item.facts.containsAll(c.facts) && c.not.none { matches(item, it, now) } &&
            (c.within == null || abs(now - item.at) <= c.within * 1000)
    }
    fun safeAppUri(value: String) = runCatching { java.net.URI(value).scheme?.lowercase() in setOf("https", "spotify", "vnd.youtube") }.getOrDefault(false)

    fun revision(item: Item) = WebHash.short(json.encodeToString(Item.serializer(), item.copy(facts = emptySet())))
    fun questionKey(question: Question) = WebHash.short(json.encodeToString(Question.serializer(), question))

    internal fun displayDetail(item: Item, skill: Skill): String =
        if ("code" in item.facts) "" else skill.show.detail?.let { format ->
            Regex("""\{(?:title|text|place)\}""").replace(format) { placeholder ->
                when (placeholder.value) { "{title}" -> item.title; "{place}" -> item.place; else -> item.text }
                    .trim().lineSequence().firstOrNull().orEmpty().take(240)
            }.take(360).trim()
        }.orEmpty()

    internal fun anchor(item: Item, window: SkillWhen?): Long? = when (window?.anchor) {
        "at" -> item.at
        "start" -> item.start
        "end" -> item.end
        else -> item.start ?: item.at
    }

    internal fun evidenceDayEnd(item: Item, zone: ZoneId): Long =
        Instant.ofEpochMilli(item.at).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    internal fun isEligible(item: Item, skill: Skill, now: Long, zone: ZoneId): Boolean {
        val window = skill.window
        val anchor = anchor(item, window) ?: return false
        if (item.source == "focus" && (item.scope.isNullOrBlank() ||
                skill.match.none { it.source == "focus" && matches(item, it, now) } ||
                skill.into != null && skill.into != item.scope && skill.into != item.scopeTitle)) return false
        return skill.enabled && (skill.until == null || now < skill.until) &&
            (!skill.show.sameLocalDay || item.at <= now && now < evidenceDayEnd(item, zone)) &&
            item.facts.none { it in setOf("muted", "system", "summary", "quiet") } &&
            (item.source == "focus" || item.end == null || item.end > now) && now - anchor <= skill.show.maxAge * 1000 &&
            (window?.before == null || now in (anchor - window.before * 1000)..(anchor + window.after * 1000)) &&
            (window?.routine == null || RoutineTime.parse(window.routine)!!.windows(Instant.ofEpochMilli(now).atZone(zone)).any { now in it }) &&
            skill.match.any { matches(item, it, now) }
    }

    /** Exactly one call per changed Item for every missing candidate question. Unavailable means abstain. */
    suspend fun decide(item: Item, skills: List<Skill>, now: Long, cached: Decision? = null, zone: ZoneId = ZoneId.systemDefault(),
                       call: suspend (Map<String, Question>) -> Map<String, Answer>?): Decision {
        val candidates = skills.filter { it.ask.isNotEmpty() && isEligible(item, it, now, zone) }
        val questions = candidates.flatMap { it.ask.values }.associateBy(::questionKey)
        require(questions.size <= 400)
        val revision = revision(item)
        val previous = cached?.takeIf { it.revision == revision }?.answers.orEmpty()
        val missing = questions.filterKeys { it !in previous }
        if (missing.isEmpty() && cached?.revision == revision) {
            val active = candidates.mapTo(hashSetOf()) { it.id }
            return if (cached.escalations.all { it in active }) cached else cached.copy(escalations = cached.escalations.intersect(active))
        }
        val answered = if (missing.isEmpty()) emptyMap() else call(missing).orEmpty().filterKeys { it in missing }
        answered.forEach { (key, answer) -> require(missing.getValue(key).accepts(answer)) { "Invalid typed decision" } }
        val answers = previous + answered
        val escalations = candidates.filter { skill -> skill.window?.answers.orEmpty().any { (name, threshold) ->
            answers[questionKey(skill.ask.getValue(name))]?.let { it.confidence < threshold.confidence } == true
        } }.mapTo(hashSetOf()) { it.id }
        return Decision(revision, answers, escalations)
    }

    fun evaluate(items: List<Item>, skills: List<Skill>, now: Long, zone: ZoneId = ZoneId.systemDefault(),
                 decisions: Map<String, Decision> = emptyMap()): List<SkillHit> =
        skills.flatMap { skill ->
            items.filter { item -> isEligible(item, skill, now, zone) &&
                    (skill.ask.isEmpty() || skill.window?.answers?.takeIf { it.isNotEmpty() }?.all { (name, threshold) ->
                        decisions[item.id]?.takeIf { it.revision == revision(item) }?.answers?.get(questionKey(skill.ask.getValue(name)))?.passes(threshold) == true
                    } == true)
            }.sortedWith(compareBy<Item> { if (it.at > now) it.at else -it.at }.thenBy { it.id })
                .groupBy { when (skill.group) { "sender" -> it.from.ifBlank { it.title }; "skill" -> skill.id; else -> it.id } }
                .values.map { SkillHit(skill, it) }
        }
}

@Serializable
data class Attention(val shows: Double = 0.0, val opens: Double = 0.0, val acts: Double = 0.0,
    val dismisses: Double = 0.0, val at: Long = 0, val shownCount: Int = 0, val everOpened: Boolean = false,
    val replies: Double = 0.0, val ignored: Double = 0.0, val appOpens: Map<String, Double> = emptyMap(),
    val lastShownAt: Long = 0, val expiresAt: Long = Long.MAX_VALUE, val pendingShown: Boolean = false,
    val afterApps: Set<String> = emptySet(), val dismissedAt: Long = 0) {
    fun decayed(now: Long): Attention {
        val factor = 0.5.pow((now - at).coerceAtLeast(0).toDouble() / (14 * 86400000L))
        return copy(shows = shows * factor, opens = opens * factor, acts = acts * factor, dismisses = dismisses * factor,
            replies = replies * factor, ignored = ignored * factor, appOpens = appOpens.mapValues { it.value * factor }, at = now)
    }
    fun record(event: String, now: Long): Attention = decayed(now).let { d -> when (event) {
        "shown" -> d.copy(shows = d.shows + 1, shownCount = d.shownCount + 1, lastShownAt = now, pendingShown = true, afterApps = emptySet())
        "opened" -> d.copy(opens = d.opens + 1, everOpened = true, pendingShown = false)
        "acted" -> d.copy(acts = d.acts + 1, everOpened = true, pendingShown = false)
        "replied" -> d.copy(replies = d.replies + 1, everOpened = true, pendingShown = false)
        "dismissed" -> d.copy(dismisses = d.dismisses + 1, pendingShown = false, dismissedAt = now)
        "less_often" -> d.copy(dismisses = d.dismisses + 1, pendingShown = false)
        "ignored" -> d.copy(ignored = d.ignored + 1, pendingShown = false)
        else -> throw IllegalArgumentException("Unknown attention event")
    } }
    /** Only an exact dismissal receipt is a hide, not the learned preference or impressions. */
    val hidden get() = dismissedAt > 0
    fun score(now: Long, policy: HomeSignalPolicy = HomeSignalPolicy()) = decayed(now).let {
        // The first dismissal might mean “not now.” Repeated independent dismissals are
        // weak ranking evidence, decay, and can never make future records invisible.
        val negative = ((it.dismisses - 1.0).coerceAtLeast(0.0) * policy.openWeight * 0.35).coerceAtMost(0.35)
        (1 + policy.openWeight * it.opens + policy.actionWeight * (it.acts + it.replies)) * (1 - negative) / 2
    }
    fun appOpened(app: String, now: Long): Attention = if (lastShownAt <= 0 || now - lastShownAt !in 0..120000 || app in afterApps) this
        else decayed(now).let { it.copy(appOpens = it.appOpens + (app to ((it.appOpens[app] ?: 0.0) + 1)), afterApps = it.afterApps + app) }
}

object Ranker {
    fun score(hit: SkillHit, attention: Attention, now: Long, policy: HomeSignalPolicy = HomeSignalPolicy()): Double {
        if (attention.hidden) return 0.0
        val distance = abs(now - (hit.item.start ?: hit.item.at)).toDouble()
        val halfLife = if (hit.item.source == "calendar") 6 * 3600000.0 else hit.skill.show.maxAge * 500.0
        return hit.skill.show.priority * 0.5.pow(distance / halfLife) * attention.score(now, policy)
    }
    /** A source item belongs to only one visible section, but may also fill any collection. */
    fun rank(hits: List<SkillHit>, attention: Map<String, Attention>, now: Long, limit: Int = 4, policy: HomeSignalPolicy = HomeSignalPolicy(),
             noticeBoost: Map<String, Double> = emptyMap()): List<SkillHit> {
        val used = hashSetOf<String>()
        val content = hashSetOf<List<String>>()
        return hits.asSequence().mapNotNull { hit ->
            val visible = hit.items.filterNot { attention[SkillHit(hit.skill, listOf(it)).dismissalKey]?.hidden == true }
            if (visible.isEmpty()) null else if (visible == hit.items) hit else hit.copy(items = visible)
        }.filter { it.skill.show.section != "none" }
            .sortedWith(compareByDescending<SkillHit> { score(it, attention[it.attentionKey] ?: Attention(), now, policy) *
                (noticeBoost[it.item.id]?.takeIf { _ -> it.item.source == "notification" } ?: 1.0) }.thenBy { it.key })
            .filter { hit ->
                val signature = ContextBuilder.contentKey(hit.item)
                if (hit.items.any { it.id in used } || !content.add(signature)) false else { used.addAll(hit.items.map { it.id }); true }
            }
            .groupBy { it.skill.show.section }.values.flatMap { it.take(limit) }
    }
}
