package com.sudhansh6.lumo

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.PriorityQueue

internal enum class GeminiPriority { USER, SIGNIFICANT, NIGHTLY }

/**
 * Background requests, one at a time (Home composing, nightly work). Pending duplicates share an outcome and inherit
 * the highest priority. User requests (Ask, Live, Run now) never wait here: they go straight out.
 */
internal class GeminiRequestQueue(private val scope: CoroutineScope) {
    private class Ticket<T>(val key: String, var priority: GeminiPriority, val sequence: Long, val call: () -> T) {
        val result = CompletableDeferred<T>()
        var waiters = 0
        fun execute(onFinished: () -> Unit) {
            val outcome = runCatching(call)
            onFinished()
            outcome.fold({ result.complete(it) }, { result.completeExceptionally(it) })
        }
    }

    private val lock = Any()
    private val pending = PriorityQueue(compareBy<Ticket<*>>({ it.priority }, { it.sequence }))
    private val byKey = mutableMapOf<String, Ticket<*>>()
    private var sequence = 0L
    private var draining = false

    // Key namespaces distinguish return types; callers include all request inputs in their keys.
    suspend fun <T> submit(key: String, priority: GeminiPriority, call: () -> T): T {
        val ticket = synchronized(lock) {
            @Suppress("UNCHECKED_CAST")
            val existing = byKey[key] as Ticket<T>?
            val next = if (existing != null) {
                if (priority < existing.priority && pending.remove(existing)) {
                    existing.priority = priority
                    pending.add(existing)
                }
                existing
            } else {
                check(pending.size < 32) { "Model queue full" }
                Ticket(key, priority, sequence++, call).also {
                    byKey[key] = it
                    pending.add(it)
                }
            }
            next.waiters++
            if (!draining) {
                draining = true
                scope.launch { drain() }
            }
            next
        }
        try {
            return ticket.result.await()
        } finally {
            synchronized(lock) {
                if (--ticket.waiters == 0 && pending.remove(ticket)) byKey.remove(ticket.key)
            }
        }
    }

    private fun drain() {
        while (true) {
            val ticket = synchronized(lock) { pending.poll() ?: run { draining = false; return } }
            ticket.execute { synchronized(lock) { byKey.remove(ticket.key) } }
        }
    }
}

/** An HTTP failure with only what the server said about limits (never a body). */
class ProviderHttpException(
    val statusCode: Int,
    val retryAfterMillis: Long?,
    internal val dailyQuota: Boolean = false,
    /** From a 429's QuotaFailure quotaId: true free tier, false paid, null unknown. */
    internal val freeTier: Boolean? = null,
    /** The provider's parsed error body (status, reasons, message), shown and logged verbatim. */
    internal val error: ApiErrorBody? = null
) : IOException("HTTP $statusCode")

/** KEY_INVALID: 401, or Google's explicit API_KEY_INVALID. ACCESS_DENIED: any other 403 (PERMISSION_DENIED, ACCESS_DENIED, …). */
internal enum class GeminiFailure { OVERLOADED, RATE_LIMITED, DAILY_QUOTA, KEY_INVALID, ACCESS_DENIED, MODEL_UNAVAILABLE, NETWORK, BAD_REQUEST }

/** Every model failed (or the failure is the same for all, like a bad key). [line] is what the app shows. */
internal class GeminiCallFailed(
    val failure: GeminiFailure, val status: Int?, val model: String, val retryAfterMillis: Long?, val line: String, cause: IOException
) : IOException(line, cause)

/**
 * One request, no client-side cap: requests go out, and only the server's answer decides. Models are tried in order;
 * an overloaded (5xx/408), rate-limited, out-of-quota, unavailable (404) or unreachable model moves on to the next at
 * once. A bad key or a rejected request stops (every model would say the same). A background caller may wait out the
 * server's own short retry delay once (at most [MAX_WAIT_MS]); a user's request never waits.
 */
internal object GeminiFailover {
    const val MAX_WAIT_MS = 120_000L

    fun classify(e: IOException): GeminiFailure {
        val http = e as? ProviderHttpException ?: return GeminiFailure.NETWORK
        // Only an explicit signal means the key itself is bad; a 403 otherwise is access (project, API, region, …).
        if (http.statusCode == 401 || "API_KEY_INVALID" in http.error?.reasons.orEmpty()) return GeminiFailure.KEY_INVALID
        return when (http.statusCode) {
            403 -> GeminiFailure.ACCESS_DENIED
            404 -> GeminiFailure.MODEL_UNAVAILABLE
            429 -> if (http.dailyQuota) GeminiFailure.DAILY_QUOTA else GeminiFailure.RATE_LIMITED
            408, in 500..599 -> GeminiFailure.OVERLOADED
            else -> GeminiFailure.BAD_REQUEST
        }
    }

    /** Hard refusals stop: every model would say the same for this key. */
    private fun movesOn(failure: GeminiFailure) = failure !in setOf(GeminiFailure.KEY_INVALID, GeminiFailure.ACCESS_DENIED, GeminiFailure.BAD_REQUEST)

