package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/*
 * Notion's official REST API (https://developers.notion.com), for two-way Notes sync. Talks only to
 * api.notion.com with the user's internal-integration token; note content never goes anywhere else
 * (no AI provider is on this path). Requests are paced under Notion's ~3 requests/second average.
 */

/** One HTTP exchange; the seam unit tests replace. */
data class NotionResponse(val status: Int, val body: String, val retryAfterSeconds: Double? = null)

fun interface NotionTransport {
    @Throws(IOException::class)
    fun send(method: String, path: String, body: String?): NotionResponse
}

/** A failed call with its real cause: HTTP status plus Notion's error code and message. */
class NotionException(val status: Int, val code: String, message: String) : Exception(message) {
    /** What Settings → Sources shows: the real cause, in words. */
    val reason: String get() = when {
        status == 401 -> "Notion rejected the token ($code). Paste a new internal integration token."
        status == 404 || code == "object_not_found" -> "Notion can't see a page ($message). Share it with the integration."
        status == 403 -> "The integration lacks a capability ($message). Enable read, update and insert content."
        status == 0 -> "Network: $message"
        else -> "Notion $status $code: $message"
    }
}

/** Where appended blocks go among a parent's children. */
sealed interface NotionPosition {
    data object Start : NotionPosition
    data object End : NotionPosition
    data class After(val id: String) : NotionPosition
}

/** At most one request per [intervalMs] (334 ms ≈ 3/s), measured on an injectable clock. */
class NotionRateLimiter(
    private val intervalMs: Long = 334,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    private var next = 0L

    @Synchronized fun acquire() {
        val at = now()
        if (at < next) sleep(next - at)
        next = maxOf(at, next) + intervalMs
    }

    /** After a 429: nothing else goes out before [ms] from now. */
    @Synchronized fun pause(ms: Long) { next = maxOf(next, now() + ms) }
}

/**
 * Paced, retrying calls. 429 waits Notion's Retry-After; 409 (conflict), 5xx and network errors back off
 * 1, 2, 4, 8 s; anything else fails at once with its cause.
 */
