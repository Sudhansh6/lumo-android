package com.sudhansh6.lumo

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.ZonedDateTime
import kotlin.math.pow

internal enum class SearchFeedbackAction(val key: String) {
    OPENED("opened"), USED_BY_AGENT("used_by_agent"), IGNORED("ignored")
}

internal data class SearchFeedbackEvent(
    val id: String,
    val source: String,
    val action: SearchFeedbackAction,
    val atMillis: Long
)

/** Tracks the current user-search results so replacing a query records un-opened hits as ignored. */
internal class SearchFeedbackTracker {
    private var query: String? = null
    private val displayed = LinkedHashMap<String, SearchHit>()
    private val opened = LinkedHashSet<String>()

    @Synchronized fun update(nextQuery: String, hits: List<SearchHit>): List<SearchHit> {
        val ignored = if (query != null && query != nextQuery) displayed.values.filterNot { it.id in opened } else emptyList()
        if (query != nextQuery) {
            displayed.clear()
            opened.clear()
        }
        query = nextQuery
        displayed.clear()
        hits.forEach { displayed[it.id] = it }
        return ignored
    }

    @Synchronized fun opened(hit: SearchHit) { opened += hit.id }
}

/** Ranking uses local per-result feedback and per-kind weights only. No query or result text is persisted. */
internal object SearchRanking {
    private const val OPEN_HALF_LIFE_MS = 21.0 * 24 * 60 * 60 * 1_000
    private const val FIT_WINDOW_MS = 90L * 24 * 60 * 60 * 1_000

    private fun baseScore(hit: SearchHit): Double {
        val lexical = hit.lexicalScore.toDouble()
        val share = UiConfigStore.currentRanking().meaningShare
        return hit.semanticScore?.let { (1 - share) * lexical + share * ((it + 1.0) / 2.0) } ?: lexical
    }

    fun score(hit: SearchHit, events: List<SearchFeedbackEvent>, weights: Map<String, Double>, nowMillis: Long,
              ranking: UiSearchRanking = UiConfigStore.currentRanking()): Double {
        val base = baseScore(hit)
        val weighted = base * (weights[hit.source] ?: 1.0)
        val feedback = events.asSequence().filter { it.id == hit.id && nowMillis - it.atMillis in 0..FIT_WINDOW_MS }.sumOf { event ->
            val age = (nowMillis - event.atMillis).coerceAtLeast(0).toDouble()
            val decay = 0.5.pow(age / OPEN_HALF_LIFE_MS)
            when (event.action) {
                SearchFeedbackAction.OPENED -> ranking.openBoost * decay
                SearchFeedbackAction.USED_BY_AGENT -> ranking.agentBoost * decay
                SearchFeedbackAction.IGNORED -> -ranking.ignorePenalty * decay
            }
        }
        return weighted + feedback
    }

    fun rank(hits: List<SearchHit>, events: List<SearchFeedbackEvent>, weights: Map<String, Double>, nowMillis: Long, limit: Int): List<SearchHit> =
        hits.distinctBy { it.id }.sortedWith(
            compareByDescending<SearchHit> { score(it, events, weights, nowMillis) }
                .thenByDescending { it.lexicalScore }
                .thenByDescending { it.id }
        ).take(limit).map { hit ->
            hit.copy(rankingBoost = (score(hit, events, weights, nowMillis) - baseScore(hit)).toFloat())
        }

    /** Fit from a bounded 90-day window. A small prior keeps sparse feedback near the neutral weight. */
    fun fitWeights(events: List<SearchFeedbackEvent>, current: Map<String, Double>, sources: Set<String>, nowMillis: Long): Map<String, Double> {
        val recent = events.filter { nowMillis - it.atMillis in 0..FIT_WINDOW_MS }
        return sources.associateWith { source ->
            val sourceEvents = recent.filter { it.source == source }
            if (sourceEvents.isEmpty()) (current[source] ?: 1.0).coerceIn(0.5, 1.5)
            else {
                var positive = 0.0
                var negative = 0.0
                sourceEvents.forEach { event ->
                    val age = (nowMillis - event.atMillis).coerceAtLeast(0).toDouble()
                    val decay = 0.5.pow(age / OPEN_HALF_LIFE_MS)
                    when (event.action) {
                        SearchFeedbackAction.OPENED -> positive += decay
                        SearchFeedbackAction.USED_BY_AGENT -> positive += 0.5 * decay
                        SearchFeedbackAction.IGNORED -> negative += decay
                    }
                }
                val delta = 0.5 * (positive - negative) / (10.0 + positive + negative)
                (1.0 + delta).coerceIn(0.5, 1.5)
            }
        }
    }
}

internal object SearchFeedbackStore {
    private const val MAX_EVENTS = 10_000
    private const val RETENTION_MS = 90L * 24 * 60 * 60 * 1_000
    private val lock = Any()