    fun <T> call(
        models: List<String>,
        background: Boolean,
        report: (GeminiStatus.Result) -> Unit = GeminiStatus::record,
        now: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = Thread::sleep,
        log: (CloudLine) -> Unit = ::logCloud,
        outcome: (T) -> Pair<Boolean, AiUsage?> = { true to null },
        clock: () -> Long = { System.nanoTime() / 1_000_000 },
        request: (String) -> T
    ): T {
        val order = models.map(String::trim).filter(String::isNotEmpty).distinct()
        require(order.isNotEmpty()) { "model" }
        var last: GeminiCallFailed? = null
        // "gemini-4-hydrogen 503 → gemini-3.8-flash 200": what this request tried, for Settings → Gemini.
        val chain = mutableListOf<String>()
        fun attempt(index: Int, model: String): T? {
            val started = clock()
            val result = try {
                request(model)
            } catch (e: IOException) {
                val http = e as? ProviderHttpException
                val google = http?.error
                log(CloudLine(AiProviderKind.GEMINI, model, http?.statusCode, clock() - started, null, true, google?.summary))
                chain += listOfNotNull(model, http?.statusCode?.toString() ?: "no connection", google?.status).joinToString(" ")
                val failure = classify(e)
                val next = order.getOrNull(index + 1)?.takeIf { movesOn(failure) }
                // Google's own words on the line Ask and Settings show (the last model's, when every model failed).
                val line = GeminiStatus.describe(failure, http?.statusCode, model, next, google?.summary)
                val failed = GeminiCallFailed(failure, http?.statusCode, model, http?.retryAfterMillis, line, e)
                report(GeminiStatus.Result.failed(failed, now(), http?.freeTier).copy(chain = chain.joinToString(" → ")))
                if (failure == GeminiFailure.MODEL_UNAVAILABLE) GeminiModels.drop(model)
                last = failed
                if (!movesOn(failure)) throw failed
                return null
            } catch (e: RuntimeException) {
                log(CloudLine(AiProviderKind.GEMINI, model, null, clock() - started, null, true))
                throw e
            }
            val (ok, usage) = outcome(result)
            log(CloudLine(AiProviderKind.GEMINI, model, 200, clock() - started, usage, !ok))
            chain += "$model 200"
            report(GeminiStatus.Result.ok(model, now()).copy(chain = chain.joinToString(" → ")))
            return result
        }
        order.forEachIndexed { index, model -> attempt(index, model)?.let { return it } }
        val failed = last!!
        val wait = failed.retryAfterMillis
        if (background && failed.failure in setOf(GeminiFailure.RATE_LIMITED, GeminiFailure.OVERLOADED) && wait != null && wait in 0..MAX_WAIT_MS) {
            sleep(wait)
            attempt(order.lastIndex, order.first())?.let { return it }
        }
        throw last!!
    }
}

/**
 * What Gemini last said, for the surfaces that show it (Settings → Gemini, Home's quiet line, Ask's errors): result,
 * HTTP code, model, time, and the tier once a 429 named it. Never a body or a key. Persisted across restarts.
 */
internal object GeminiStatus {
    data class Result(
        val ok: Boolean, val failure: GeminiFailure?, val status: Int?, val model: String, val atMillis: Long,
        val retryAtMillis: Long? = null,
        /** Every model this request tried, in order, with its HTTP code. */
        val chain: String? = null
    ) {
        val line: String get() = if (ok) "Gemini: working" else failure?.let { describe(it, status, model, null) } ?: "Gemini: last request failed"
        companion object {
            fun ok(model: String, at: Long) = Result(true, null, 200, model, at)
            fun failed(f: GeminiCallFailed, at: Long, freeTier: Boolean?) = Result(
                false, f.failure, f.status, f.model, at,
                f.retryAfterMillis?.let { at + it }?.takeIf { f.failure == GeminiFailure.RATE_LIMITED || f.failure == GeminiFailure.OVERLOADED }
            ).also { if (freeTier != null) tier.value = freeTier }
        }
    }

    private val state = MutableStateFlow<Result?>(null)
    val last: StateFlow<Result?> get() = state
    /** true free tier, false paid, null not yet known (only a 429's quota details say). */
    val tier = MutableStateFlow<Boolean?>(null)
    @Volatile private var prefs: SharedPreferences? = null

    fun attach(context: Context) {
        val p = context.applicationContext.getSharedPreferences("gemini_status", Context.MODE_PRIVATE)
        prefs = p
        p.edit().remove("detail").remove("chain").remove("line").apply() // Old errors could echo request text.
        if (p.contains("at")) state.value = Result(
            p.getBoolean("ok", false), p.getString("failure", null)?.let { runCatching { GeminiFailure.valueOf(it) }.getOrNull() },
            p.getInt("status", -1).takeIf { it >= 0 }, CallBook.safeModel(p.getString("model", "").orEmpty()), p.getLong("at", 0L),
            p.getLong("retry", -1L).takeIf { it >= 0 }, null
        )
        if (p.contains("free")) tier.value = p.getBoolean("free", false)
    }