class NotionClient(
    private val transport: NotionTransport,
    private val limiter: NotionRateLimiter = NotionRateLimiter(),
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val maxAttempts: Int = 5,
) {
    var requests = 0
        private set

    fun call(method: String, path: String, body: JsonObject? = null): JsonObject {
        var attempt = 0
        while (true) {
            attempt++
            limiter.acquire()
            requests++
            val response = try {
                transport.send(method, path, body?.toString())
            } catch (error: IOException) {
                if (attempt >= maxAttempts) throw NotionException(0, "network", error.message ?: error.javaClass.simpleName)
                sleep(backoff(attempt)); continue
            }
            if (response.status in 200..299) return parse(response.body) ?: JsonObject(emptyMap())
            val error = parse(response.body)
            val code = error?.str("code") ?: "http_${response.status}"
            val message = error?.str("message") ?: response.body.take(200)
            val retryable = response.status == 429 || response.status == 409 || response.status >= 500
            if (!retryable || attempt >= maxAttempts) throw NotionException(response.status, code, message)
            if (response.status == 429) {
                val wait = ((response.retryAfterSeconds ?: 1.0) * 1000).toLong().coerceIn(500, 60_000)
                limiter.pause(wait)
            } else sleep(backoff(attempt))
        }
    }

    private fun backoff(attempt: Int) = 1000L shl (attempt - 1).coerceAtMost(4)

    fun me(): JsonObject = call("GET", "/v1/users/me")

    /** Every page shared with the integration (search pages, newest edit first). */
    fun allPages(): List<JsonObject> = paginate { cursor ->
        call("POST", "/v1/search", buildJsonObject {
            put("filter", buildJsonObject { put("property", "object"); put("value", "page") })
            put("sort", buildJsonObject { put("direction", "descending"); put("timestamp", "last_edited_time") })
            put("page_size", 100)
            if (cursor != null) put("start_cursor", cursor)
        })
    }

    /** Pages edited at or after [since] (ISO time; all when null), newest first: stops paging at the first older one. */
    fun changedPages(since: String?): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var cursor: String? = null
        do {
            val result = call("POST", "/v1/search", buildJsonObject {
                put("filter", buildJsonObject { put("property", "object"); put("value", "page") })
                put("sort", buildJsonObject { put("direction", "descending"); put("timestamp", "last_edited_time") })
                put("page_size", 100)
                if (cursor != null) put("start_cursor", cursor)
            })
            for (page in result.array("results")) {
                if (since != null && page.str("last_edited_time").orEmpty() < since) return out
                out += page
            }
            cursor = result.str("next_cursor")?.takeIf { result.bool("has_more") }
        } while (cursor != null)
        return out
    }

    fun children(blockId: String): List<JsonObject> = paginate { cursor ->
        call("GET", "/v1/blocks/${clean(blockId)}/children?page_size=100" + (cursor?.let { "&start_cursor=$it" } ?: ""))
    }

    fun page(id: String): JsonObject = call("GET", "/v1/pages/${clean(id)}")

    /**
     * Appends [children] at [position] (chunks of 100 follow each other); returns the created blocks in order.
     * Uses Notion's `position` (start / after_block); a version that rejects it gets the older `after`
     * (start then becomes the end: the caller's next pull puts Lumo in Notion's order).
     */
    fun append(parentId: String, children: List<JsonObject>, position: NotionPosition): List<JsonObject> {
        val made = ArrayList<JsonObject>()
        var at = position
        for (chunk in children.chunked(100)) {
            val result = try {
                call("PATCH", "/v1/blocks/${clean(parentId)}/children", body(chunk, at, legacy = false))
            } catch (error: NotionException) {
                if (error.status != 400 || at == NotionPosition.End || !error.message.orEmpty().contains("position")) throw error
                call("PATCH", "/v1/blocks/${clean(parentId)}/children", body(chunk, at, legacy = true))
            }.array("results")
            made += result
            at = result.lastOrNull()?.str("id")?.let(NotionPosition::After) ?: at
        }
        return made
    }

    private fun body(chunk: List<JsonObject>, at: NotionPosition, legacy: Boolean) = buildJsonObject {
        put("children", JsonArray(chunk))
        when (at) {
            NotionPosition.End -> Unit
            NotionPosition.Start -> if (!legacy) put("position", buildJsonObject { put("type", "start") })
            is NotionPosition.After -> if (legacy) put("after", at.id) else put("position", buildJsonObject {
                put("type", "after_block"); put("after_block", buildJsonObject { put("id", at.id) })
            })
        }
    }

    fun update(blockId: String, payload: JsonObject): JsonObject = call("PATCH", "/v1/blocks/${clean(blockId)}", payload)

    fun delete(blockId: String) { call("DELETE", "/v1/blocks/${clean(blockId)}") }

    fun createPage(parentId: String, title: String): JsonObject = call("POST", "/v1/pages", buildJsonObject {
        put("parent", buildJsonObject { put("page_id", parentId) })
        put("properties", buildJsonObject { put("title", buildJsonObject { put("title", NotionText.plainRich(title)) }) })
    })

    fun renamePage(id: String, title: String) {
        call("PATCH", "/v1/pages/${clean(id)}", buildJsonObject {
            put("properties", buildJsonObject { put("title", buildJsonObject { put("title", NotionText.plainRich(title)) }) })
        })
    }

    /** To Notion's trash (restorable there for 30 days). */
    fun archivePage(id: String) { call("PATCH", "/v1/pages/${clean(id)}", buildJsonObject { put("archived", true) }) }

    private fun paginate(fetch: (String?) -> JsonObject): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var cursor: String? = null
        do {
            val page = fetch(cursor)
            out += page.array("results")
            cursor = page.str("next_cursor")?.takeIf { page["has_more"]?.jsonPrimitive?.booleanOrNull == true }
        } while (cursor != null)
        return out
    }

    private fun clean(id: String) = id.filter { it.isLetterOrDigit() || it == '-' }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): JsonObject? = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
    }
}

/** OkHttp to api.notion.com, with the token and pinned API version. */
class OkHttpNotionTransport(private val token: String) : NotionTransport {
    override fun send(method: String, path: String, body: String?): NotionResponse {
        val request = Request.Builder().url("https://api.notion.com$path")
            .header("Authorization", "Bearer $token")
            .header("Notion-Version", VERSION)
            .method(method, body?.toRequestBody("application/json".toMediaType()) ?: if (method == "PATCH" || method == "POST") "{}".toRequestBody("application/json".toMediaType()) else null)
            .build()
        http.newCall(request).execute().use { response ->
            return NotionResponse(response.code, response.body?.string().orEmpty(), response.header("Retry-After")?.toDoubleOrNull())
        }
    }

    companion object {
        const val VERSION = "2022-06-28"
        val http: OkHttpClient by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build() }

        /** Notion-hosted file URLs expire within about an hour: files are copied to the phone right away. */
        fun download(url: String, target: File, maxBytes: Long = 50L * 1024 * 1024): Boolean = runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val body = response.body ?: return false
                if (!response.isSuccessful || body.contentLength() > maxBytes) return false
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, "${target.name}.part")
                body.byteStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                if (temp.length() > maxBytes) { temp.delete(); return false }
                temp.renameTo(target)
            }
        }.getOrDefault(false)
    }
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.array(key: String): List<JsonObject> = (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
internal fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
