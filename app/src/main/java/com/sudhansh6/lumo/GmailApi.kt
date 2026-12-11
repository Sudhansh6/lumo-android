package com.sudhansh6.lumo

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * "Use this phone's Google account" for email: the Google Identity Authorization API grants gmail.readonly for an
 * account already on the phone (no password, no app password), and the Gmail API syncs it incrementally by
 * history id into the same email store and index as IMAP (EmailAccounts, source "email"). Read-only.
 * Needs an Android OAuth client for this package + signing SHA-1 (docs/setup/gmail-oauth.md).
 */
object GoogleAccountAuth {
    const val SCOPE = "https://www.googleapis.com/auth/gmail.readonly"

    /** Pin the explicitly selected account for foreground consent and background refresh. */
    fun request(email: String): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(SCOPE)))
        .setAccount(Account(email, "com.google"))
        .build()

    /** Background (worker thread): a fresh access token without UI, or null when the user must allow access again. */
    fun token(context: Context, email: String): String? {
        val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(request(email)), 30, TimeUnit.SECONDS)
        return if (result.hasResolution()) null else result.accessToken
    }

}

internal suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

/** Pure Gmail API JSON → EmailMessage / ids. JVM-testable. */
internal object GmailParse {
    private val decoder = Base64.getUrlDecoder()

    /** Gmail ids are 16 hex digits: stored as the (unsigned) Long uid, so the store and index stay provider-neutral. */
    fun uid(id: String): Long? = runCatching { java.lang.Long.parseUnsignedLong(id, 16) }.getOrNull()
    fun id(uid: Long): String = java.lang.Long.toUnsignedString(uid, 16)