    fun record(result: Result) {
        val safe = result.copy(model = CallBook.safeModel(result.model), chain = result.chain?.let(::safeChain))
        state.value = safe
        prefs?.edit()?.apply {
            putBoolean("ok", result.ok); putString("failure", result.failure?.name); putInt("status", result.status ?: -1)
            putString("model", safe.model); putLong("at", result.atMillis); remove("line")
            putLong("retry", result.retryAtMillis ?: -1L)
            putString("chain", safe.chain); remove("detail")
            tier.value?.let { putBoolean("free", it) }
        }?.apply()
    }

    private fun safeChain(chain: String): String? {
        val attempts = chain.split(" → ")
        val safe = attempts.map { attempt ->
            val fields = attempt.split(' ', limit = 3)
            val model = CallBook.safeModel(fields.first())
            val status = fields.getOrNull(1).orEmpty()
            if (model == CallBook.UNKNOWN_MODEL || !Regex("[1-5][0-9]{2}|network").matches(status)) return null
            "$model $status"
        }
        return safe.joinToString(" → ")
    }

    /** One wording for a Gemini 403 that isn't an explicit bad key — guidance, not a diagnosis. */
    const val ACCESS_DENIED_LINE = "access denied (403). Check this key's project and Gemini API access in Google AI Studio"

    fun describe(failure: GeminiFailure, status: Int?, model: String, next: String?, detail: String? = null): String {
        val retry = next?.let { ", retrying with ${short(it)}" }.orEmpty()
        val said = detail?.let { " — $it" }.orEmpty()
        return when (failure) {
            GeminiFailure.OVERLOADED -> "Gemini: overloaded (${status ?: "timeout"})$retry"
            GeminiFailure.RATE_LIMITED -> "Gemini: rate-limited (429)$retry"
            GeminiFailure.DAILY_QUOTA -> "Gemini: daily quota reached on this key (429)$retry"
            GeminiFailure.KEY_INVALID -> "Gemini: key invalid (${status ?: 401})"
            GeminiFailure.ACCESS_DENIED -> "Gemini: $ACCESS_DENIED_LINE"
            GeminiFailure.MODEL_UNAVAILABLE -> "Gemini: ${short(model)} unavailable (404)$retry"
            GeminiFailure.NETWORK -> "Gemini: couldn't connect$retry"
            GeminiFailure.BAD_REQUEST -> "Gemini: request rejected (${status ?: "?"})"
        } + said
    }

    /** "gemini-3.8-flash" → "flash 3.8"-style short names read badly; keep the id minus the vendor prefix. */
    fun short(model: String): String = CallBook.safeModel(model).removePrefix("gemini-")
}

/**
 * The models this key can actually use (GET v1beta/models), refreshed on Connect and at most daily; a model that
 * answers 404 is dropped. Empty = not fetched yet (callers then use the configured model and the built-in fallbacks).
 */
internal object GeminiModels {
    private const val DAY_MS = 86_400_000L
    @Volatile private var prefs: SharedPreferences? = null
    private val ids = MutableStateFlow<List<String>>(emptyList())
    val available: List<String> get() = ids.value

    fun attach(context: Context) {
        val p = context.applicationContext.getSharedPreferences("gemini_models", Context.MODE_PRIVATE)
        prefs = p
        ids.value = p.getString("ids", "").orEmpty().split(',').filter(String::isNotBlank)
    }

    fun stale(now: Long = System.currentTimeMillis()): Boolean = now - (prefs?.getLong("at", 0L) ?: 0L) > DAY_MS

    fun save(models: List<String>, now: Long = System.currentTimeMillis()) {
        val clean = models.map { it.removePrefix("models/").trim() }.filter { it.startsWith("gemini") }.distinct()
        ids.value = clean
        prefs?.edit()?.putString("ids", clean.joinToString(","))?.putLong("at", now)?.apply()
    }

    fun drop(model: String) {
        if (model !in ids.value) return
        ids.value = ids.value - model
        prefs?.edit()?.putString("ids", ids.value.joinToString(","))?.apply()
    }

    /** Text models usable as fallbacks: flash, newest first; no image/tts/live/embedding/preview-of-another-kind. */
    fun flashFallbacks(available: List<String>): List<String> {
        val notText = Regex("image|tts|live|audio|embedding|robotics|computer-use|native", RegexOption.IGNORE_CASE)
        return available.filter { "flash" in it && !notText.containsMatchIn(it) }
            .sortedWith(compareByDescending<String> { version(it) }.thenBy { "lite" in it }.thenBy { it.length })
    }

    private fun version(id: String): Double = Regex("""gemini-(\d+(?:\.\d+)?)""").find(id)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
}
