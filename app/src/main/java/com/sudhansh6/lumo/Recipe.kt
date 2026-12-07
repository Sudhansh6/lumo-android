package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/*
 * Lumo recipes: reusable, model-written background scripts for one task on one signed-in site ("Uber ride fares").
 * A recipe is declarative data, never native code: steps that load pages of the site, wait for an element, or call
 * the same endpoints the site's own web app calls (in-page fetch, so only the user's own Lumo web session cookies go
 * with it), then a small extraction script that turns the page or the responses into a fixed output schema.
 * Everything runs inside the hidden :connector_web WebView on that site's origin only. RecipeGuard refuses any
 * other origin, any booking, payment or GraphQL mutation, and any script that clicks, submits, navigates or calls
 * the network. Booking is always the user's own tap in the service.
 */

internal enum class RecipeStatus { READY, STALE, FIXING, FAILED }

internal sealed interface RecipeStep {
    /** Open a page of the site (relative or absolute, same origin). */
    data class Load(val url: String) : RecipeStep
    /** Wait until a CSS selector matches (DOM recipes). */
    data class Wait(val selector: String, val timeoutMs: Long = 8_000L) : RecipeStep
    /** Call an endpoint the site's own web app uses, from the page (same origin, the user's own session). */
    data class Fetch(val method: String, val url: String, val headers: Map<String, String> = emptyMap(), val body: String? = null, val saveAs: String) : RecipeStep
}

internal data class Recipe(
    val site: String,
    val purpose: String,
    val inputs: List<String>,
    val steps: List<RecipeStep>,
    /** The body of `function(input, responses) { … }`, run in the page; returns the output object. */
    val extract: String,
    val output: String,
    val version: Int = 1,
    val lastVerified: Long = 0L,
    val status: RecipeStatus = RecipeStatus.READY,
    val lastRun: Long = 0L,
    val lastMs: Long = 0L,
    val lastError: String = "",
    /** After a failed rewrite, no new model call before this time (no repair loops). */
    val retryAfter: Long = 0L,
) {
    val id: String get() = Recipes.id(site, purpose)
}

/** What a recipe is for: its inputs, the schema the model is told, and the validator its output must pass. */
internal data class RecipePurpose(val id: String, val label: String, val inputs: List<String>, val schema: String, val output: String)

internal object Recipes {
    val RIDE_QUOTES = RecipePurpose(
        "ride.quotes", "Ride fares and pickup times",
        listOf("pickup_lat", "pickup_lng", "drop_lat", "drop_lng", "drop_name"),
        """{"quotes":[{"product":"the ride product name as shown, e.g. Go","price":"the fare exactly as shown, e.g. ₹312 or ₹140–155","amount":312,"currency":"INR","etaMin":4}]}  (1-12 quotes; quote only the specified origin and destination with {{pickup_lat}}, {{pickup_lng}}, {{drop_lat}} and {{drop_lng}} in the same request URL or body; price and product must be verbatim. Currency is the site's ISO code, not an inference. etaMin is the time for the driver to reach pickup, never travel duration. Use null for an unknown currency or pickup time.)""",
        "ride.quotes.v1"
    )
    val purposes: List<RecipePurpose> get() = listOf(RIDE_QUOTES) + SkillTools.all().map { it.purpose }
    fun purpose(id: String) = purposes.firstOrNull { it.id == id }

    fun id(site: String, purpose: String) = purpose + "@" + (runCatching { URI(site).host }.getOrNull() ?: site).lowercase(Locale.ROOT)

    private val json = Json { ignoreUnknownKeys = true }

    // ---- Codec ------------------------------------------------------------------------------

    fun encode(recipe: Recipe): String = buildJsonObject {
        put("site", recipe.site); put("purpose", recipe.purpose)
        put("inputs", JsonArray(recipe.inputs.map(::JsonPrimitive)))
        put("steps", JsonArray(recipe.steps.map(::step)))
        put("extract", recipe.extract); put("output", recipe.output); put("version", recipe.version)
        put("lastVerified", recipe.lastVerified); put("status", recipe.status.name); put("lastRun", recipe.lastRun)
        put("lastMs", recipe.lastMs); put("lastError", recipe.lastError); put("retryAfter", recipe.retryAfter)
    }.toString()

