package com.sudhansh6.lumo

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** One model call as Lumo counts it (SET-1): counts and timing only, never its prompt, its reply or the key. */
@Serializable
internal data class UsageCall(
    val atMillis: Long,
    val model: String,
    val operation: String,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val latencyMs: Long = 0,
    val ok: Boolean = true
)

@Serializable
internal data class UsageTotals(val requests: Int = 0, val failures: Int = 0, val promptTokens: Long = 0, val completionTokens: Long = 0) {
    val tokens: Long get() = promptTokens + completionTokens

    operator fun plus(other: UsageTotals) = UsageTotals(
        requests + other.requests, failures + other.failures, promptTokens + other.promptTokens, completionTokens + other.completionTokens
    )

    companion object {
        fun of(call: UsageCall) = UsageTotals(1, if (call.ok) 0 else 1, call.promptTokens.toLong(), call.completionTokens.toLong())
    }
}

/**
 * Per-day, per-model totals for the last [KEEP_DAYS] days, plus the last [RECENT] calls. Pure: [TokenUsage]
 * persists it. Days are the phone's local dates (ISO strings, so they sort and compare as text).
 */
@Serializable
internal data class UsageLedger(
    val days: Map<String, Map<String, UsageTotals>> = emptyMap(),
    val recent: List<UsageCall> = emptyList()
) {
    fun add(call: UsageCall, zone: ZoneId): UsageLedger {
        val day = dayOf(call.atMillis, zone)
        val models = days[day].orEmpty()
        val updated = models + (call.model to (models[call.model] ?: UsageTotals()) + UsageTotals.of(call))
        val oldest = LocalDate.parse(day).minusDays(KEEP_DAYS - 1L).toString()
        return UsageLedger((days + (day to updated)).filterKeys { it >= oldest }, (listOf(call) + recent).take(RECENT))
    }

    /** Totals per model over the [span] days ending on [today] (1 = today only), busiest first. */
    fun byModel(today: LocalDate, span: Int): List<Pair<String, UsageTotals>> {
        val from = today.minusDays(span - 1L).toString()
        val to = today.toString()
        return days.filterKeys { it in from..to }.values
            .flatMap { it.entries }
            .groupBy({ it.key }, { it.value })
            .map { (model, totals) -> model to totals.reduce(UsageTotals::plus) }
            .sortedWith(compareByDescending<Pair<String, UsageTotals>> { it.second.tokens }.thenByDescending { it.second.requests })
    }

    fun total(today: LocalDate, span: Int): UsageTotals = byModel(today, span).fold(UsageTotals()) { sum, (_, t) -> sum + t }

    companion object {
        const val KEEP_DAYS = 30
        const val RECENT = 20
        fun dayOf(millis: Long, zone: ZoneId): String = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString()
    }
}

/** "12 calls · 8.4k in · 1.2k out" and friends, for the developer view. */
internal object UsageText {
    fun tokens(n: Long): String = when {
        n < 1_000 -> n.toString()
        n < 10_000 -> String.format(Locale.US, "%.1fk", n / 1_000.0).replace(".0k", "k")
        n < 1_000_000 -> "${n / 1_000}k"
        else -> String.format(Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
    }

    fun calls(n: Int) = if (n == 1) "1 call" else "$n calls"

    fun summary(t: UsageTotals): String = if (t.requests == 0) "No calls" else buildList {
        add(calls(t.requests))
        add("${tokens(t.promptTokens)} in")
        add("${tokens(t.completionTokens)} out")
        if (t.failures > 0) add("${t.failures} failed")
    }.joinToString(" · ")

    fun call(c: UsageCall): String = buildList {
        if (!c.ok) add("failed")
        else if (c.promptTokens + c.completionTokens > 0) add("${tokens(c.promptTokens.toLong())} in · ${tokens(c.completionTokens.toLong())} out")
        else add("no token report")
        if (c.latencyMs > 0) add(if (c.latencyMs < 1_000) "${c.latencyMs} ms" else String.format(Locale.US, "%.1f s", c.latencyMs / 1_000.0))
    }.joinToString(" · ")
}

/**
 * The phone's record of what Lumo's model calls used (SET-1). GeminiClient and GeminiLiveClient record each
 * call from the provider's own usage report; Settings › Developer reads it. Kept in app-private prefs, counts
 * only, so it never holds anything a prompt said.
 */
internal object TokenUsage {
    private const val PREFS = "token_usage"
    private const val KEY = "ledger"
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var prefs: Lazy<SharedPreferences>? = null
    @Volatile private var loaded = false
    private val state = MutableStateFlow(UsageLedger())
    val ledger: StateFlow<UsageLedger> = state.asStateFlow()

    fun attach(context: Context) {
        if (prefs != null) return
        val app = context.applicationContext
        prefs = lazy { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    }

    /** Reads the saved ledger once; call off the main thread (Settings does, in a LaunchedEffect on IO). */
    fun load(context: Context) {
        attach(context)
        synchronized(this) { ensureLoaded() }
    }

    fun record(model: String, operation: String, promptTokens: Int = 0, completionTokens: Int = 0, latencyMs: Long = 0, ok: Boolean = true) {
        if (model.isBlank()) return
        val call = UsageCall(System.currentTimeMillis(), CallBook.safeModel(model), safeOperation(operation), promptTokens.coerceAtLeast(0), completionTokens.coerceAtLeast(0), latencyMs.coerceAtLeast(0), ok)
        synchronized(this) {
            ensureLoaded()
            state.value = state.value.add(call, ZoneId.systemDefault())
            save()
        }
    }

    fun reset() = synchronized(this) {
        loaded = true
        state.value = UsageLedger()
        save()
    }

    private fun ensureLoaded() {
        if (loaded) return
        val saved = runCatching { prefs?.value?.getString(KEY, null) }.getOrNull()
        val restored = saved?.let { runCatching { json.decodeFromString(UsageLedger.serializer(), it) }.getOrNull() }
        // A call recorded before the first load is merged with what was saved, not lost.
        if (restored != null) {
            val safe = restored.copy(
                days = restored.days.mapValues { (_, models) -> models.entries.groupBy { CallBook.safeModel(it.key) }
                    .mapValues { (_, rows) -> rows.map { it.value }.reduce(UsageTotals::plus) } },
                recent = restored.recent.map { it.copy(model = CallBook.safeModel(it.model), operation = safeOperation(it.operation)) })
            state.value = state.value.recent.reversed().fold(safe) { l, c -> l.add(c, ZoneId.systemDefault()) }
            save()
        }
        loaded = prefs != null
    }

    private fun safeOperation(value: String): String = value.takeIf {
        it in setOf("live", "home", "generate", "embed", "network") || Regex("http [1-5][0-9]{2}").matches(it)
    } ?: "request"

    private fun save() {
        prefs?.value?.edit()?.putString(KEY, json.encodeToString(UsageLedger.serializer(), state.value))?.apply()
    }
}
