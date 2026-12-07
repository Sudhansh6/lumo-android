package com.sudhansh6.lumo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** A stream that failed after output began: not an IOException, so the rate limiter never retries it on another model. */
internal class AiStreamBroken(cause: IOException) : RuntimeException("stream broken", cause)

/** Streaming HTTPS POST. Never logs or returns bodies or keys; error bodies are read only to tell a daily quota apart. */
internal object AiHttp {
    private val json = Json { ignoreUnknownKeys = true }
    private const val CONNECT_TIMEOUT_MS = 15_000
    /** Between bytes, not for the whole answer: thinking models can pause before the first token. */
    private const val READ_TIMEOUT_MS = 90_000

    fun stream(
        endpoint: String, headers: Map<String, String>, body: JsonObject, request: AiRequest, provider: AiProviderKind, gate: CloudRequestGate,
        connection: AtomicReference<HttpURLConnection?>, job: Job, onStatus: (Int) -> Unit, onLine: (String) -> Unit,
        usage: () -> AiUsage, finish: () -> AiDelta
    ): AiDelta {
        val url = URL(endpoint)
        require(url.protocol == "https" || url.host == "127.0.0.1") { "HTTPS only" }
        val c = url.openConnection() as HttpURLConnection
        connection.set(c)
        var id: Long? = null
        var terminal: AiDelta? = null
        try {
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"
            c.connectTimeout = CONNECT_TIMEOUT_MS
            c.readTimeout = READ_TIMEOUT_MS
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "text/event-stream")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            // The consent check runs again immediately before any byte leaves the phone.
            gate.textRequest(request.sources, provider) {
                gate.requireApprovedMessages(request.messages)
                if (request.automatic) gate.requireAutomaticProvider(provider)
                job.ensureActive()
                id = ModelAnalytics.book.begin(provider.analyticsProvider(), ApiErrorBody.withoutSecrets(request.model, headers.values), request.tag)
                c.outputStream.buffered().use { it.write(json.encodeToString(JsonObject.serializer(), body).toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            onStatus(code)
            if (code !in 200..299) {
                val error = runCatching { c.errorStream?.bufferedReader()?.use { r -> CharArray(32_768).let { buf -> String(buf, 0, r.read(buf).coerceAtLeast(0)) } } }.getOrNull().orEmpty()
                throw GeminiClient.httpError(code, c.getHeaderField("Retry-After"), ApiErrorBody.withoutSecrets(error, headers.values))
            }
            try {
                c.inputStream.bufferedReader(Charsets.UTF_8).use { reader -> while (true) onLine(reader.readLine() ?: break) }
            } catch (e: IOException) {
                throw AiStreamBroken(e)
            }
            job.ensureActive()
            return finish().also { terminal = it }
        } finally {
            id?.let { ModelAnalytics.book.end(it, when {
                terminal is AiDelta.Done -> CallOutcome.OK
                job.isCancelled -> CallOutcome.STOPPED
                else -> CallOutcome.ERROR
            }, usage(), (terminal as? AiDelta.Done)?.model?.let { model -> ApiErrorBody.withoutSecrets(model, headers.values) }) }
            connection.compareAndSet(c, null)
            c.disconnect()
        }
    }

    fun decide(key: String, model: String, state: GuardedText, questions: JsonObject, sources: Set<CloudSource>,
        gate: CloudRequestGate, onStatus: (Int) -> Unit): JsonObject {
        val connection = URL(OpenRouterStream.DECISIONS_URL).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = "POST"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $key")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json")
        try {
            gate.decision(sources, state) {
                connection.outputStream.use { it.write(OpenRouterStream.decisionsBody(model, state, questions).toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            onStatus(code)
            if (code !in 200..299) throw GeminiClient.httpError(code, connection.getHeaderField("Retry-After"), "")
            return connection.inputStream.bufferedReader().use { OpenRouterStream.decisions(it.readText()) }
        } finally { connection.disconnect() }
    }
}

/** One CLOUD line per request: provider, model id, status, latency, token counts. Never content. */
internal data class CloudLine(val provider: AiProviderKind, val model: String, val status: Int?, val latencyMs: Long, val usage: AiUsage?, val failed: Boolean,
    /** The provider's error (ApiErrorBody.summary) or "probe …"; never request content. */
    val detail: String? = null)

internal fun logCloud(line: CloudLine) = with(line) {
    val event = when {
        failed && provider == AiProviderKind.OPENROUTER && status == 404 -> LogEvent.OPENROUTER_ZDR_UNAVAILABLE
        failed && provider == AiProviderKind.OPENROUTER && status == 402 -> LogEvent.OPENROUTER_NO_CREDIT
        failed -> LogEvent.CLOUD_REQUEST_FAILED
        else -> LogEvent.CLOUD_REQUEST
    }
    LumoLog.record(event, code = status, durationMs = latencyMs,
        promptTokens = usage?.promptTokens, completionTokens = usage?.outputTokens, thoughtTokens = usage?.thoughtTokens,
        cachedTokens = usage?.cachedTokens, cacheWriteTokens = usage?.cacheWriteTokens, cost = usage?.cost,
        model = model, state = provider)
}

private val MODEL_ID = Regex("[A-Za-z0-9._:/-]{1,100}")

/**
 * Shared stream skeleton: consent and privacy checks, the HTTP call on IO, deltas forwarded as they parse, one terminal
 * delta, and cancellation that disconnects the socket (Stop in Ask aborts the read, not just the UI).
 */
private fun providerStream(
    kind: AiProviderKind, request: AiRequest, gate: CloudRequestGate, log: (CloudLine) -> Unit,
    run: suspend (conn: AtomicReference<HttpURLConnection?>, emit: (AiDelta) -> Unit, status: (Int) -> Unit) -> AiDelta
): Flow<AiDelta> = channelFlow {
    val conn = AtomicReference<HttpURLConnection?>()
    val restore = AnswerRestorer(request.messages, request.json)
    // The blocking read runs in a child; this coroutine waits in join(), which a cancel interrupts at once, and
    // disconnecting the socket then unblocks the read (Stop aborts the HTTP call, not just the UI).
    val worker = launch {
        val started = System.nanoTime()
        var status: Int? = null
        var usage: AiUsage? = null
        var model = request.model
        val terminal: AiDelta = try {
            gate.requireTextConsent(request.sources, kind)
            if (request.automatic) gate.requireAutomaticProvider(kind)
            gate.requireApprovedMessages(request.messages)
            require(MODEL_ID.matches(request.model)) { "model id" }
            withContext(Dispatchers.IO) { run(conn, { delta -> restore.apply(delta).forEach { trySendBlocking(it) } }) { status = it } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (blocked: CloudRequestBlocked) {
            if (blocked.status == "provider_off") AiDelta.Error(AiErrorKind.PROVIDER_BLOCKED, null, "Cloud AI isn't allowed to use ${kind.label} yet.", provider = kind)
            else AiDelta.Error(AiErrorKind.BLOCKED, null,
                when (blocked.status) {
                    "privacy_not_approved" -> "This message stayed on this phone because it wasn't approved for Cloud AI."
                    "automatic_provider_required", "zdr_provider_required" -> "Text stayed on this phone. Only OpenRouter with zero data retention may receive it."
                    else -> "Cloud AI is off for this. It stayed on this phone."
                })
        } catch (http: ProviderHttpException) {
            status = http.statusCode; AiErrors.http(kind, http.statusCode, http.dailyQuota, http.error)
        } catch (failed: GeminiCallFailed) {
            // Every model failed: the server's reason, as Settings → Gemini shows it.
            status = failed.status
            AiDelta.Error(when (failed.failure) {
                GeminiFailure.KEY_INVALID, GeminiFailure.ACCESS_DENIED -> AiErrorKind.AUTH
                GeminiFailure.RATE_LIMITED, GeminiFailure.DAILY_QUOTA -> AiErrorKind.QUOTA
                GeminiFailure.OVERLOADED -> AiErrorKind.SERVER
                GeminiFailure.NETWORK -> AiErrorKind.NETWORK
                GeminiFailure.MODEL_UNAVAILABLE, GeminiFailure.BAD_REQUEST -> AiErrorKind.BAD_REQUEST
            }, failed.status, failed.line + ".")
        } catch (_: AiStreamBroken) {
            AiErrors.broken(kind)
        } catch (_: IOException) {
            AiErrors.network(kind)
        } catch (_: IllegalArgumentException) {
            AiDelta.Error(AiErrorKind.BAD_REQUEST, null, "${kind.label} isn't set up with a valid model. Check Settings → AI.")
        }
        if (terminal is AiDelta.Done) { usage = terminal.usage; model = terminal.model }
        if (terminal is AiDelta.Error) status = terminal.status ?: status
        log(CloudLine(kind, model, status, (System.nanoTime() - started) / 1_000_000, usage, terminal !is AiDelta.Done))
        if (kind == AiProviderKind.OPENROUTER) OpenRouterStatus.record(terminal)
        restore.apply(if (terminal is AiDelta.Done) terminal.copy(latencyMs = (System.nanoTime() - started) / 1_000_000) else terminal).forEach { send(it) }
    }
    try { worker.join() } finally { conn.getAndSet(null)?.disconnect() }
}

/** Legacy Gemini text transport retained for follow-up deletion; the text gate rejects this destination. */
internal class GeminiProvider(
    private val apiKey: () -> String,
    private val gate: CloudRequestGate = CloudEgress.gate,
    private val endpoint: (String) -> String = GeminiStream::url,
    /** After a 5xx: GeminiProbe sends the same model a one-line request (no tools/thinking) to tell payload from project. */
    private val probe: (String, Int, String) -> Unit = GeminiProbe::afterServerError,
    /** Model failover; it writes one CLOUD line per model attempt through the logger it's given. */
    private val admit: suspend (List<String>, (CloudLine) -> Unit, (String) -> AiDelta) -> AiDelta = { models, log, call -> GeminiClient.admitStream(models, log, call) },
    private val log: (CloudLine) -> Unit = ::logCloud
) : AiProvider {
    override val kind = AiProviderKind.GEMINI

    override fun stream(request: AiRequest): Flow<AiDelta> {
        // Per-attempt CLOUD lines replace the one summary line; the summary only when no attempt was logged (blocked, no key).
        val attemptLogged = java.util.concurrent.atomic.AtomicBoolean(false)
        val perAttempt: (CloudLine) -> Unit = { line -> attemptLogged.set(true); log(line) }
        return providerStream(kind, request, gate, { line -> if (!attemptLogged.get()) log(line) }) { conn, emit, status ->
        val key = apiKey().trim().also { require(it.isNotEmpty()) { "key" } }
        val job = currentCoroutineContext().job
        admit(GeminiModelPlan.candidates(request.model), perAttempt) { model ->
            job.ensureActive()
            val started = System.nanoTime()
            val parser = GeminiStream.Parser(model)
            val sse = SseReader { _, data -> parser.frame(data).forEach(emit) }
            try {
                val attempt = request.copy(model = model)
                AiHttp.stream(endpoint(model), mapOf("x-goog-api-key" to key), GeminiStream.body(attempt), attempt, kind, gate, conn, job, status, sse::line, parser::usage) {
                    sse.end()
                    parser.finish((System.nanoTime() - started) / 1_000_000)
                }
            } catch (e: ProviderHttpException) {
                probe(model, e.statusCode, key)
                throw e
            }
        }
        }
    }
}

/** OpenRouter has no local failover. Endpoint rejection never retries with weaker retention. */
internal class OpenRouterProvider(
    private val apiKey: () -> String,
    private val gate: CloudRequestGate = CloudEgress.gate,
    private val endpoint: String = OpenRouterStream.URL,
    private val log: (CloudLine) -> Unit = ::logCloud,
    private val decisionsModel: () -> String = { "typesafe/jev-1.14" }
) : AiProvider {
    override val kind = AiProviderKind.OPENROUTER

    override suspend fun decide(state: GuardedText, questions: JsonObject, sources: Set<CloudSource>): JsonObject? = withContext(Dispatchers.IO) {
        val key = apiKey().trim()
        val model = decisionsModel().trim()
        if (key.isEmpty() || model.isEmpty() || questions.isEmpty()) return@withContext null
        var receipt: Long? = null
        var status: Int? = null
        var usage = AiUsage()
        val started = System.nanoTime()
        var terminal: AiDelta = AiErrors.malformed(kind)
        try {
            gate.requireDecisionConsent(sources)
            gate.requireApproved(state)
            require(MODEL_ID.matches(model))
            receipt = ModelAnalytics.book.begin(kind.analyticsProvider(), model, UsageTag(UsageFeature.DECISIONS, usageOrigin(UsageOrigin.BACKGROUND)))
            val response = AiHttp.decide(key, model, state, questions, sources, gate) { status = it }
            usage = AiUsage.compatibility(response["usage"] as? JsonObject)
            terminal = AiDelta.Done(model, usage, kotlinx.serialization.json.JsonArray(emptyList()))
            state.restore(response) as JsonObject
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: CloudRequestBlocked) {
            terminal = AiDelta.Error(AiErrorKind.BLOCKED, message = "Decisions unavailable. Allow OpenRouter and this source in Cloud AI.")
            null
        }
        catch (http: ProviderHttpException) { terminal = AiErrors.http(kind, http.statusCode); null }
        catch (_: IOException) { terminal = AiErrors.network(kind); null }
        catch (_: IllegalArgumentException) { null }
        finally {
            val done = terminal is AiDelta.Done
            receipt?.let { ModelAnalytics.book.end(it, if (done) CallOutcome.OK else CallOutcome.ERROR, usage) }
            log(CloudLine(kind, model, status, (System.nanoTime() - started) / 1_000_000, usage, !done))
            OpenRouterStatus.recordDecision(terminal)
        }
    }

    override fun stream(request: AiRequest): Flow<AiDelta> = providerStream(kind, request, gate, log) { conn, emit, status ->
        val key = apiKey().trim().also { require(it.isNotEmpty()) { "key" } }
        val parser = OpenRouterStream.Parser(request.model)
        val sse = SseReader { _, data -> parser.frame(data).forEach(emit) }
        AiHttp.stream(endpoint, mapOf("Authorization" to "Bearer $key"), OpenRouterStream.body(request), request, kind, gate, conn,
            currentCoroutineContext().job, status, sse::line, parser::usage) {
            sse.end()
            val result = parser.finish()
            result.dropLast(1).forEach(emit)
            result.last()
        }
    }
}

/** Public ZDR catalog only. Listing models sends no user content or credential. */
internal object OpenRouterModels {
    fun parse(body: String): List<String> = (Json.parseToJsonElement(body) as JsonObject)["data"]
        .let { it as? kotlinx.serialization.json.JsonArray }.orEmpty().mapNotNull { item ->
            val endpoint = item as? JsonObject ?: return@mapNotNull null
            if (endpoint["safety_retention"] == kotlinx.serialization.json.JsonPrimitive(true)) return@mapNotNull null
            (endpoint["model_id"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        }.let(AiRouter::availableModels)

    fun discover(): List<String> {
        val connection = URL("https://openrouter.ai/api/v1/endpoints/zdr").openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        try {
            check(connection.responseCode in 200..299) { "Couldn't list zero-retention models (HTTP ${connection.responseCode})." }
            return connection.inputStream.bufferedReader().use { parse(it.readText()) }
        } finally { connection.disconnect() }
    }
}

/** Fixed, content-free status only; Settings shows the last failure without persisting server text. */
internal object OpenRouterStatus {
    private val state = kotlinx.coroutines.flow.MutableStateFlow("No request yet.")
    private val decisionState = kotlinx.coroutines.flow.MutableStateFlow("No request yet.")
    val last = state.asStateFlow()
    val decisions = decisionState.asStateFlow()
    private fun line(delta: AiDelta): String? = when (delta) {
        is AiDelta.Done -> "Last request completed with zero data retention."
        is AiDelta.Error -> delta.message
        else -> null
    }
    fun record(delta: AiDelta) { line(delta)?.let { state.value = it } }
    fun recordDecision(delta: AiDelta) { line(delta)?.let { decisionState.value = it } }
}

/** Legacy OpenAI text transport retained for follow-up deletion; only realtime Live may use direct OpenAI. */
internal class OpenAiProvider(
    private val apiKey: () -> String,
    private val gate: CloudRequestGate = CloudEgress.gate,
    private val endpoint: String = OpenAiStream.URL,
    private val log: (CloudLine) -> Unit = ::logCloud
) : AiProvider {
    override val kind = AiProviderKind.OPENAI

    override fun stream(request: AiRequest): Flow<AiDelta> = providerStream(kind, request, gate, log) { conn, emit, status ->
        val key = apiKey().also { require(it.isNotBlank()) { "key" } }
        val parser = OpenAiStream.Parser(request.model)
        val sse = SseReader { event, data -> parser.event(event, data).forEach { if (it !is AiDelta.Done && it !is AiDelta.Error) emit(it) } }
        AiHttp.stream(endpoint, mapOf("Authorization" to "Bearer $key"), OpenAiStream.body(request), request, kind, gate, conn,
            currentCoroutineContext().job, status, sse::line, parser::usage) {
            sse.end()
            parser.terminal ?: AiErrors.broken(kind)
        }
    }
}