    fun step(step: RecipeStep): JsonObject = when (step) {
        is RecipeStep.Load -> buildJsonObject { put("type", "load"); put("url", step.url) }
        is RecipeStep.Wait -> buildJsonObject { put("type", "wait"); put("selector", step.selector); put("timeoutMs", step.timeoutMs) }
        is RecipeStep.Fetch -> buildJsonObject {
            put("type", "fetch"); put("method", step.method); put("url", step.url)
            put("headers", JsonObject(step.headers.mapValues { JsonPrimitive(it.value) }))
            step.body?.let { put("body", it) }
            put("saveAs", step.saveAs)
        }
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.num(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    fun parseStep(element: JsonElement): RecipeStep? = runCatching {
        val o = element.jsonObject
        when (o.str("type")) {
            "load" -> RecipeStep.Load(o.str("url") ?: return null)
            "wait" -> RecipeStep.Wait(o.str("selector") ?: return null, o.num("timeoutMs") ?: 8_000L)
            "fetch" -> RecipeStep.Fetch(
                (o.str("method") ?: "GET").uppercase(Locale.ROOT), o.str("url") ?: return null,
                (o["headers"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty(),
                // A JSON body may come back as an object; keep it as its text.
                o["body"]?.let { if (it is JsonPrimitive && it.isString) it.content else if (it is JsonNull) null else it.toString() },
                o.str("saveAs") ?: return null
            )
            else -> null
        }
    }.getOrNull()

    fun decode(text: String): Recipe? = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        val steps = o["steps"]?.jsonArray.orEmpty().map { parseStep(it) ?: return null }
        Recipe(
            o.str("site")!!, o.str("purpose")!!, o["inputs"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull },
            steps, o.str("extract").orEmpty(), o.str("output").orEmpty(), (o.num("version") ?: 1L).toInt(), o.num("lastVerified") ?: 0L,
            runCatching { RecipeStatus.valueOf(o.str("status")!!) }.getOrDefault(RecipeStatus.STALE), o.num("lastRun") ?: 0L,
            o.num("lastMs") ?: 0L, o.str("lastError").orEmpty(), o.num("retryAfter") ?: 0L
        )
    }.getOrNull()

    /** The model's answer ({"steps": […], "extract": "…"}, optionally fenced) → a recipe for [site]/[purpose]; null if malformed. */
    fun fromModel(text: String, site: String, purpose: RecipePurpose, version: Int): Recipe? = runCatching {
        val body = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val o = json.parseToJsonElement(body.substring(body.indexOf('{'), body.lastIndexOf('}') + 1)).jsonObject
        val steps = o["steps"]?.jsonArray.orEmpty().map { parseStep(it) ?: return null }
        Recipe(site, purpose.id, purpose.inputs, steps, o.str("extract") ?: return null, purpose.output, version, status = RecipeStatus.STALE)
    }.getOrNull()

    // ---- Templates --------------------------------------------------------------------------

    // Android's ICU regex rejects an unescaped '}' that the JVM accepts; escape both braces.
    private val placeholder = Regex("""\{\{\s*([a-z_]{1,24})\s*\}\}""")

    /** Fills {{input}} placeholders: URL-encoded in URLs, JSON-string-escaped in bodies. Unknown names fail. */
    fun fill(template: String, inputs: Map<String, String>, url: Boolean): String = placeholder.replace(template) { m ->
        val value = inputs[m.groupValues[1]] ?: throw IllegalArgumentException("unknown input ${m.groupValues[1]}")
        if (url) URLEncoder.encode(value, "UTF-8") else jsonEscape(value)
    }

    fun placeholders(text: String): Set<String> = placeholder.findAll(text).map { it.groupValues[1] }.toSet()

    private fun jsonEscape(value: String) = JsonPrimitive(value).toString().removeSurrounding("\"")

    /** An https origin Lumo may read ("https://m.example.test"), else null. */
    fun origin(site: String): String? = runCatching { URI(site) }.getOrNull()
        ?.takeIf { it.scheme == "https" && !it.host.isNullOrBlank() && (it.path.isNullOrEmpty() || it.path == "/") && it.rawQuery == null && WebUrls.permitsCapture(site) }
        ?.let { "https://" + it.host.lowercase(Locale.ROOT) }

    /** A step URL resolved against the site; null when it is not https on exactly the site's host. */
    fun resolve(site: String, url: String): String? = runCatching {
        val base = URI(site)
        val target = base.resolve(url.trim())
        target.toString().takeIf { target.scheme == "https" && target.host.equals(base.host, ignoreCase = true) && target.port in setOf(-1, 443) }
    }.getOrNull()
}

/** The safety rules every recipe must pass before it is saved or run (and again in the WebView at run time). */
internal object RecipeGuard {
    private val methods = setOf("GET", "POST")
    private val headerName = Regex("^(?:accept|content-type|x-[a-z0-9-]{1,40})$")
    private val forbiddenHeaders = Regex("^(?:x-forwarded.*|x-real-ip)$")
    /** Booking, payment and any GraphQL mutation: never in a recipe, never sent while one runs. */
    private val booking = Regex(
        """\bmutation\b|checkout|payment|purchase|\bpay(?:now)?\b|\bbook(?:ing|ride|trip)?\b|\breserv|(?:request|create|confirm|book|schedule)[_-]?(?:ride|trip|order|booking|cab)|/(?:request|book|confirm|pay)(?:[/?#]|$)""",
        RegexOption.IGNORE_CASE
    )
    /** Extraction reads the page or the responses; it never acts, navigates, stores or calls the network. */
    private val forbiddenScript = Regex(
        """\bfetch\s*\(|XMLHttpRequest|sendBeacon|WebSocket|EventSource|\.click\s*\(|\.submit\s*\(|requestSubmit|dispatchEvent|\bwindow\.open|\blocation\s*(?:=|\.assign|\.replace|\.href\s*=)|document\.cookie|localStorage|sessionStorage|indexedDB|\beval\s*\(|\bFunction\s*\(|\bimport\s*\(|postMessage|navigator\.|\.innerHTML\s*=|\.outerHTML\s*=|setAttribute|appendChild|insertAdjacent|\.remove\s*\(|serviceWorker|\bLumo\b|__lumo""",
    )
    const val MAX_STEPS = 12
    const val MAX_SCRIPT = 8_000

    /** Whether a request may leave the WebView while a recipe runs: same origin for anything but GET, and never a booking. */
    fun allowsRequest(site: String, method: String, url: String): Boolean {
        if (booking.containsMatchIn(url)) return false
        if (method.equals("GET", true) || method.equals("HEAD", true) || method.equals("OPTIONS", true)) return true
        return Recipes.resolve(site, url) != null
    }

    fun problems(recipe: Recipe): List<String> {
        val out = mutableListOf<String>()
        val site = runCatching { URI(recipe.site) }.getOrNull()
        if (site == null || site.scheme != "https" || site.host.isNullOrBlank() || !(site.path.isNullOrEmpty() || site.path == "/")) out += "site must be an https origin"
        else if (!WebUrls.permitsCapture(recipe.site)) out += "Lumo doesn't read this site"
        val purpose = Recipes.purpose(recipe.purpose)
        if (purpose == null) out += "unknown purpose" else if (recipe.output != purpose.output) out += "wrong output schema"
        if (recipe.steps.isEmpty() && recipe.extract.isBlank()) out += "no steps"
        if (recipe.steps.size > MAX_STEPS) out += "too many steps"
        val dummy = recipe.inputs.associateWith { "0" }
        var fetched = false
        recipe.steps.forEachIndexed { i, step ->
            val texts = when (step) {
                is RecipeStep.Load -> listOf(step.url)
                is RecipeStep.Wait -> listOf(step.selector)
                is RecipeStep.Fetch -> listOf(step.url, step.body.orEmpty()) + step.headers.values
            }
            texts.flatMap(Recipes::placeholders).filter { it !in recipe.inputs }.forEach { out += "step $i: unknown input $it" }
            if (texts.any { booking.containsMatchIn(it) }) out += "step $i: booking or payment is never part of a recipe"
            when (step) {
                is RecipeStep.Load -> {
                    if (fetched) out += "step $i: a page load would discard earlier responses"
                    val url = runCatching { Recipes.fill(step.url, dummy, url = true) }.getOrNull()
                    if (url == null || Recipes.resolve(recipe.site, url) == null) out += "step $i: only pages of ${site?.host}"
                }
                is RecipeStep.Wait -> if (step.selector.isBlank() || step.selector.length > 200 || step.timeoutMs !in 0..15_000) out += "step $i: bad wait"
                is RecipeStep.Fetch -> {
                    fetched = true
                    if (step.method !in methods) out += "step $i: only GET or POST"
                    val url = runCatching { Recipes.fill(step.url, dummy, url = true) }.getOrNull()
                    if (url == null || Recipes.resolve(recipe.site, url) == null) out += "step $i: only endpoints of ${site?.host}"
                    if (step.method == "GET" && step.body != null) out += "step $i: GET has no body"
                    if ((step.body?.length ?: 0) > 12_000) out += "step $i: body too long"
                    step.headers.keys.forEach { name ->
                        val h = name.lowercase(Locale.ROOT)
                        if (!headerName.matches(h) || forbiddenHeaders.matches(h)) out += "step $i: header $name is not allowed"
                    }
                    if (!Regex("^[A-Za-z][A-Za-z0-9_]{0,30}$").matches(step.saveAs)) out += "step $i: bad saveAs"
                }
            }
        }
        if (recipe.extract.isBlank() || recipe.extract.length > MAX_SCRIPT) out += "extract must be 1-$MAX_SCRIPT characters"
        forbiddenScript.find(recipe.extract)?.let { out += "extract may only read (found ${it.value.trim()})" }
        if (booking.containsMatchIn(recipe.extract)) out += "extract mentions booking or payment"
        return out
    }
}

/** One output schema per purpose; a recipe is saved or trusted only when its output passes. */
internal object RecipeSchemas {
    data class Quotes(val quotes: List<RideQuote>)

    /** ride.quotes.v1 → its quotes, or the first problem. */
    fun rideQuotes(output: JsonElement?): Result<Quotes> = runCatching {
        val list = (output as? JsonObject)?.get("quotes") as? JsonArray ?: error("output.quotes must be an array")
        require(list.size in 1..12) { "output.quotes must have 1-12 entries" }
        Quotes(list.mapIndexed { i, element ->
            val q = element as? JsonObject ?: error("quotes[$i] must be an object")
            fun s(key: String) = (q[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.replace(Regex("\\s+"), " ")?.trim()
            val product = s("product")?.takeIf { it.length in 1..40 } ?: error("quotes[$i].product must be 1-40 characters")
            val price = s("price")?.takeIf { it.length in 1..24 && it.any(Char::isDigit) } ?: error("quotes[$i].price must show the fare")
            val amount = (q["amount"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it > 0 && it < 1_000_000 }
                ?: error("quotes[$i].amount must be a positive number")
            val eta = q["etaMin"]?.takeIf { it !is JsonNull }?.let { e ->
                (e as? JsonPrimitive)?.doubleOrNull?.toInt()?.takeIf { it in 0..240 } ?: error("quotes[$i].etaMin must be 0-240 or null")
            }
            RideQuote(product, price, amount, eta, s("currency"))
        }.distinctBy { it.product.lowercase(Locale.ROOT) }.sortedBy { it.amount })
    }

    /** Validates [output] against [purpose]'s schema; null when it passes. */
    fun problem(purpose: String, output: JsonElement?): String? = when (purpose) {
        Recipes.RIDE_QUOTES.id -> rideQuotes(output).exceptionOrNull()?.message ?: null
        else -> SkillTools.get(purpose)?.rows?.key?.let { key -> if (output is JsonObject && output[key] is JsonArray) null else "$key must be an array" } ?: "unknown purpose"
    }
}

/**
 * What the model may see of a signed-in site: its STRUCTURE only. Endpoint paths (ids and query values masked), JSON
 * keys with value types, GraphQL query documents (the site's own code), CSS paths of elements, and only the price and
 * pickup-time tokens the task is about. No page text, names, addresses, numbers, coordinates or cookies; the raw
 * capture never leaves the phone or the call. [structureOnly] re-checks a skeleton before it can be sent.
 */
internal object RecipeSkeleton {
    private const val MAX = 12_000
    private val price = Regex("""^(?:₹|Rs\.?\s?|INR\s?|US\$|A\$|C\$|\$|€|£|¥)\s?\d[\d,]*(?:\.\d{1,2})?(?:\s?[-–]\s?(?:₹|Rs\.?\s?|INR\s?|\$|€|£)?\s?\d[\d,]*(?:\.\d{1,2})?)?$""")
    private val eta = Regex("""^\d{1,3}\s?(?:min|mins|minutes)(?:\s+away)?$""", RegexOption.IGNORE_CASE)
    private val idSegment = Regex("""^(?:\d{3,}|[0-9a-f]{8}-[0-9a-f-]{27,}|[A-Za-z0-9_-]{20,}|[-\d.,]+)$""")
    private val pathToken = Regex("""^[A-Za-z0-9._~:-]{1,40}$""")
    private val keyToken = Regex("""^[A-Za-z_$][A-Za-z0-9_$-]{0,39}$""")
    private const val simple = """[a-z0-9-]+(?:[.#][A-Za-z_-][A-Za-z0-9_-]{0,39}|\[data-testid=[A-Za-z0-9_-]{1,40}])*"""
    private val selectorToken = Regex("""^$simple(?:(?: > | )$simple){0,12}$""")
    private val graphql = Regex("""^\s*(?:query|fragment)\b""")

    fun token(text: String): String? = text.replace(Regex("\\s+"), " ").trim().takeIf { price.matches(it) || eta.matches(it) }

    /** https://site/a/123/b?x=1 → /a/:id/b?x=<v> (same host only; others → null). */
    fun path(site: String, url: String): String? {
        val resolved = Recipes.resolve(site, url) ?: return null
        val uri = URI(resolved)
        val segments = uri.rawPath.orEmpty().split('/').filter(String::isNotEmpty).joinToString("/") { s ->
            if (idSegment.matches(s) || !pathToken.matches(s)) ":id" else s
        }
        val query = uri.rawQuery?.split('&')?.mapNotNull { it.substringBefore('=').takeIf(keyToken::matches) }?.distinct()?.joinToString("&") { "$it=<v>" }
        return "/$segments" + (query?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "")
    }

    /** A JSON value → keys and types; strings kept only as price/time tokens or GraphQL documents under "query". */
    fun shape(element: JsonElement, depth: Int = 0, key: String = ""): JsonElement = when {
        depth > 8 -> JsonPrimitive("<…>")
        element is JsonObject -> JsonObject(element.entries.take(40).associate { (k, v) ->
            (if (keyToken.matches(k)) k else "<k>") to shape(v, depth + 1, k)
        })
        element is JsonArray -> JsonArray(element.take(2).map { shape(it, depth + 1, key) } + listOfNotNull(JsonPrimitive("<${element.size} items>").takeIf { element.size > 2 }))
        element is JsonNull -> JsonNull
        element is JsonPrimitive && element.isString -> {
            val s = element.content
            when {
                key == "query" && graphql.containsMatchIn(s) && !s.contains("mutation") && s.length <= 3_000 -> JsonPrimitive(s.replace(Regex("\"[^\"]*\""), "\"<s>\""))
                key == "operationName" && keyToken.matches(s) -> JsonPrimitive(s)
                else -> JsonPrimitive(token(s) ?: "<s:${s.length}>")
            }
        }
        element is JsonPrimitive && element.booleanOrNull != null -> JsonPrimitive("<bool>")
        else -> JsonPrimitive("<n>")
    }

    private fun body(text: String?): JsonElement = when {
        text.isNullOrBlank() -> JsonNull
        else -> runCatching { shape(Json.parseToJsonElement(text)) }.getOrElse { JsonPrimitive("<text:${text.length}>") }
    }

    /**
     * The raw capture from the hidden reader ({calls:[{method,url,status,request,response}], dom:[{chain:[css…],
     * token, row:[{path,text}]}]}) → the structure-only skeleton for [site].
     */
    fun build(site: String, capture: String): String {
        val raw = runCatching { Json.parseToJsonElement(capture).jsonObject }.getOrNull() ?: return "{}"
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        val calls = (raw["calls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { c ->
            val p = path(site, c.s("url") ?: return@mapNotNull null) ?: return@mapNotNull null
            buildJsonObject {
                put("method", (c.s("method") ?: "GET").uppercase(Locale.ROOT).takeIf { it in setOf("GET", "POST") } ?: "GET")
                put("path", p)
                put("status", (c["status"] as? JsonPrimitive)?.longOrNull ?: 0L)
                put("request", body(c.s("request")))
                put("response", body(c.s("response")))
            }
        }.distinctBy { it.toString() }.take(16)
        val dom = (raw["dom"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { d ->
            val tokenText = token(d.s("token").orEmpty()) ?: return@mapNotNull null
            val chain = (d["chain"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(selectorToken::matches) }.take(6)
            buildJsonObject {
                put("chain", JsonArray(chain.map(::JsonPrimitive)))
                put("token", tokenText)
                put("row", buildJsonArray {
                    (d["row"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.take(12).forEach { r ->
                        val path = r.s("path")?.takeIf(selectorToken::matches) ?: return@forEach
                        val text = r.s("text").orEmpty()
                        add(buildJsonObject { put("path", path); put("text", token(text) ?: "<s:${text.length}>") })
                    }
                })
            }
        }.distinctBy { it.toString() }.take(8)
        var out = buildJsonObject { put("calls", JsonArray(calls)); put("dom", JsonArray(dom)) }.toString()
        // Keep it bounded: drop the longest responses first.
        var trimmed = calls
        while (out.length > MAX && trimmed.isNotEmpty()) {
            trimmed = trimmed.sortedBy { it.toString().length }.dropLast(1)
            out = buildJsonObject { put("calls", JsonArray(trimmed)); put("dom", JsonArray(dom)) }.toString()
        }
        return out.take(MAX)
    }

    /** Every string in a skeleton is a key, marker, path, CSS path, method, token or GraphQL document; nothing else is sent. */
    fun structureOnly(skeleton: String): Boolean {
        val root = runCatching { Json.parseToJsonElement(skeleton) }.getOrNull() ?: return false
        if (skeleton.length > MAX) return false
        fun ok(e: JsonElement, key: String): Boolean = when (e) {
            is JsonObject -> e.all { (k, v) -> (k == "<k>" || keyToken.matches(k)) && ok(v, k) }
            is JsonArray -> e.all { ok(it, key) }
            is JsonNull -> true
            is JsonPrimitive -> if (!e.isString) e.longOrNull != null && key == "status" else e.content.let { s ->
                Regex("""^<[a-z0-9: …]{1,24}>$""").matches(s) || token(s) != null ||
                    (key == "method" && s in setOf("GET", "POST")) ||
                    (key == "path" && Regex("""^/[A-Za-z0-9._~:/-]{0,200}(?:\?(?:[A-Za-z_$][A-Za-z0-9_$-]{0,39}=<v>&?)+)?$""").matches(s)) ||
                    ((key == "chain" || key == "path") && selectorToken.matches(s)) ||
                    (key == "query" && graphql.containsMatchIn(s) && !s.contains("mutation") && !Regex("\"(?!<s>\")[^\"]*\"").containsMatchIn(s)) ||
                    (key == "operationName" && keyToken.matches(s))
            }
        }
        return ok(root, "")
    }
}

/** What Lumo's mind → Skills says about a recipe. */
internal object RecipeLabels {
    fun site(recipe: Recipe, siteName: String): String =
        siteName.ifBlank { runCatching { URI(recipe.site).host.removePrefix("www.") }.getOrDefault(recipe.site) }

    private fun ago(at: Long, now: Long): String {
        val minutes = ((now - at) / 60_000L).coerceAtLeast(0)
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 48 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    fun status(recipe: Recipe, now: Long): String = when (recipe.status) {
        RecipeStatus.READY -> "Ready (v${recipe.version}) · " + if (recipe.lastRun > 0) "last run ${ago(recipe.lastRun, now)} in " +
            String.format(Locale.ROOT, "%.1f s", recipe.lastMs / 1000.0) else "verified ${ago(recipe.lastVerified, now)}"
        RecipeStatus.STALE -> "Stale: ${recipe.lastError.ifBlank { "needs a rewrite" }}"
        RecipeStatus.FIXING -> if (recipe.version == 0) "Writing the recipe…" else "Fixing: ${recipe.lastError.ifBlank { "rewriting" }}"
        RecipeStatus.FAILED -> "Not working: ${recipe.lastError.ifBlank { "Lumo couldn't write it" }}"
    }
}
