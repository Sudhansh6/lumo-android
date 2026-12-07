package com.sudhansh6.lumo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * After a full request gets a 5xx, send the same model the smallest possible request — one fixed line, no system
 * instruction, tools or thinking config, no user content — and record whether it works. OK means our payload
 * triggers the 5xx; the same failure means the key/project or the model is refusing. At most once per model per
 * [GAP_MS]; off the request path (the user's request has already failed over).
 */
internal object GeminiProbe {
    data class Outcome(val model: String, val status: Int?, val error: ApiErrorBody?, val latencyMs: Long, val atMillis: Long) {
        val ok: Boolean get() = status in 200..299

        /** Settings → Gemini → Minimal request. */
        val verdict: String
            get() = if (ok) "OK on ${GeminiStatus.short(model)} (HTTP $status, ${latencyMs} ms): Lumo's full request triggers the error"
            else "Also failed on ${GeminiStatus.short(model)} (${status?.let { "HTTP $it" } ?: "no connection"}${error?.summary?.let { ", $it" }.orEmpty()}): the key, project or model is refusing, not Lumo's request"
    }

    const val GAP_MS = 10 * 60_000L
    const val PROMPT = "Reply with the single word OK."
    val last = MutableStateFlow<Outcome?>(null)
    private val lastRun = ConcurrentHashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun url(model: String) = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

    /** The whole probe request. */
    fun body(): JsonObject = buildJsonObject {
        put("contents", buildJsonArray {
            add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", PROMPT) }) }) })
        })
    }

    /** True once per model per [GAP_MS]: claims the slot. */
    fun claim(model: String, now: Long = System.currentTimeMillis()): Boolean {
        var claimed = false
        lastRun.compute(model) { _, before -> if (before == null || now - before >= GAP_MS) now.also { claimed = true } else before }
        return claimed
    }

    /** A full request to [model] got [status] (5xx): probe it in the background. */
    fun afterServerError(model: String, status: Int?, apiKey: String) {
        if (status == null || status !in 500..599 || apiKey.isBlank() || !claim(model)) return
        scope.launch { last.value = run(model, apiKey) }
    }

    internal fun run(
        model: String, apiKey: String,
        post: (String, String, JsonObject) -> Pair<Int, String> = { url, key, body -> post(model, url, key, body) },
        gate: () -> Unit = { CloudEgress.gate.requireTextConsent(setOf(CloudSource.ASK), AiProviderKind.GEMINI) },
        log: (CloudLine) -> Unit = ::logCloud
    ): Outcome {
        val started = System.nanoTime()
        val (code, text) = try {
            gate() // fixed text only, but still cloud egress: never with Cloud AI off
            post(url(model), apiKey, body())
        } catch (e: CloudRequestBlocked) {
            return Outcome(model, null, ApiErrorBody(message = "Cloud AI is off"), 0, System.currentTimeMillis())
        } catch (e: java.io.IOException) {
            -1 to ""
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        val status = code.takeIf { it > 0 }
        val error = if (status in 200..299) null else ApiErrorBody.parse(ApiErrorBody.withoutSecrets(text, listOf(apiKey)))
        log(CloudLine(AiProviderKind.GEMINI, model, status, ms, null, status !in 200..299, detail = "probe" + error?.summary?.let { " $it" }.orEmpty()))
        return Outcome(model, status, error, ms, System.currentTimeMillis())
    }

    private fun post(model: String, url: String, apiKey: String, body: JsonObject): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = "POST"
        connection.connectTimeout = 8_000
        connection.readTimeout = 20_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("x-goog-api-key", apiKey)
        val id = ModelAnalytics.book.begin(UsageProvider.GEMINI, ApiErrorBody.withoutSecrets(model, listOf(apiKey)), UsageTag(UsageFeature.DIAGNOSTIC, UsageOrigin.BACKGROUND))
        var outcome = CallOutcome.ERROR
        var usage = AiUsage()
        try {
            CloudEgress.gate.textRequest(setOf(CloudSource.ASK), AiProviderKind.GEMINI) {
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { reader -> buildString {
                val buf = CharArray(2_048)
                while (length < 32_768) {
                    val n = reader.read(buf, 0, minOf(buf.size, 32_768 - length))
                    if (n <= 0) break
                    append(buf, 0, n)
                }
            } }.orEmpty()
            if (code in 200..299) {
                outcome = CallOutcome.OK
                val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(response) as? JsonObject }.getOrNull()
                usage = AiUsage.gemini(root?.get("usageMetadata") as? JsonObject)
            }
            return code to response
        } finally {
            ModelAnalytics.book.end(id, outcome, usage)
            connection.disconnect()
        }
    }
}