    private fun directory(context: Context) = File(context.filesDir, "mind/search")
    private fun eventsFile(context: Context) = File(directory(context), "feedback.jsonl")
    private fun weightsFile(context: Context) = File(directory(context), "weights.json")

    fun recordOpened(context: Context, hit: SearchHit) = record(context, hit, SearchFeedbackAction.OPENED)

    fun recordUsedByAgent(context: Context, hits: List<SearchHit>) {
        hits.take(8).forEach { record(context, it, SearchFeedbackAction.USED_BY_AGENT) }
    }

    fun recordIgnored(context: Context, hits: List<SearchHit>) {
        hits.distinctBy { it.id }.take(60).forEach { record(context, it, SearchFeedbackAction.IGNORED) }
    }

    private fun record(context: Context, hit: SearchHit, action: SearchFeedbackAction) {
        if (hit.id.isBlank() || hit.source.isBlank()) return
        val file = eventsFile(context)
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText(
                    JSONObject().put("id", hit.id).put("source", hit.source).put("action", action.key)
                        .put("at", System.currentTimeMillis()).toString() + "\n"
                )
                if (file.length() > 1_500_000L) compact(context, System.currentTimeMillis())
            }
        }
    }

    fun rank(context: Context, hits: List<SearchHit>, limit: Int, nowMillis: Long = System.currentTimeMillis()): List<SearchHit> =
        SearchRanking.rank(hits, readEvents(context), readWeights(context), nowMillis, limit)

    fun fitAndPersist(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val events = readEventsUnlocked(context).filter { nowMillis - it.atMillis in 0..RETENTION_MS }
            val sources = setOf("notes", "calendar", "contacts", "notification", "sms", "call_log", "app_session", "place", "files", "settings", "apps", "web", "email")
            val fitted = SearchRanking.fitWeights(events, readWeightsUnlocked(context), sources, nowMillis)
            val file = weightsFile(context)
            file.parentFile?.mkdirs()
            val root = JSONObject().put("version", 1).put("updatedAt", nowMillis)
            val weights = JSONObject()
            fitted.forEach { (source, value) -> weights.put(source, value) }
            root.put("weights", weights)
            atomicWrite(file, root.toString())
            writeEventsUnlocked(context, events.takeLast(MAX_EVENTS))
        }
    }

    private fun compact(context: Context, nowMillis: Long) = synchronized(lock) {
        val recent = readEventsUnlocked(context).filter { nowMillis - it.atMillis in 0..RETENTION_MS }.takeLast(MAX_EVENTS)
        writeEventsUnlocked(context, recent)
    }

    private fun readEvents(context: Context): List<SearchFeedbackEvent> = synchronized(lock) { readEventsUnlocked(context) }

    private fun readEventsUnlocked(context: Context): List<SearchFeedbackEvent> = runCatching {
        eventsFile(context).takeIf(File::isFile)?.readLines()?.takeLast(MAX_EVENTS)?.mapNotNull { line ->
            runCatching {
                val json = JSONObject(line)
                val action = SearchFeedbackAction.entries.firstOrNull { it.key == json.optString("action") } ?: return@runCatching null
                SearchFeedbackEvent(json.optString("id"), json.optString("source"), action, json.optLong("at"))
            }.getOrNull()
        }.orEmpty()
    }.getOrDefault(emptyList())

    private fun readWeights(context: Context): Map<String, Double> = synchronized(lock) { readWeightsUnlocked(context) }

    private fun readWeightsUnlocked(context: Context): Map<String, Double> = runCatching {
        val root = JSONObject(weightsFile(context).takeIf(File::isFile)?.readText() ?: return emptyMap())
        val weights = root.optJSONObject("weights") ?: return emptyMap()
        buildMap {
            weights.keys().forEach { source ->
                val value = weights.optDouble(source, 1.0)
                if (value.isFinite()) put(source, value.coerceIn(0.5, 1.5))
            }
        }
    }.getOrDefault(emptyMap())

    private fun writeEventsUnlocked(context: Context, events: List<SearchFeedbackEvent>) {
        val body = events.joinToString(separator = "\n", postfix = if (events.isEmpty()) "" else "\n") { event ->
            JSONObject().put("id", event.id).put("source", event.source).put("action", event.action.key).put("at", event.atMillis).toString()
        }
        atomicWrite(eventsFile(context), body)
    }

    private fun atomicWrite(file: File, body: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(body)
        if (!temp.renameTo(file)) {
            file.writeText(body)
            temp.delete()
        }
    }
}

class SearchWeightFitWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runCatching {
        SearchFeedbackStore.fitAndPersist(applicationContext)
        Result.success()
    }.getOrElse { Result.retry() }

    companion object {
        fun delayUntilNextRun(now: ZonedDateTime = ZonedDateTime.now()): Long {
            var next = now.withHour(3).withMinute(0).withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            return Duration.between(now, next).toMillis().coerceAtLeast(1_000L)
        }
    }
}