    fun message(json: JsonObject, folders: List<String>, now: Long): EmailMessage? {
        val uid = uid(json.str("id") ?: return null) ?: return null
        val labels = (json["labelIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
        val folder = folders.firstOrNull { it in labels } ?: return null
        val payload = json["payload"] as? JsonObject ?: return null
        val headers = (payload["headers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .associate { (it.str("name") ?: "").lowercase() to (it.str("value") ?: "") }
        var plain: String? = null
        var html: String? = null
        val attachments = mutableListOf<String>()
        fun walk(part: JsonObject, depth: Int) {
            if (depth > 12) return
            val mime = part.str("mimeType").orEmpty().lowercase()
            val name = part.str("filename").orEmpty()
            val data = (part["body"] as? JsonObject)?.str("data")
            when {
                name.isNotBlank() -> attachments += name.take(120)
                mime == "text/plain" && plain == null && data != null -> plain = decode(data)
                mime == "text/html" && html == null && data != null -> html = decode(data)
            }
            (part["parts"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.forEach { walk(it, depth + 1) }
        }
        walk(payload, 0)
        return EmailMessage(
            folder = folder, uid = uid,
            from = headers["from"].orEmpty().take(180), to = headers["to"].orEmpty().take(300),
            subject = headers["subject"].orEmpty().replace(Regex("\\s+"), " ").trim().take(300),
            date = json.str("internalDate")?.toLongOrNull() ?: now,
            text = EmailRules.bodyText(plain, html ?: json.str("snippet")), attachments = attachments.take(20),
            unread = "UNREAD" in labels,
        )
    }

    internal fun belongsToAccount(expected: String, actual: String?): Boolean =
        expected.isNotBlank() && actual?.trim()?.equals(expected.trim(), ignoreCase = true) == true

    /** ids from messages.list. */
    fun listIds(json: JsonObject): List<String> = (json["messages"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("id") }

    /** ids of messages added to any of [folders], from history.list. */
    fun historyAdded(json: JsonObject, folders: List<String>): List<String> =
        (json["history"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap { h ->
            (h["messagesAdded"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("message") as? JsonObject) }
                .filter { m -> (m["labelIds"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.content in folders } }
                .mapNotNull { it.str("id") }
        }.distinct()

    /** (id, name) of labels, INBOX first, then system labels people read, then the user's own. */
    fun labels(json: JsonObject): List<Pair<String, String>> {
        val wanted = setOf("INBOX", "IMPORTANT", "STARRED", "SENT", "CATEGORY_PERSONAL", "CATEGORY_UPDATES")
        return (json["labels"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { l ->
            val id = l.str("id") ?: return@mapNotNull null
            if (l.str("type") == "system" && id !in wanted) null else id to (l.str("name") ?: id)
        }.sortedWith(compareBy({ it.first != "INBOX" }, { !it.first.all { c -> c.isUpperCase() || c == '_' } }, { it.second.lowercase() }))
    }

    /** Google's error reason ("accessNotConfigured", "insufficientPermissions", …) from an error body, or its status. */
    fun errorReason(body: String): String = runCatching {
        val error = Json.parseToJsonElement(body).jsonObject["error"] as? JsonObject ?: return ""
        val first = ((error["errors"] as? JsonArray)?.firstOrNull() as? JsonObject)?.str("reason")
        (first ?: error.str("status")).orEmpty().take(60)
    }.getOrDefault("")

    private fun decode(data: String): String? = runCatching { String(decoder.decode(data.trimEnd('=')), Charsets.UTF_8) }.getOrNull()
    fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.content
}

/** Gmail API sync for an account with provider "gmail". Called by EmailSync on the worker thread. */
internal object GmailApiSync {
    private const val BASE = "https://gmail.googleapis.com/gmail/v1/users/me/"
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
    private val json = Json { ignoreUnknownKeys = true }

    /** [reason]: Google's error reason (e.g. accessNotConfigured), from the error body. */
    class HttpError(val code: Int, val reason: String = "") : Exception("gmail $code $reason")

    private fun get(token: String, path: String, query: Map<String, List<String>> = emptyMap()): JsonObject {
        val url = (BASE + path).toHttpUrl().newBuilder().apply { query.forEach { (k, vs) -> vs.forEach { addQueryParameter(k, it) } } }.build()
        http.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token").build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpError(response.code, GmailParse.errorReason(response.body?.string().orEmpty()))
            return json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        }
    }

    fun profileEmail(token: String): String? = with(GmailParse) { get(token, "profile").str("emailAddress") }

    // `users/me` follows the token. Verify its identity before any mailbox or folder data can be read.
    private fun scopedToken(context: Context, account: EmailAccount): String? {
        val token = GoogleAccountAuth.token(context, account.email) ?: return null
        return token.takeIf { GmailParse.belongsToAccount(account.email, profileEmail(it)) }
    }

    fun labels(context: Context, account: EmailAccount): List<Pair<String, String>> {
        val token = scopedToken(context, account) ?: error("Google permission needed")
        return GmailParse.labels(get(token, "labels"))
    }

    /** Same contract as the IMAP sync: true unless a transient failure should be retried. */
    fun sync(context: Context, account: EmailAccount, started: Long): Boolean {
        val token = runCatching { scopedToken(context, account) }.getOrElse { error ->
            EmailAccounts.update(context, account.id) { a -> a.copy(state = EmailState.FAILED, error = GmailFailure.token(error)) }
            return false
        } ?: run {
            EmailAccounts.update(context, account.id) { it.copy(state = EmailState.NEEDS_PASSWORD, error = "Google access needs to be allowed again.") }
            return true
        }
        val folders = account.folders.map { it.name }
        return try {
            var history = account.historyId
            val ids = LinkedHashSet<String>()
            if (history > 0) {
                try {
                    var page: String? = null
                    var pages = 0
                    do {
                        val q = mutableMapOf("startHistoryId" to listOf(history.toString()), "historyTypes" to listOf("messageAdded"), "maxResults" to listOf("500"))
                        page?.let { q["pageToken"] = listOf(it) }
                        val response = get(token, "history", q)
                        ids += GmailParse.historyAdded(response, folders)
                        with(GmailParse) { response.str("historyId")?.toLongOrNull()?.let { history = it } }
                        page = with(GmailParse) { response.str("nextPageToken") }
                    } while (page != null && ++pages < 10)
                } catch (error: HttpError) {
                    if (error.code != 404) throw error
                    history = 0 // too old: Gmail no longer has it; read the last 30 days again
                }
            }
            if (history == 0L) {
                history = with(GmailParse) { get(token, "profile").str("historyId")?.toLongOrNull() } ?: 0L
                folders.forEach { label ->
                    var page: String? = null
                    do {
                        val q = mutableMapOf("labelIds" to listOf(label), "q" to listOf("newer_than:${EmailRules.FIRST_SYNC_DAYS}d"), "maxResults" to listOf("100"))
                        page?.let { q["pageToken"] = listOf(it) }
                        val response = get(token, "messages", q)
                        ids += GmailParse.listIds(response)
                        page = with(GmailParse) { response.str("nextPageToken") }
                    } while (page != null && ids.size < EmailRules.MAX_FETCH)
                }
            }
            val fresh = ids.take(EmailRules.MAX_FETCH).mapNotNull { id ->
                runCatching { GmailParse.message(get(token, "messages/$id", mapOf("format" to listOf("full"))), folders, started) }.getOrNull()
            }
            EmailSync.store(context, account, fresh, emptySet())
            EmailAccounts.update(context, account.id) {
                it.copy(state = EmailState.SYNCED, historyId = history, lastSyncAt = System.currentTimeMillis(), messages = EmailAccounts.messages(context, account.id).size, error = "")
            }
            if (fresh.isNotEmpty()) LumoBus.publish("context.email", "connector" to account.id, "count" to fresh.size.toString())
            true
        } catch (error: HttpError) {
            val reallow = GmailFailure.needsConsent(error.code, error.reason)
            EmailAccounts.update(context, account.id) { it.copy(state = if (reallow) EmailState.NEEDS_PASSWORD else EmailState.FAILED, error = GmailFailure.http(error.code, error.reason)) }
            error.code == 429 || error.code >= 500
        } catch (error: Exception) {
            LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = error)
            EmailAccounts.update(context, account.id) { it.copy(state = EmailState.FAILED, error = GmailFailure.network(error)) }
            false
        }
    }
}

/** Plain-words causes for Gmail (this phone's Google account). Pure. */
internal object GmailFailure {
    fun needsConsent(code: Int, reason: String) = code == 401 || (code == 403 && reason in setOf("insufficientPermissions", "PERMISSION_DENIED", "ACCESS_TOKEN_SCOPE_INSUFFICIENT"))

    fun http(code: Int, reason: String): String = when {
        reason == "accessNotConfigured" || reason == "SERVICE_DISABLED" -> "The Gmail API isn't turned on in the Google Cloud project (setup step 2)."
        code == 401 -> "Google access expired. Allow it again."
        needsConsent(code, reason) -> "Google didn't grant read access to Gmail. Allow it again."
        code == 429 || reason == "rateLimitExceeded" || reason == "userRateLimitExceeded" -> "Gmail is limiting requests. Lumo will try again later."
        code >= 500 -> "Gmail is having problems. Lumo will try again later."
        else -> "Gmail answered HTTP $code" + (if (reason.isNotBlank()) " ($reason)." else ".")
    }

    const val NO_AUTH_RESULT = "Google didn't return Gmail access; if this keeps happening, check the app's Google Cloud setup."
    private const val NOT_REGISTERED = "Google doesn't recognize this Lumo build; check its Android app registration in Google Cloud."

    fun token(error: Throwable): String {
        val api = generateSequence(error) { it.cause?.takeIf { c -> c !== it } }.take(6).filterIsInstance<com.google.android.gms.common.api.ApiException>().firstOrNull()
        return when {
            api != null -> authorization(api.statusCode, api.statusMessage)
            error is java.util.concurrent.TimeoutException -> "Google Play services didn't answer in time."
            else -> NO_AUTH_RESULT
        }
    }

    internal fun authorization(code: Int, detail: String?): String = when {
        code == 10 || detail?.contains("UNREGISTERED_ON_API_CONSOLE", ignoreCase = true) == true -> NOT_REGISTERED
        code == 7 -> "Google couldn't connect; check your internet connection and try again."
        code == 15 -> "Google Play services didn't answer in time."
        else -> NO_AUTH_RESULT
    }

    fun accountSetup(error: Throwable): String = when (error) {
        is GmailApiSync.HttpError -> http(error.code, error.reason)
        else -> network(error)
    }

    fun network(error: Throwable): String {
        val chain = generateSequence(error) { it.cause?.takeIf { c -> c !== it } }.take(6).toList()
        return when {
            chain.any { it is java.net.UnknownHostException } -> "No internet connection (Gmail couldn't be reached)."
            chain.any { it is java.net.SocketTimeoutException } -> "Gmail didn't answer in time."
            chain.any { it is javax.net.ssl.SSLException } -> "The secure connection to Gmail failed."
            else -> "Couldn't sync Gmail (${error.javaClass.simpleName})."
        }
    }
}
